package dev.chatvoice.fabric.speech;

import dev.chatvoice.fabric.audio.ChatVoiceAudioStream;
import dev.chatvoice.fabric.audio.ChatVoicePlaybackManager;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.ui.ChatVoiceNotifier;
import dev.chatvoice.fabric.voice.BuiltinVoiceLibrary;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import dev.chatvoice.ipc.HostClient;
import dev.chatvoice.ipc.HostProcessManager;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.Predicate;

/**
 * Owns the native Host process, the sequential speech queue and the glue to
 * Minecraft streaming playback. Chat events only enqueue (never block); a
 * daemon worker thread performs IPC/polling; sound start/stop executes on the
 * client thread through ChatVoicePlaybackManager.
 */
public final class SpeechController {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final long PREBUFFER_BYTES = 52800L; // 1.1 s of S16 24 kHz mono

    public enum EnginePhase {
        STOPPED, STARTING, READY, STOPPING, ERROR
    }

    public static final class MaintenanceStop {
        private final boolean wasRunning;
        private final CountDownLatch latch = new CountDownLatch(1);

        MaintenanceStop(boolean wasRunning) {
            this.wasRunning = wasRunning;
        }

        void complete() {
            latch.countDown();
        }

        public boolean wasRunning() {
            return wasRunning;
        }

        public CountDownLatch latch() {
            return latch;
        }
    }

    private final ChatVoiceConfig config;
    private final CustomVoiceLibrary customVoices;
    private final ChatVoiceNotifier notifier;
    private final Object lock = new Object();
    private final ArrayDeque<SpeechRequest> waiting = new ArrayDeque<SpeechRequest>();
    private final ExecutorService worker;
    private final ExecutorService engineExecutor;
    private final Set<String> toastedTypes = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private volatile EnginePhase enginePhase = EnginePhase.STOPPED;
    private volatile String engineError = "";
    private volatile String lastErrorDetail = "";
    private volatile String sessionDeviceOverride = "";
    private volatile String currentHostLogPrefix = "";
    private volatile boolean shuttingDown;
    private volatile boolean cancelCurrent;
    private volatile boolean inWorld;
    private volatile long idleUnloadDeadlineNanos;
    private volatile boolean maintenanceStop;
    private boolean maintenanceRestartRequested;
    private boolean startAfterUnload;
    private boolean restartRequested;
    private boolean restartScheduled;
    private volatile long activeHostRequestId;
    private volatile String activePlayer = "";
    private HostProcessManager manager;
    private HostClient client;
    private volatile int droppedCount;
    private volatile int completedCount;

    public SpeechController(ChatVoiceConfig config, CustomVoiceLibrary customVoices) {
        this.config = config;
        this.customVoices = customVoices;
        this.notifier = new ChatVoiceNotifier(config);
        ThreadFactory tf = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-Worker");
                t.setDaemon(true);
                return t;
            }
        };
        this.worker = Executors.newSingleThreadExecutor(tf);
        ThreadFactory ef = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-Engine");
                t.setDaemon(true);
                return t;
            }
        };
        this.engineExecutor = Executors.newSingleThreadExecutor(ef);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                speechLoop();
            }
        });
    }

    // ------------------------------------------------------------------ lifecycle

    public void onWorldJoin() {
        inWorld = true;
        idleUnloadDeadlineNanos = 0L;
        if (config.speechEnabled) {
            startEngine();
        }
    }

    public void onWorldDisconnect() {
        inWorld = false;
        stopAll();
        long timeoutMs = Math.max(200L, Long.getLong("chatvoice.engineIdleTimeoutMs", 30000L).longValue());
        idleUnloadDeadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L;
    }

    public void onClientStopping() {
        idleUnloadDeadlineNanos = 0L;
        inWorld = false;
        shuttingDown = true;
        final HostClient c = client;
        final HostProcessManager m = manager;
        try {
            stopAll();
        } catch (Throwable ignored) {
            // shutting down
        }
        synchronized (lock) {
            lock.notifyAll();
        }
        engineExecutor.shutdownNow();
        worker.shutdownNow();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (c != null) {
                        c.shutdown(1000L);
                    }
                } catch (Throwable ignored) {
                    // ignore
                }
                try {
                    if (m != null) {
                        m.stop(1000L);
                    }
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }, "ChatVoice-Shutdown");
        t.setDaemon(true);
        t.start();
    }

    public void onClientTick(Minecraft mc) {
        ChatVoicePlaybackManager.tick(mc);
        if (!inWorld && idleUnloadDeadlineNanos > 0L && System.nanoTime() >= idleUnloadDeadlineNanos) {
            idleUnloadDeadlineNanos = 0L;
            scheduleIdleUnload();
        }
        HostClient c = client;
        if (enginePhase == EnginePhase.READY && c != null && c.isClosed()) {
            LOGGER.warn("ChatVoice host connection closed unexpectedly: {}", c.closeReason());
            String logDetail = hostLogErrorSummary(currentHostLogPrefix);
            String detail = logDetail.isEmpty() ? "host connection closed: " + c.closeReason() : logDetail;
            synchronized (lock) {
                enginePhase = EnginePhase.ERROR;
                engineError = detail;
                lastErrorDetail = detail;
                if (active != null) {
                    cancelCurrent = true;
                }
                lock.notifyAll();
            }
            boolean fallback = triggerGpuFallback(detail);
            try {
                stopAll();
            } catch (Throwable ignored) {
                // ignore
            }
            if (fallback) {
                applyDeviceChange();
            } else {
                notifier.toast(Component.translatable("chatvoice.toast.engine_error"));
            }
        }
    }

    // ------------------------------------------------------------------ engine

    private void scheduleIdleUnload() {
        synchronized (lock) {
            if (shuttingDown || inWorld || active != null || !waiting.isEmpty()
                    || enginePhase == EnginePhase.STOPPED || enginePhase == EnginePhase.STOPPING) {
                return;
            }
        }
        engineExecutor.execute(new Runnable() {
            @Override
            public void run() {
                unloadIdleEngine();
            }
        });
    }

    private void unloadIdleEngine() {
        HostClient oldClient;
        HostProcessManager oldManager;
        synchronized (lock) {
            if (shuttingDown || inWorld || active != null || !waiting.isEmpty()
                    || enginePhase == EnginePhase.STOPPED || enginePhase == EnginePhase.STOPPING) {
                return;
            }
            enginePhase = EnginePhase.STOPPING;
            oldClient = client;
            oldManager = manager;
            client = null;
            manager = null;
            if (active != null) {
                cancelCurrent = true;
            }
            lock.notifyAll();
        }
        LOGGER.info("ChatVoice engine unloading after 30 s without a world/server");
        stopPlaybackOnClientThread();
        stopHostQuietly(oldClient, oldManager);
        boolean restart;
        synchronized (lock) {
            enginePhase = EnginePhase.STOPPED;
            restart = startAfterUnload && !shuttingDown;
            startAfterUnload = false;
            engineError = "";
            lock.notifyAll();
        }
        if (restart) {
            startEngine();
        }
    }

    /**
     * Stops the Host asynchronously for model-package maintenance (deleting DLLs loaded by the
     * engine). The returned latch completes once the Host process has exited; the caller must
     * invoke {@link #resumeAfterMaintenance(boolean)} when maintenance finishes.
     */
    public MaintenanceStop stopEngineForMaintenance() {
        boolean wasRunning;
        boolean needStop;
        synchronized (lock) {
            if (shuttingDown) {
                MaintenanceStop stop = new MaintenanceStop(false);
                stop.complete();
                return stop;
            }
            wasRunning = enginePhase == EnginePhase.STARTING || enginePhase == EnginePhase.READY;
            needStop = wasRunning || enginePhase == EnginePhase.STOPPING || enginePhase == EnginePhase.ERROR
                    || manager != null || client != null;
            if (!needStop) {
                MaintenanceStop stop = new MaintenanceStop(false);
                stop.complete();
                return stop;
            }
            maintenanceStop = true;
            restartRequested = false;
            startAfterUnload = false;
            if (active != null) {
                cancelCurrent = true;
            }
        }
        final MaintenanceStop stop = new MaintenanceStop(wasRunning);
        engineExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    HostClient oldClient;
                    HostProcessManager oldManager;
                    synchronized (lock) {
                        oldClient = client;
                        oldManager = manager;
                        client = null;
                        manager = null;
                        if (enginePhase != EnginePhase.STOPPED) {
                            enginePhase = EnginePhase.STOPPING;
                        }
                        if (active != null) {
                            cancelCurrent = true;
                        }
                        lock.notifyAll();
                    }
                    stopPlaybackOnClientThread();
                    stopHostQuietly(oldClient, oldManager);
                    synchronized (lock) {
                        enginePhase = EnginePhase.STOPPED;
                        engineError = "";
                        lock.notifyAll();
                    }
                } finally {
                    stop.complete();
                }
            }
        });
        return stop;
    }

    public void resumeAfterMaintenance(boolean wasRunning) {
        boolean shouldStart;
        synchronized (lock) {
            maintenanceStop = false;
            shouldStart = !shuttingDown && config.speechEnabled
                    && (wasRunning || maintenanceRestartRequested);
            maintenanceRestartRequested = false;
        }
        if (shouldStart) {
            startEngine();
        }
    }

    public void startEngine() {
        synchronized (lock) {
            if (shuttingDown) {
                return;
            }
            if (maintenanceStop) {
                maintenanceRestartRequested = true;
                return;
            }
            if (enginePhase == EnginePhase.STOPPING) {
                startAfterUnload = true;
                return;
            }
            if (enginePhase == EnginePhase.STARTING || enginePhase == EnginePhase.READY) {
                return;
            }
            if (!config.hasHostPaths() || !config.hasModelPaths()) {
                enginePhase = EnginePhase.ERROR;
                engineError = "Host runtime or Qwen model files are not configured/found";
                LOGGER.error("ChatVoice cannot start: {} (hostExe={}, ipcDll={}, talker={}, tokenizer={})", engineError,
                        config.hostExe, config.ipcDll, config.talker, config.tokenizer);
                lock.notifyAll();
                notifier.toast(Component.translatable("chatvoice.toast.engine_error"));
                return;
            }
            enginePhase = EnginePhase.STARTING;
            engineError = "";
            toastedTypes.clear();
        }
        notifier.toast(Component.translatable("chatvoice.toast.engine_starting"));
        engineExecutor.execute(new Runnable() {
            @Override
            public void run() {
                doStartEngine();
            }
        });
    }

    /**
     * Applies a changed {@code config.device}: a running (or errored) engine is stopped and
     * started again with the new device on the engine thread. The client thread is never blocked.
     */
    public void applyDeviceChange() {
        synchronized (lock) {
            if (shuttingDown || enginePhase == EnginePhase.STOPPED) {
                return;
            }
            if (maintenanceStop) {
                maintenanceRestartRequested = true;
                return;
            }
            if (enginePhase == EnginePhase.STOPPING) {
                startAfterUnload = true;
                return;
            }
            restartRequested = true;
            if (restartScheduled) {
                return;
            }
            restartScheduled = true;
        }
        engineExecutor.execute(new Runnable() {
            @Override
            public void run() {
                restartLoop();
            }
        });
    }

    private void stopPlaybackOnClientThread() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        mc.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ChatVoicePlaybackManager.stopAll(mc);
                } catch (Throwable ignored) {
                    // client is shutting down
                }
            }
        });
    }

    private static void stopHostQuietly(HostClient c, HostProcessManager m) {
        try {
            if (c != null) {
                c.shutdown(1500L);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        try {
            if (m != null) {
                m.stop(2000L);
            }
        } catch (Throwable ignored) {
            // ignore
        }
    }

    private void restartLoop() {
        for (;;) {
            HostClient oldClient;
            HostProcessManager oldManager;
            synchronized (lock) {
                restartRequested = false;
                if (shuttingDown || enginePhase == EnginePhase.STOPPED || maintenanceStop) {
                    restartScheduled = false;
                    return;
                }
                oldClient = client;
                oldManager = manager;
                client = null;
                manager = null;
                enginePhase = EnginePhase.STARTING;
                engineError = "";
                toastedTypes.clear();
                if (active != null) {
                    cancelCurrent = true;
                }
                lock.notifyAll();
            }
            LOGGER.info("ChatVoice engine restarting (device={})", activeHostDevice());
            stopPlaybackOnClientThread();
            stopHostQuietly(oldClient, oldManager);
            if (shuttingDown || !config.speechEnabled || maintenanceStop) {
                synchronized (lock) {
                    enginePhase = EnginePhase.STOPPED;
                    restartScheduled = false;
                    lock.notifyAll();
                }
                return;
            }
            notifier.toast(Component.translatable("chatvoice.toast.engine_starting"));
            doStartEngine();
            synchronized (lock) {
                if (!restartRequested || shuttingDown) {
                    restartScheduled = false;
                    return;
                }
            }
        }
    }

    private static boolean hasEvent(HostClient c, String type) {
        return c.waitAny(Collections.singletonList((Predicate<Map<String, Object>>) e -> type.equals(e.get("type"))), 0L) != null;
    }

    private void processLifecycleToasts(HostClient c) {
        for (Map<String, Object> e : c.allEvents()) {
            Object t = e.get("type");
            if (!(t instanceof String)) {
                continue;
            }
            String type = (String) t;
            if (!toastedTypes.add(type)) {
                continue;
            }
            if ("MODEL_LOADING".equals(type)) {
                notifier.toast(Component.translatable("chatvoice.toast.model_loading"));
            } else if ("WARMUP_STARTED".equals(type)) {
                notifier.toast(Component.translatable("chatvoice.toast.warming_up"));
            }
        }
    }

    private void doStartEngine() {
        HostProcessManager mgr = null;
        try {
            config.refreshDerivedPaths();
            String device = activeHostDevice();
            String logPrefix = config.logDir().resolve("chatvoice-host-" + device).toString();
            currentHostLogPrefix = logPrefix;
            String accentDir = config.accentEnabled
                    ? config.storage().accentDir().toAbsolutePath().toString() : "";
            mgr = new HostProcessManager(config.hostExe, config.ipcDll, config.talker, config.tokenizer,
                    device, config.language, logPrefix, 1, accentDir, true);
            HostClient c = mgr.start();
            long deadline = System.nanoTime() + 300_000_000_000L;
            long startNs = System.nanoTime();
            boolean ready = false;
            boolean voicesRegistered = false;
            while (System.nanoTime() < deadline) {
                if (shuttingDown || maintenanceStop) {
                    c.shutdown(1000L);
                    mgr.stop(1000L);
                    synchronized (lock) {
                        enginePhase = EnginePhase.STOPPED;
                        restartScheduled = false;
                        lock.notifyAll();
                    }
                    return;
                }
                processLifecycleToasts(c);
                if (hasEvent(c, "ENGINE_ERROR")) {
                    throw new IOException("native engine reported ENGINE_ERROR; see host log " + logPrefix);
                }
                if (!voicesRegistered && hasEvent(c, "MODEL_READY")) {
                    BuiltinVoiceLibrary.registerAll(c);
                    customVoices.registerAll(c);
                    voicesRegistered = true;
                    LOGGER.info("ChatVoice: voices registered before warmup ({} ms after spawn)",
                            Long.valueOf((System.nanoTime() - startNs) / 1_000_000L));
                }
                if (hasEvent(c, "WARMUP_COMPLETE")) {
                    ready = true;
                    LOGGER.info("ChatVoice: engine warmup complete ({} ms after spawn)",
                            Long.valueOf((System.nanoTime() - startNs) / 1_000_000L));
                    break;
                }
                if (c.isClosed()) {
                    throw new IOException("host closed before ready: " + c.closeReason());
                }
                c.waitAny(Arrays.asList(
                        (Predicate<Map<String, Object>>) e -> "MODEL_READY".equals(e.get("type")),
                        (Predicate<Map<String, Object>>) e -> "WARMUP_COMPLETE".equals(e.get("type")),
                        (Predicate<Map<String, Object>>) e -> "ENGINE_ERROR".equals(e.get("type"))), 250L);
            }
            if (!ready) {
                throw new IOException("engine readiness timeout after 300 s");
            }
            if (!voicesRegistered) {
                BuiltinVoiceLibrary.registerAll(c);
                customVoices.registerAll(c);
                voicesRegistered = true;
            }
            synchronized (lock) {
                if (shuttingDown || maintenanceStop) {
                    c.shutdown(1000L);
                    mgr.stop(1000L);
                    enginePhase = EnginePhase.STOPPED;
                    restartScheduled = false;
                    lock.notifyAll();
                    return;
                }
                this.manager = mgr;
                this.client = c;
                this.enginePhase = EnginePhase.READY;
                this.engineError = "";
                lock.notifyAll();
            }
            processLifecycleToasts(c);
            notifier.toast(Component.translatable("chatvoice.toast.ready"));
            LOGGER.info("ChatVoice engine ready (device={}, host={})", device, config.hostExe);
            if (Boolean.getBoolean("chatvoice.testOnJoin")) {
                LOGGER.info("ChatVoice auto-test: enqueueing test phrase");
                enqueue(new SpeechRequest("ChatVoice", new UUID(0L, 0L),
                        "Привет! Это проверка голоса ChatVoice.", resolveVoice(config.defaultVoice), config.language,
                        (float) config.volume));
            }
        } catch (Throwable t) {
            LOGGER.error("ChatVoice engine startup failed", t);
            String detail = t.getMessage() == null ? t.toString() : t.getMessage();
            String logDetail = hostLogErrorSummary(currentHostLogPrefix);
            if (!logDetail.isEmpty()) {
                detail = logDetail;
            }
            lastErrorDetail = detail;
            boolean fallback = triggerGpuFallback(detail);
            synchronized (lock) {
                enginePhase = fallback ? EnginePhase.STOPPED : EnginePhase.ERROR;
                engineError = detail;
                manager = null;
                client = null;
                waiting.clear();
                lock.notifyAll();
            }
            if (!fallback) {
                notifier.toast(Component.translatable("chatvoice.toast.engine_error"));
            }
            if (mgr != null) {
                try {
                    mgr.stop(1500L);
                } catch (Throwable ignored) {
                    // ignore
                }
            }
            if (fallback) {
                startEngine();
            }
        }
    }

    // ------------------------------------------------------------------ queue/UI API

    /** Returns the live Host connection if the engine is READY, otherwise null. */
    public HostClient hostClient() {
        synchronized (lock) {
            return enginePhase == EnginePhase.READY ? client : null;
        }
    }

    public String engineError() {
        synchronized (lock) {
            return engineError;
        }
    }

    public String lastErrorDetail() {
        String d = lastErrorDetail;
        return d == null || d.isEmpty() ? engineError() : d;
    }

    /** Clears a temporary CPU fallback when the user explicitly changes the GPU/device choice. */
    public void clearSessionDeviceOverride() {
        sessionDeviceOverride = "";
    }

    private String activeHostDevice() {
        String override = sessionDeviceOverride;
        return override == null || override.isEmpty() ? config.hostDevice() : override;
    }

    private boolean triggerGpuFallback(String detail) {
        if ("cpu".equalsIgnoreCase(sessionDeviceOverride)) {
            return false;
        }
        if ("cpu".equalsIgnoreCase(activeHostDevice())) {
            return false;
        }
        if (!looksLikeOutOfMemory(detail)) {
            return false;
        }
        sessionDeviceOverride = "cpu";
        lastErrorDetail = detail;
        LOGGER.warn("ChatVoice GPU backend ran out of memory; falling back to CPU for this session ({})", detail);
        notifier.toast(Component.translatable("chatvoice.toast.gpu_fallback"));
        return true;
    }

    private static boolean looksLikeOutOfMemory(String text) {
        if (text == null) {
            return false;
        }
        String s = text.toLowerCase(Locale.ROOT);
        return s.contains("outofdevicememory") || s.contains("out of device memory")
                || s.contains("out of memory") || s.contains("failed to allocate")
                || s.contains("allocation failed") || s.contains("backend allocation failed");
    }

    private String hostLogErrorSummary(String logPrefix) {
        if (logPrefix == null || logPrefix.isEmpty()) {
            return "";
        }
        try {
            Path prefix = Paths.get(logPrefix);
            Path dir = prefix.getParent();
            String stem = prefix.getFileName().toString();
            if (dir == null || !Files.isDirectory(dir)) {
                return "";
            }
            Path newest = null;
            long newestTime = -1L;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, stem + "_gen*.log")) {
                for (Path p : ds) {
                    try {
                        long t = Files.getLastModifiedTime(p).toMillis();
                        if (t >= newestTime) {
                            newestTime = t;
                            newest = p;
                        }
                    } catch (IOException ignored) {
                        // ignore unreadable file
                    }
                }
            }
            if (newest == null) {
                return "";
            }
            List<String> lines = Files.readAllLines(newest, StandardCharsets.UTF_8);
            String lastError = "";
            int from = Math.max(0, lines.size() - 160);
            for (int i = from; i < lines.size(); i++) {
                String raw = lines.get(i);
                if (raw == null) {
                    continue;
                }
                String line = raw.trim();
                if (looksLikeOutOfMemory(line)) {
                    return clip(line, 220);
                }
                if (line.contains("[ERROR]") || line.contains("qt_init failed") || line.contains("FATAL:")) {
                    lastError = line;
                }
            }
            return clip(lastError, 220);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /**
     * Starts the engine on demand (for Voice Studio extraction) and waits on the caller's
     * background thread until READY, ERROR or timeout. Never call on the game thread.
     */
    public HostClient ensureEngineReady(long timeoutMs) {
        synchronized (lock) {
            if (shuttingDown) {
                return null;
            }
            if (enginePhase == EnginePhase.READY && client != null && !client.isClosed()) {
                return client;
            }
            if (enginePhase == EnginePhase.ERROR) {
                return null;
            }
        }
        startEngine();
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        synchronized (lock) {
            for (;;) {
                if (shuttingDown) {
                    return null;
                }
                if (enginePhase == EnginePhase.READY && client != null && !client.isClosed()) {
                    return client;
                }
                if (enginePhase == EnginePhase.ERROR) {
                    return null;
                }
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0L) {
                    return null;
                }
                try {
                    lock.wait(Math.min(remainingMs, 200L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
    }

    private String resolveVoice(String voiceId) {
        String v = ChatVoiceConfig.mapLegacyBuiltinVoice(voiceId == null ? "" : voiceId.trim());
        if (v.isEmpty()) {
            v = config.defaultVoice;
        }
        if (!customVoices.isKnownVoice(v)) {
            v = config.defaultVoice;
        }
        if (!customVoices.isKnownVoice(v)) {
            v = "serena";
        }
        return v;
    }

    public void enqueuePlayerChat(String playerName, UUID playerId, String text) {
        enqueuePlayerChat(playerName, playerId, text, config.defaultVoice, (float) config.volume);
    }

    /** Enqueues a player chat with the resolved per-player voice and effective volume (0..2). */
    public void enqueuePlayerChat(String playerName, UUID playerId, String text, String voiceId, float volume) {
        String v = resolveVoice(voiceId);
        enqueue(new SpeechRequest(playerName, playerId, text, v, config.language, volume));
    }

    private void enqueue(SpeechRequest req) {
        if (!config.speechEnabled || shuttingDown) {
            return;
        }
        if (req.text == null) {
            return;
        }
        EnginePhase phase = enginePhase;
        if (phase == EnginePhase.STOPPED || phase == EnginePhase.STOPPING) {
            startEngine();
        }
        synchronized (lock) {
            if (enginePhase == EnginePhase.ERROR) {
                return;
            }
            int max = Math.max(1, config.maxQueue);
            while (waiting.size() >= max) {
                SpeechRequest dropped = waiting.pollFirst();
                droppedCount++;
                LOGGER.warn("ChatVoice queue full; dropped oldest waiting message from {}", dropped == null ? "?" : dropped.playerName);
            }
            waiting.addLast(req);
            lock.notifyAll();
        }
    }

    public void playTestPhrase() {
        playTestPhrase(null);
    }

    /** Plays the test phrase with an explicit voice (empty falls back to the configured default). */
    public void playTestPhrase(String voiceId) {
        if (!config.speechEnabled) {
            return;
        }
        String v = resolveVoice(voiceId);
        notifier.toast(Component.translatable("chatvoice.toast.voice_test"));
        enqueue(new SpeechRequest("ChatVoice", new UUID(0L, 0L), "Привет! Так звучит мой голос в ChatVoice.",
                v, config.language, (float) config.volume));
    }

    public void toggleSpeech() {
        config.speechEnabled = !config.speechEnabled;
        config.save();
        if (!config.speechEnabled) {
            stopAll();
        } else if (enginePhase == EnginePhase.STOPPED) {
            startEngine();
        }
    }

    /** Clears waiting requests and stops the active utterance (client thread). */
    public void stopAll() {
        synchronized (lock) {
            waiting.clear();
            if (active != null) {
                cancelCurrent = true;
            }
            lock.notifyAll();
        }
        try {
            ChatVoicePlaybackManager.stopAll(Minecraft.getInstance());
        } catch (Throwable ignored) {
            // Minecraft not available during shutdown
        }
    }

    public boolean isSpeechEnabled() {
        return config.speechEnabled;
    }

    public String engineStateLabel() {
        switch (enginePhase) {
            case READY:
                return "ready";
            case STARTING:
                return "starting";
            case ERROR:
                return "error";
            case STOPPING:
            default:
                return "stopped";
        }
    }

    public int waitingCount() {
        synchronized (lock) {
            return waiting.size();
        }
    }

    public String activeLabel() {
        return activePlayer.isEmpty() ? "-" : activePlayer;
    }

    public int droppedCount() {
        return droppedCount;
    }

    public int completedCount() {
        return completedCount;
    }

    // ------------------------------------------------------------------ worker

    private SpeechRequest active;

    private void speechLoop() {
        for (;;) {
            SpeechRequest req = null;
            boolean needStart = false;
            synchronized (lock) {
                while (!shuttingDown && (waiting.isEmpty() || enginePhase == EnginePhase.STARTING)) {
                    try {
                        lock.wait(250L);
                    } catch (InterruptedException e) {
                        if (shuttingDown) {
                            return;
                        }
                    }
                }
                if (shuttingDown) {
                    return;
                }
                if (enginePhase == EnginePhase.STOPPING) {
                    try {
                        lock.wait(100L);
                    } catch (InterruptedException e) {
                        if (shuttingDown) {
                            return;
                        }
                    }
                    continue;
                }
                if (enginePhase == EnginePhase.STOPPED) {
                    needStart = !waiting.isEmpty() && config.speechEnabled;
                } else if (enginePhase == EnginePhase.ERROR) {
                    if (!waiting.isEmpty()) {
                        LOGGER.warn("ChatVoice dropping {} queued message(s): engine not ready", waiting.size());
                        waiting.clear();
                    }
                    continue;
                } else if (enginePhase != EnginePhase.READY) {
                    continue;
                } else {
                    req = waiting.pollFirst();
                    if (req == null) {
                        continue;
                    }
                    active = req;
                    activePlayer = req.playerName;
                    cancelCurrent = false;
                    activeHostRequestId = 0L;
                    lock.notifyAll();
                }
            }
            if (needStart) {
                startEngine();
                continue;
            }
            if (req == null) {
                continue;
            }
            try {
                processRequest(req);
            } catch (Throwable t) {
                LOGGER.error("ChatVoice speech task failed", t);
            } finally {
                synchronized (lock) {
                    active = null;
                    activePlayer = "";
                    cancelCurrent = false;
                    activeHostRequestId = 0L;
                    lock.notifyAll();
                }
            }
        }
    }

    private static final class FrameView {
        static boolean isFor(Map<String, Object> e, long id) {
            Object v = e.get("id");
            return v instanceof Number && ((Number) v).longValue() == id;
        }

        static boolean isTerminal(Map<String, Object> e, long id) {
            if (!isFor(e, id)) {
                return false;
            }
            Object t = e.get("type");
            return "SYNTHESIS_COMPLETED".equals(t) || "SYNTHESIS_FAILED".equals(t) || "SYNTHESIS_CANCELLED".equals(t);
        }
    }

    private void cancelHost(HostClient c, long id) {
        if (c == null || id == 0L) {
            return;
        }
        try {
            c.cancel(id);
        } catch (Throwable t) {
            LOGGER.debug("ChatVoice cancel request failed: {}", t.toString());
        }
    }

    private static void logPlaybackLatency(SpeechRequest req, long hostId, long acceptedNs, boolean buffered) {
        long now = System.nanoTime();
        long queueMs = req.enqueuedNanos == 0L ? 0L : Math.max(0L, (acceptedNs - req.enqueuedNanos) / 1_000_000L);
        long acceptedToPlaybackMs = Math.max(0L, (now - acceptedNs) / 1_000_000L);
        long totalMs = req.enqueuedNanos == 0L ? acceptedToPlaybackMs
                : Math.max(0L, (now - req.enqueuedNanos) / 1_000_000L);
        LOGGER.info("ChatVoice latency for {} (id={}, buffered={}): queueWaitMs={}, acceptToPlaybackMs={}, totalMs={}",
                req.playerName, Long.valueOf(hostId), Boolean.valueOf(buffered), Long.valueOf(queueMs),
                Long.valueOf(acceptedToPlaybackMs), Long.valueOf(totalMs));
    }

    private boolean processRequest(SpeechRequest req) {
        HostClient c;
        synchronized (lock) {
            c = client;
            if (c == null || enginePhase != EnginePhase.READY) {
                return false;
            }
        }
        ChatVoiceAudioStream stream = new ChatVoiceAudioStream(req.volume);
        ChatVoicePlaybackManager.Playback playback = null;
        long hostId = 0L;
        boolean started = false;
        boolean eos = false;
        boolean terminalCompleted = false;
        boolean terminalFailed = false;
        long deadline = System.nanoTime() + 600_000_000_000L;
        try {
            hostId = c.beginSynthesize(req.text, req.voiceId, req.language, Long.valueOf(43L), Boolean.TRUE);
            activeHostRequestId = hostId;
            final long hid = hostId;
            Map<String, Object> accepted = c.waitAny(Arrays.asList(
                    (Predicate<Map<String, Object>>) e -> FrameView.isFor(e, hid) && "SYNTHESIS_ACCEPTED".equals(e.get("type")),
                    (Predicate<Map<String, Object>>) e -> FrameView.isFor(e, hid) && "ERROR".equals(e.get("type"))), 20000L);
            if (accepted == null || "ERROR".equals(accepted.get("type"))) {
                LOGGER.warn("ChatVoice synthesis rejected for {}: {}", req.playerName, accepted);
                return false;
            }
            long acceptedNs = System.nanoTime();
            boolean buffered = Boolean.TRUE.equals(accepted.get("buffered"));
            int processed = 0;
            Map<String, Object> terminal = null;
            while (true) {
                if (cancelCurrent) {
                    cancelHost(c, hostId);
                    if (playback != null) {
                        ChatVoicePlaybackManager.stop(playback);
                    }
                    closeQuietly(stream);
                    return false;
                }
                List<HostClient.AudioFrame> frames = c.framesFor(hostId);
                for (; processed < frames.size(); processed++) {
                    HostClient.AudioFrame f = frames.get(processed);
                    if (f.eos) {
                        eos = true;
                        stream.markEof();
                    } else if (f.nSamples > 0) {
                        if (!stream.offerFloat32Le(f.data, f.nSamples)) {
                            LOGGER.warn("ChatVoice audio queue overflow for {}", req.playerName);
                            cancelHost(c, hostId);
                            closeQuietly(stream);
                            return false;
                        }
                    }
                }
                if (terminal == null) {
                    terminal = c.waitAny(Collections.singletonList(
                            (Predicate<Map<String, Object>>) e -> FrameView.isTerminal(e, hid)), 20L);
                }
                if (terminal != null) {
                    String tt = String.valueOf(terminal.get("type"));
                    if ("SYNTHESIS_FAILED".equals(tt)) {
                        String code = String.valueOf(terminal.get("code"));
                        String message = String.valueOf(terminal.get("message"));
                        LOGGER.warn("ChatVoice synthesis failed id={} code={} message={}", hostId, code, message);
                        String logDetail = hostLogErrorSummary(currentHostLogPrefix);
                        String detail = logDetail.isEmpty() ? code + ": " + message : logDetail;
                        lastErrorDetail = detail;
                        engineError = detail;
                        terminalFailed = true;
                        if (triggerGpuFallback(detail)) {
                            applyDeviceChange();
                        }
                    } else if ("SYNTHESIS_CANCELLED".equals(tt)) {
                        terminalFailed = true;
                    } else if ("SYNTHESIS_COMPLETED".equals(tt)) {
                        terminalCompleted = true;
                    }
                }
                if (terminalFailed) {
                    break;
                }
                if (!started) {
                    boolean enough = (buffered && terminalCompleted && eos)
                            || (!buffered && (stream.queuedBytes() >= PREBUFFER_BYTES || eos))
                            || (terminalCompleted && eos);
                    if (enough) {
                        if (stream.queuedBytes() == 0L && eos) {
                            LOGGER.warn("ChatVoice empty audio for {}", req.playerName);
                            return false;
                        }
                        playback = ChatVoicePlaybackManager.start(Minecraft.getInstance(), stream, req.volume);
                        if (playback == null) {
                            LOGGER.warn("ChatVoice failed to start Minecraft playback for {}", req.playerName);
                            cancelHost(c, hostId);
                            closeQuietly(stream);
                            return false;
                        }
                        started = true;
                        logPlaybackLatency(req, hostId, acceptedNs, buffered);
                        LOGGER.info("ChatVoice playback started for {} (id={}, buffered={}, queuedBytes={})",
                                req.playerName, Long.valueOf(hostId), Boolean.valueOf(buffered),
                                Long.valueOf(stream.queuedBytes()));
                    }
                }
                if (terminalCompleted && eos) {
                    break;
                }
                if (System.nanoTime() > deadline) {
                    LOGGER.warn("ChatVoice synthesis timeout for {} (id={})", req.playerName, hostId);
                    cancelHost(c, hostId);
                    if (playback != null) {
                        ChatVoicePlaybackManager.stop(playback);
                    }
                    closeQuietly(stream);
                    return false;
                }
            }
            if (terminalFailed || !terminalCompleted) {
                if (playback != null) {
                    ChatVoicePlaybackManager.stop(playback);
                }
                closeQuietly(stream);
                return false;
            }
            if (!started) {
                playback = ChatVoicePlaybackManager.start(Minecraft.getInstance(), stream, req.volume);
                if (playback == null) {
                    closeQuietly(stream);
                    return false;
                }
                started = true;
                logPlaybackLatency(req, hostId, acceptedNs, buffered);
            }
            if (cancelCurrent) {
                cancelHost(c, hostId);
                ChatVoicePlaybackManager.stop(playback);
                closeQuietly(stream);
                return false;
            }
            boolean finished = playback.awaitFinished(600_000L);
            if (finished) {
                completedCount++;
                LOGGER.info("ChatVoice playback finished for {}: underruns={}", req.playerName,
                        Long.valueOf(stream.underruns()));
                return true;
            }
            if (cancelCurrent) {
                ChatVoicePlaybackManager.stop(playback);
                closeQuietly(stream);
                return false;
            }
            LOGGER.warn("ChatVoice playback did not complete for {} (finished={}, underruns={}, eofDelivered={})",
                    req.playerName, Boolean.valueOf(playback.isFinished()), Long.valueOf(stream.underruns()),
                    Boolean.valueOf(stream.isEofDelivered()));
            ChatVoicePlaybackManager.stop(playback);
            closeQuietly(stream);
            cancelHost(c, hostId);
            return false;
        } catch (Throwable t) {
            LOGGER.error("ChatVoice synthesis error for {}", req.playerName, t);
            if (playback != null) {
                ChatVoicePlaybackManager.stop(playback);
            }
            closeQuietly(stream);
            if (hostId != 0L) {
                cancelHost(c, hostId);
            }
            return false;
        } finally {
            activeHostRequestId = 0L;
        }
    }

    private static void closeQuietly(ChatVoiceAudioStream stream) {
        try {
            stream.close();
        } catch (Exception ignored) {
            // ignore
        }
    }
}
