package dev.chatvoice.fabric.model;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.model.ModelManifest;
import dev.chatvoice.core.net.ResumableDownload;
import dev.chatvoice.core.storage.ChatVoiceStorage;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.runtime.RuntimeBootstrap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Model/ASR manager: embedded manifest, SHA-256 verification, in-place adoption of the
 * existing Qwen model and resumable HTTP downloads for the optional ASR packages.
 * All heavy IO runs on one daemon worker; UI reads volatile states.
 */
public final class ModelManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final String MANIFEST_RESOURCE = "/assets/chatvoice/model_manifest.json";

    public static final class ItemStatus {
        public volatile String state = "unknown";
        public volatile boolean present;
        public volatile long verifiedBytes;
        public volatile long totalBytes;
        public volatile String message = "";
        public volatile String path = "";
        public volatile boolean external;
        public volatile boolean managed;
    }

    private final ChatVoiceConfig config;
    private final ModelManifest manifest;
    private final Map<String, ItemStatus> statuses = new ConcurrentHashMap<String, ItemStatus>();
    private final ExecutorService worker;
    private final Object opLock = new Object();

    private volatile boolean verifying;
    private volatile String verifyingItem = "";
    private volatile String globalMessage = "";
    private volatile String activeDownload = "";
    private volatile boolean installingQueue;
    private final Deque<String> installQueue = new ArrayDeque<String>();
    private volatile boolean pauseRequested;
    private volatile boolean cancelRequested;
    private volatile boolean verifyAllDone;
    private volatile boolean verifyAllStarted;
    private final String loadError;

    public ModelManager(ChatVoiceConfig config) {
        this.config = config;
        ModelManifest m = null;
        String error = "";
        try {
            m = loadManifest();
            for (ModelManifest.Item item : m.items) {
                ItemStatus s = new ItemStatus();
                initStatus(item, s);
                statuses.put(item.id, s);
            }
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.toString() : t.getMessage();
            LOGGER.error("ChatVoice: failed to load model manifest: {}", error);
        }
        this.manifest = m;
        this.loadError = error;
        ThreadFactory tf = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-Models");
                t.setDaemon(true);
                return t;
            }
        };
        this.worker = Executors.newSingleThreadExecutor(tf);
    }

    private static ModelManifest loadManifest() throws IOException {
        InputStream in = ModelManager.class.getResourceAsStream(MANIFEST_RESOURCE);
        if (in == null) {
            throw new IOException("missing embedded " + MANIFEST_RESOURCE);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return ModelManifest.parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            in.close();
        }
    }

    private static boolean isModelKind(ModelManifest.Item item) {
        return "model".equals(item.kind) || "asr-model".equals(item.kind);
    }

    private Path storageRootFor(ModelManifest.Item item) {
        return isModelKind(item) ? config.storage().modelsDir() : config.storage().dataDir();
    }

    private void initStatus(ModelManifest.Item item, ItemStatus s) {
        boolean external = "model".equals(item.kind);
        s.external = external;
        Path p = resolvedPath(item);
        s.path = p == null ? "" : p.toString();
        Path base = storageRootFor(item);
        s.managed = !external && p != null && p.normalize().startsWith(base.normalize());
        s.totalBytes = item.size;
    }

    private Path resolvedPath(ModelManifest.Item item) {
        ChatVoiceStorage st = config.storage();
        if ("qwen-talker".equals(item.id)) {
            Path p = nonEmptyPath(config.talker);
            return p != null ? p : st.qwenFile(ChatVoiceStorage.TALKER_FILE);
        }
        if ("qwen-tokenizer".equals(item.id)) {
            Path p = nonEmptyPath(config.tokenizer);
            return p != null ? p : st.qwenFile(ChatVoiceStorage.TOKENIZER_FILE);
        }
        if ("whisper-model".equals(item.id)) {
            Path p = nonEmptyPath(config.asrModel);
            return p != null ? p : st.whisperModelFile();
        }
        if (isModelKind(item)) {
            return st.modelsDir().resolve(item.path).normalize();
        }
        return st.dataDir().resolve(item.path).normalize();
    }

    private Path targetPathFor(ModelManifest.Item item) {
        ChatVoiceStorage st = config.storage();
        if ("qwen-talker".equals(item.id)) {
            return st.qwenFile(ChatVoiceStorage.TALKER_FILE).toAbsolutePath().normalize();
        }
        if ("qwen-tokenizer".equals(item.id)) {
            return st.qwenFile(ChatVoiceStorage.TOKENIZER_FILE).toAbsolutePath().normalize();
        }
        if ("whisper-model".equals(item.id)) {
            return st.whisperModelFile().toAbsolutePath().normalize();
        }
        if (isModelKind(item)) {
            return st.modelsDir().resolve(item.path).toAbsolutePath().normalize();
        }
        return st.dataDir().resolve(item.path).toAbsolutePath().normalize();
    }

    /** Download/archive destination: packages must always land in downloadsDir, never in install dirs. */
    private Path downloadTargetFor(ModelManifest.Item item) {
        if (item.isPackage()) {
            return config.downloadsDir().resolve(item.id + ".zip").toAbsolutePath().normalize();
        }
        return targetPathFor(item);
    }

    private static Path nonEmptyPath(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Paths.get(raw.trim()).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public List<ModelManifest.Item> items() {
        if (manifest == null) {
            return Collections.emptyList();
        }
        return manifest.items;
    }

    public ModelManifest.Item item(int index) {
        List<ModelManifest.Item> list = items();
        if (list.isEmpty()) {
            return null;
        }
        int i = ((index % list.size()) + list.size()) % list.size();
        return list.get(i);
    }

    public ModelManifest.Item find(String id) {
        return manifest == null || id == null ? null : manifest.find(id);
    }

    public ItemStatus status(String id) {
        return id == null ? null : statuses.get(id);
    }

    public String loadError() {
        return loadError;
    }

    public String globalMessage() {
        return globalMessage;
    }

    public boolean isVerifying() {
        return verifying;
    }

    public String verifyingItem() {
        return verifyingItem;
    }

    public String activeDownload() {
        return activeDownload;
    }

    public boolean queueInstalling() {
        return installingQueue;
    }

    public boolean busy() {
        return verifying || installingQueue || (activeDownload != null && !activeDownload.isEmpty());
    }

    /** Sum of all manifest item sizes (full installation weight, including optional items). */
    public long manifestTotalBytes() {
        if (manifest == null) {
            return 0L;
        }
        long sum = 0L;
        for (ModelManifest.Item item : manifest.items) {
            if (item.size > 0L) {
                sum += item.size;
            }
        }
        return sum;
    }

    public long itemsTotalBytes(String... ids) {
        if (manifest == null || ids == null) {
            return 0L;
        }
        long sum = 0L;
        for (String id : ids) {
            ModelManifest.Item item = manifest.find(id);
            if (item != null && item.size > 0L) {
                sum += item.size;
            }
        }
        return sum;
    }

    /** Bytes already installed or downloaded for a group (queue-aware, capped by item size). */
    public long groupDoneBytes(String... ids) {
        if (manifest == null || ids == null) {
            return 0L;
        }
        long sum = 0L;
        for (String id : ids) {
            ModelManifest.Item item = manifest.find(id);
            if (item == null) {
                continue;
            }
            ItemStatus s = statuses.get(id);
            if (isAccepted(s) || (item.isPackage() && packageFilesPresent(item))) {
                sum += Math.max(0L, item.size);
            } else if (s != null && ("downloading".equals(s.state) || "paused".equals(s.state))) {
                long cap = item.size > 0L ? item.size : s.totalBytes;
                sum += Math.max(0L, Math.min(cap, s.verifiedBytes));
            }
        }
        return sum;
    }

    public double groupFraction(String... ids) {
        long total = itemsTotalBytes(ids);
        if (total <= 0L) {
            return 0.0D;
        }
        double f = (double) groupDoneBytes(ids) / (double) total;
        return Math.max(0.0D, Math.min(1.0D, f));
    }

    /** First item in the group currently paused, or empty. */
    public String pausedId(String... ids) {
        if (manifest == null || ids == null) {
            return "";
        }
        for (String id : ids) {
            ItemStatus s = statuses.get(id);
            if (s != null && "paused".equals(s.state)) {
                return id;
            }
        }
        return "";
    }

    public boolean hasPausedDownload() {
        for (ItemStatus s : statuses.values()) {
            if (s != null && "paused".equals(s.state)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPausedOutside(String... ids) {
        for (Map.Entry<String, ItemStatus> e : statuses.entrySet()) {
            ItemStatus s = e.getValue();
            if (s == null || !"paused".equals(s.state)) {
                continue;
            }
            boolean inside = false;
            if (ids != null) {
                for (String id : ids) {
                    if (id != null && id.equals(e.getKey())) {
                        inside = true;
                        break;
                    }
                }
            }
            if (!inside) {
                return true;
            }
        }
        return false;
    }

    public boolean asrVerified() {
        return isAccepted(statuses.get("whisper-binary")) && isAccepted(statuses.get("whisper-model"));
    }

    private boolean packageFilesPresent(ModelManifest.Item item) {
        Path dir = config.storage().dataDir().resolve(item.path).normalize();
        if (!Files.isDirectory(dir)) {
            return false;
        }
        for (String f : item.files) {
            if (!Files.isRegularFile(dir.resolve(f))) {
                return false;
            }
        }
        if (packageRequiresMarker(item)) {
            return packageMarkerMatches(dir, item.sha256);
        }
        return true;
    }

    private static boolean packageRequiresMarker(ModelManifest.Item item) {
        return "runtime-cuda".equals(item.id) || "accent-package".equals(item.kind);
    }

    private static boolean packageMarkerMatches(Path dir, String sha256) {
        if (sha256 == null || sha256.isEmpty()) {
            return false;
        }
        Path marker = dir.resolve(".package-sha256");
        try {
            return Files.isRegularFile(marker)
                    && sha256.trim().equalsIgnoreCase(new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            return false;
        }
    }

    private static void writePackageMarker(Path dir, String sha256) throws IOException {
        if (sha256 == null || sha256.isEmpty()) {
            return;
        }
        Files.write(dir.resolve(".package-sha256"), (sha256.trim() + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private boolean installedForGuard(ModelManifest.Item item, ItemStatus s) {
        if (isAccepted(s)) {
            return true;
        }
        return item.isPackage() && packageFilesPresent(item);
    }

    private boolean groupInstalledGuard(String... ids) {
        if (manifest == null || ids == null) {
            return false;
        }
        for (String id : ids) {
            ModelManifest.Item item = manifest.find(id);
            ItemStatus s = statuses.get(id);
            if (item == null || !installedForGuard(item, s)) {
                return false;
            }
        }
        return true;
    }

    public boolean modelDownloadConfigured() {
        if (manifest == null) {
            return false;
        }
        ModelManifest.Item t = manifest.find("qwen-talker");
        ModelManifest.Item k = manifest.find("qwen-tokenizer");
        return t != null && k != null && !t.url.isEmpty() && !k.url.isEmpty();
    }

    public boolean qwenModelInstalled() {
        ChatVoiceStorage st = config.storage();
        return Files.isRegularFile(st.qwenFile(ChatVoiceStorage.TALKER_FILE))
                && Files.isRegularFile(st.qwenFile(ChatVoiceStorage.TOKENIZER_FILE));
    }

    /** Both Qwen files exist and passed size/SHA-256 verification (or were installed/adopted). */
    public boolean qwenModelVerified() {
        ItemStatus t = statuses.get("qwen-talker");
        ItemStatus k = statuses.get("qwen-tokenizer");
        return isAccepted(t) && isAccepted(k);
    }

    private static boolean isAccepted(ItemStatus s) {
        return s != null && s.present && ("verified".equals(s.state) || "installed".equals(s.state)
                || "adopted".equals(s.state));
    }

    public void shutdown() {
        worker.shutdownNow();
    }

    // ------------------------------------------------------------------ verification

    public void verifyAll(boolean force) {
        if (manifest == null) {
            return;
        }
        synchronized (opLock) {
            if (activeDownload != null && !activeDownload.isEmpty()) {
                globalMessage = "Download in progress; finish or cancel it first";
                return;
            }
            if (verifying) {
                return;
            }
            if (!force && verifyAllDone) {
                return;
            }
            if (!force && verifyAllStarted) {
                return;
            }
            verifyAllStarted = true;
            verifying = true;
            verifyAllDone = false;
            verifyingItem = "";
            globalMessage = "";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        int okCount = 0;
                        int missing = 0;
                        for (ModelManifest.Item item : manifest.items) {
                            verifyingItem = item.id;
                            verifyItemBlocking(item);
                            ItemStatus s = statuses.get(item.id);
                            if (s != null && s.present) {
                                okCount++;
                            } else {
                                missing++;
                            }
                        }
                        verifyAllDone = true;
                        globalMessage = "Verified " + okCount + " item(s); missing/invalid: " + missing;
                    } catch (Throwable t) {
                        LOGGER.warn("ChatVoice: verifyAll failed: {}", t.toString());
                        globalMessage = "Verification failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                }
            });
        }
    }

    public void verifyOne(final String id) {
        if (manifest == null) {
            return;
        }
        final ModelManifest.Item item = manifest.find(id);
        if (item == null) {
            return;
        }
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            verifying = true;
            verifyingItem = id;
            globalMessage = "Checking " + id + "...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        verifyItemBlocking(item);
                        ItemStatus s = statuses.get(id);
                        globalMessage = id + ": " + (s == null ? "unknown" : s.state);
                    } catch (Throwable t) {
                        globalMessage = "Verification failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                }
            });
        }
    }

    private void verifyItemBlocking(ModelManifest.Item item) {
        ItemStatus s = statuses.get(item.id);
        if (s == null) {
            return;
        }
        synchronized (opLock) {
            // keep path/managed metadata current (config may have changed)
        }
        boolean external = "model".equals(item.kind);
        s.external = external;
        Path p = resolvedPath(item);
        s.path = p == null ? "" : p.toString();
        Path base = storageRootFor(item);
        s.managed = !external && p != null && p.normalize().startsWith(base.normalize());
        s.message = "";
        s.verifiedBytes = 0L;
        if (item.isPackage()) {
            Path dir = config.storage().dataDir().resolve(item.path).normalize();
            s.path = dir.toString();
            s.totalBytes = item.files.size();
            List<String> missing = new ArrayList<String>();
            for (String f : item.files) {
                if (!Files.isRegularFile(dir.resolve(f))) {
                    missing.add(f);
                }
            }
            if (missing.isEmpty() && packageRequiresMarker(item)
                    && !packageMarkerMatches(dir, item.sha256)) {
                s.state = "missing";
                s.present = false;
                s.message = "package update available";
                return;
            }
            if (missing.isEmpty()) {
                s.state = "installed";
                s.present = true;
                s.verifiedBytes = item.files.size();
            } else {
                s.state = "missing";
                s.present = false;
                s.message = "missing: " + String.join(", ", missing);
            }
            return;
        }
        if (p == null || !Files.isRegularFile(p)) {
            s.state = "missing";
            s.present = false;
            s.message = "file not found";
            return;
        }
        long size;
        try {
            size = Files.size(p);
        } catch (IOException e) {
            s.state = "missing";
            s.present = false;
            s.message = friendly(e);
            return;
        }
        s.totalBytes = item.size > 0L ? item.size : size;
        if (item.size > 0L && size != item.size) {
            s.state = "missing";
            s.present = false;
            s.message = "size mismatch: found " + size + ", expected " + item.size;
            return;
        }
        if (item.sha256.isEmpty()) {
            s.state = "verified";
            s.present = true;
            s.verifiedBytes = size;
            return;
        }
        s.state = "verifying";
        s.present = false;
        String actual;
        try {
            actual = sha256WithProgress(p, s);
        } catch (IOException e) {
            s.state = "error";
            s.message = friendly(e);
            return;
        }
        if (!item.sha256.equalsIgnoreCase(actual)) {
            s.state = "missing";
            s.present = false;
            s.verifiedBytes = 0L;
            s.message = "SHA-256 mismatch";
            return;
        }
        s.state = "verified";
        s.present = true;
        s.verifiedBytes = size;
        s.totalBytes = size;
    }

    private static String sha256WithProgress(Path file, ItemStatus s) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = new BufferedInputStream(Files.newInputStream(file), 1024 * 1024);
            try {
                byte[] buf = new byte[1024 * 1024];
                int n;
                long total = 0L;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        md.update(buf, 0, n);
                        total += n;
                        s.verifiedBytes = total;
                    }
                }
            } finally {
                in.close();
            }
            byte[] d = md.digest();
            char[] hex = "0123456789abcdef".toCharArray();
            char[] out = new char[d.length * 2];
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = hex[v >>> 4];
                out[i * 2 + 1] = hex[v & 0x0F];
            }
            return new String(out);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    // ------------------------------------------------------------------ adoption

    public void adopt(final String id) {
        if (manifest == null) {
            return;
        }
        final ModelManifest.Item item = manifest.find(id);
        if (item == null || !"model".equals(item.kind)) {
            return;
        }
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            verifying = true;
            verifyingItem = id;
            globalMessage = "Adopting " + id + "...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        verifyItemBlocking(item);
                        ItemStatus s = statuses.get(id);
                        if (s == null) {
                            return;
                        }
                        if (!s.present) {
                            s.state = "error";
                            if (s.message.isEmpty()) {
                                s.message = "verification failed";
                            }
                            globalMessage = "Cannot adopt " + id + ": " + s.message;
                            return;
                        }
                        Path p = resolvedPath(item);
                        if (p != null) {
                            if ("qwen-talker".equals(id)) {
                                config.talker = p.toString();
                            } else if ("qwen-tokenizer".equals(id)) {
                                config.tokenizer = p.toString();
                            }
                        }
                        config.refreshDerivedPaths();
                        config.save();
                        s.state = "adopted";
                        s.message = "adopted in place (not copied)";
                        globalMessage = "Adopted " + id + " in place";
                    } catch (Throwable t) {
                        globalMessage = "Adopt failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                }
            });
        }
    }

    /**
     * Point storage at an existing local Qwen3-TTS folder (no copy): the selected
     * folder, its qwen3-tts-1.7b-ru-stress subfolder, or one matching child is scanned.
     * Both files are size/SHA-256 checked against the manifest before saving modelsDir.
     */
    public void adoptModelFolder(final String rawFolder) {
        if (manifest == null) {
            return;
        }
        if (rawFolder == null || rawFolder.trim().isEmpty()) {
            globalMessage = "Select a model folder";
            return;
        }
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            verifying = true;
            verifyingItem = "model-folder";
            globalMessage = "Scanning model folder...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Path selected = parsePath(rawFolder);
                        if (selected == null || !Files.isDirectory(selected)) {
                            globalMessage = "Folder not found";
                            return;
                        }
                        Path root = ChatVoiceStorage.findQwenModelsRoot(selected);
                        if (root == null) {
                            globalMessage = "No Qwen3-TTS model files found in the selected folder";
                            return;
                        }
                        connectQwenRoot(root);
                    } catch (Throwable t) {
                        globalMessage = "Folder scan failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                }
            });
        }
    }

    /** Points modelsDir at a folder: internal Qwen pair if found (SHA-checked), empty folder otherwise. */
    public void configureModelsFolder(final String rawFolder) {
        if (manifest == null) {
            return;
        }
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            verifying = true;
            verifyingItem = "models-folder";
            globalMessage = "Scanning models folder...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    boolean verifyAfter = false;
                    try {
                        verifyAfter = configureModelsFolderBlocking(rawFolder);
                    } catch (Throwable t) {
                        globalMessage = "Folder scan failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                    if (verifyAfter) {
                        verifyAll(true);
                    }
                }
            });
        }
    }

    private boolean configureModelsFolderBlocking(String rawFolder) throws IOException {
        String raw = rawFolder == null ? "" : rawFolder.trim();
        if (raw.isEmpty()) {
            config.storage().setModelsDir(null);
            config.storage().save();
            config.refreshDerivedPaths();
            globalMessage = "Models folder reset to default";
            return true;
        }
        Path selected = parsePath(raw);
        if (selected == null) {
            globalMessage = "Invalid models folder";
            return false;
        }
        if (!Files.exists(selected)) {
            Files.createDirectories(selected);
        }
        if (!Files.isDirectory(selected)) {
            globalMessage = "Models folder is not a directory";
            return false;
        }
        Path root = ChatVoiceStorage.findQwenModelsRoot(selected);
        if (root != null) {
            connectQwenRoot(root);
            return false;
        }
        config.storage().setModelsDir(selected.toString());
        config.storage().save();
        config.refreshDerivedPaths();
        globalMessage = "Models folder set: " + selected;
        return true;
    }

    /** Changes the shared data folder (runtime/IPC are re-extracted there; old files stay untouched). */
    public void configureDataFolder(final String rawFolder) {
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            verifying = true;
            verifyingItem = "data-folder";
            globalMessage = "Preparing data folder...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    boolean verifyAfter = false;
                    try {
                        verifyAfter = configureDataFolderBlocking(rawFolder);
                    } catch (Throwable t) {
                        globalMessage = "Data folder failed: " + friendly(t);
                    } finally {
                        verifyingItem = "";
                        verifying = false;
                    }
                    if (verifyAfter) {
                        verifyAll(true);
                    }
                }
            });
        }
    }

    /** Synchronous data-folder change used when the wizard leaves step 1. */
    public boolean applyDataFolderNow(final String rawFolder) {
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return false;
            }
        }
        try {
            return configureDataFolderBlocking(rawFolder);
        } catch (Throwable t) {
            globalMessage = "Data folder failed: " + friendly(t);
            return false;
        }
    }

    private boolean configureDataFolderBlocking(String rawFolder) throws IOException {
        String raw = rawFolder == null ? "" : rawFolder.trim();
        Path selected;
        if (raw.isEmpty()) {
            selected = config.storage().storageHome().resolve("data").toAbsolutePath().normalize();
        } else {
            selected = parsePath(raw);
            if (selected == null) {
                globalMessage = "Invalid data folder";
                return false;
            }
        }
        Files.createDirectories(selected);
        config.storage().setDataDir(selected.toString());
        config.storage().save();
        RuntimeBootstrap.ensure(config.storage());
        config.refreshDerivedPaths();
        config.notifyDataDirChanged();
        globalMessage = "Data folder set: " + selected;
        return true;
    }

    private boolean connectQwenRoot(Path root) throws IOException {
        Path qdir = ChatVoiceStorage.hasQwenFiles(root)
                ? root
                : root.resolve(ChatVoiceStorage.QWEN_SUBDIR);
        ModelManifest.Item talker = manifest.find("qwen-talker");
        ModelManifest.Item tokenizer = manifest.find("qwen-tokenizer");
        if (talker == null || tokenizer == null) {
            globalMessage = "Model entries are missing from the manifest";
            return false;
        }
        String[] names = {ChatVoiceStorage.TALKER_FILE, ChatVoiceStorage.TOKENIZER_FILE};
        ModelManifest.Item[] list = {talker, tokenizer};
        Path[] files = new Path[2];
        for (int i = 0; i < names.length; i++) {
            Path f = qdir.resolve(names[i]).normalize();
            if (!f.startsWith(qdir.normalize()) || !Files.isRegularFile(f)) {
                globalMessage = "Model file missing: " + names[i];
                return false;
            }
            long size = Files.size(f);
            if (list[i].size > 0L && size != list[i].size) {
                globalMessage = "Size mismatch: " + names[i];
                return false;
            }
            if (list[i].sha256 != null && !list[i].sha256.isEmpty()) {
                String sha = ChatVoiceStorage.sha256(f);
                if (!sha.equalsIgnoreCase(list[i].sha256)) {
                    globalMessage = "SHA-256 mismatch: " + names[i];
                    return false;
                }
            }
            files[i] = f;
        }
        config.storage().setModelsDir(root.toString());
        config.storage().save();
        config.refreshDerivedPaths();
        for (int i = 0; i < list.length; i++) {
            ItemStatus s = statuses.get(list[i].id);
            if (s != null) {
                s.external = false;
                s.managed = false;
                s.present = true;
                s.state = "verified";
                s.path = files[i].toString();
                s.totalBytes = list[i].size;
                s.verifiedBytes = Files.size(files[i]);
                s.message = "found in selected folder (not copied)";
            }
        }
        globalMessage = "Model folder connected: " + root;
        return true;
    }

    private static Path parsePath(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Paths.get(raw.trim()).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ downloads

    private Path partPath(ModelManifest.Item item) {
        if (item.isPackage()) {
            return config.downloadsDir().resolve(item.id + ".zip.part");
        }
        return config.downloadsDir().resolve(item.id + ".part");
    }

    public void startDownload(final String id) {
        if (manifest == null) {
            return;
        }
        final ModelManifest.Item item = manifest.find(id);
        if (item == null || item.url.isEmpty()) {
            globalMessage = "No download URL configured for " + id;
            return;
        }
        if (!item.isPackage() && !isModelKind(item)) {
            globalMessage = "This item is not downloadable";
            return;
        }
        if ("runtime-cuda".equals(item.id) && !GpuPolicy.cudaAllowed()) {
            globalMessage = cudaBlockedMessage();
            return;
        }
        synchronized (opLock) {
            if (verifying || installingQueue) {
                globalMessage = "Another operation is running";
                return;
            }
            if (activeDownload != null && !activeDownload.isEmpty()) {
                globalMessage = "Another download is active";
                return;
            }
            ItemStatus s = statuses.get(id);
            if (s == null) {
                return;
            }
            if (installedForGuard(item, s)) {
                globalMessage = "Already installed: " + id;
                return;
            }
            if (!"paused".equals(s.state) && hasPausedDownload()) {
                globalMessage = "Resume or cancel the paused download first";
                return;
            }
            activeDownload = id;
            pauseRequested = false;
            cancelRequested = false;
            s.state = "downloading";
            s.message = "";
            s.verifiedBytes = 0L;
            s.totalBytes = item.size;
            final Path part = partPath(item);
            final Path target = downloadTargetFor(item);
            if (!item.isPackage()) {
                s.path = target.toString();
            }
            globalMessage = "Downloading " + id;
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    doDownload(item, part, target);
                }
            });
        }
    }

    private boolean itemsConfigured(String... ids) {
        if (manifest == null) {
            return false;
        }
        for (String id : ids) {
            ModelManifest.Item item = manifest.find(id);
            if (item == null || item.url.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public boolean asrDownloadConfigured() {
        return itemsConfigured("whisper-binary", "whisper-model");
    }

    public boolean cudaDownloadConfigured() {
        return GpuPolicy.cudaAllowed() && itemsConfigured("runtime-cuda");
    }

    public boolean cudaAllowed() {
        return GpuPolicy.cudaAllowed();
    }

    public boolean asrInstalled() {
        ChatVoiceStorage st = config.storage();
        return Files.isRegularFile(st.whisperExe()) && Files.isRegularFile(st.whisperModelFile());
    }

    /**
     * Sequential install of the Qwen talker + tokenizer. Installed items are verified first;
     * the first missing item downloads with progress/pause/cancel controls.
     */
    public void installModels() {
        startInstall("Model", "qwen-talker", "qwen-tokenizer");
    }

    /** Optional whisper.cpp binary + ASR model install. */
    public void installAsr() {
        startInstall("ASR", "whisper-binary", "whisper-model");
    }

    /** Optional CUDA runtime package install. */
    public void installCudaRuntime() {
        if (!GpuPolicy.cudaAllowed()) {
            globalMessage = cudaBlockedMessage();
            return;
        }
        startInstall("CUDA runtime", "runtime-cuda");
    }

    private static String cudaBlockedMessage() {
        if (GpuPolicy.isRtx50()) {
            return "CUDA runtime is not supported on RTX 50; using Vulkan";
        }
        return "CUDA runtime is only for supported NVIDIA GPUs (GTX 10xx-RTX 40xx); using Vulkan/CPU";
    }

    /** Optional Russian auto-stress package install. */
    public void installAccent() {
        startInstall("Russian stress", "ru-accent");
    }

    public boolean accentInstalled() {
        ModelManifest.Item item = manifest == null ? null : manifest.find("ru-accent");
        if (item == null) {
            return false;
        }
        ItemStatus s = statuses.get("ru-accent");
        return isAccepted(s) || packageFilesPresent(item);
    }

    private void startInstall(final String label, String... ids) {
        if (manifest == null) {
            return;
        }
        if (!itemsConfigured(ids)) {
            globalMessage = "No download URL configured for " + label;
            return;
        }
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                return;
            }
            if (groupInstalledGuard(ids)) {
                globalMessage = label + " already installed";
                return;
            }
            if (hasPausedOutside(ids)) {
                globalMessage = "Resume or cancel the paused download first";
                return;
            }
            installingQueue = true;
            installQueue.clear();
            for (String id : ids) {
                if (manifest.find(id) == null) {
                    installingQueue = false;
                    globalMessage = "Manifest entry missing: " + id;
                    return;
                }
                installQueue.add(id);
            }
            globalMessage = "Checking " + label + "...";
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    installQueueBlocking(label);
                }
            });
        }
    }

    private void installQueueBlocking(String label) {
        try {
            boolean allDone = true;
            for (String id : new ArrayList<String>(installQueue)) {
                ModelManifest.Item item = manifest.find(id);
                if (item == null) {
                    allDone = false;
                    continue;
                }
                ItemStatus known = statuses.get(id);
                if (!isAccepted(known)) {
                    verifyItemBlocking(item);
                }
                ItemStatus st = statuses.get(id);
                if (st != null && st.present && ("verified".equals(st.state) || "installed".equals(st.state))) {
                    continue;
                }
                st = statuses.get(id);
                if (st == null) {
                    allDone = false;
                    break;
                }
                synchronized (opLock) {
                    activeDownload = id;
                    pauseRequested = false;
                    cancelRequested = false;
                    st.state = "downloading";
                    st.message = "";
                    st.verifiedBytes = 0L;
                    st.totalBytes = item.size;
                }
                Path part = partPath(item);
                Path target = downloadTargetFor(item);
                doDownload(item, part, target);
                st = statuses.get(id);
                boolean done = st != null && st.present
                        && ("verified".equals(st.state) || "installed".equals(st.state));
                if (!done) {
                    allDone = false;
                    break;
                }
            }
            config.refreshDerivedPaths();
            config.save();
            if (allDone) {
                globalMessage = label + " installed";
            }
        } catch (Throwable t) {
            globalMessage = label + " install failed: " + friendly(t);
        } finally {
            synchronized (opLock) {
                installQueue.clear();
                installingQueue = false;
                activeDownload = "";
                pauseRequested = false;
                cancelRequested = false;
            }
        }
    }

    public void pauseDownload() {
        if (activeDownload != null && !activeDownload.isEmpty()) {
            pauseRequested = true;
        }
    }

    public void cancelDownload(final String id) {
        if (manifest == null) {
            return;
        }
        final ModelManifest.Item item = manifest.find(id);
        if (item == null) {
            return;
        }
        synchronized (opLock) {
            if (activeDownload != null && !activeDownload.isEmpty() && activeDownload.equals(id)) {
                cancelRequested = true;
                return;
            }
            if (activeDownload != null && !activeDownload.isEmpty()) {
                globalMessage = "Another download is active";
                return;
            }
            if (verifying || installingQueue) {
                globalMessage = "Another operation is running";
                return;
            }
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Files.deleteIfExists(partPath(item));
                        ItemStatus s = statuses.get(id);
                        if (s != null) {
                            s.state = "missing";
                            s.present = false;
                            s.verifiedBytes = 0L;
                            s.message = "cancelled";
                        }
                        globalMessage = "Download cancelled: " + id;
                    } catch (IOException e) {
                        globalMessage = "Cancel failed: " + friendly(e);
                    }
                }
            });
        }
    }

    private void doDownload(ModelManifest.Item item, Path part, Path target) {
        ItemStatus s = statuses.get(item.id);
        if (s == null) {
            synchronized (opLock) {
                activeDownload = "";
            }
            return;
        }
        ResumableDownload.Control control = new ResumableDownload.Control() {
            @Override
            public boolean isPaused() {
                return pauseRequested;
            }

            @Override
            public boolean isCancelled() {
                return cancelRequested;
            }
        };
        ResumableDownload.Progress progress = new ResumableDownload.Progress() {
            @Override
            public void onProgress(long downloaded, long total) {
                s.verifiedBytes = downloaded;
                if (total > 0L) {
                    s.totalBytes = total;
                }
            }
        };
        try {
            if (item.isPackage()) {
                Path staleDest = config.storage().dataDir().resolve(item.path).normalize();
                if (Files.isRegularFile(staleDest)) {
                    try {
                        long staleSize = Files.size(staleDest);
                        if (item.size > 0L && staleSize == item.size) {
                            if (part.getParent() != null) {
                                Files.createDirectories(part.getParent());
                            }
                            if (!Files.exists(part) || Files.size(part) < staleSize) {
                                Files.move(staleDest, part, StandardCopyOption.REPLACE_EXISTING);
                                globalMessage = "Recovered package archive: " + item.id;
                            } else {
                                Files.deleteIfExists(staleDest);
                            }
                        } else {
                            Files.deleteIfExists(staleDest);
                        }
                    } catch (IOException ignored) {
                        // if recovery fails, extraction below reports the concrete error
                    }
                }
            }
            if (part.getParent() != null) {
                Files.createDirectories(part.getParent());
            }
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            ResumableDownload.Outcome out = ResumableDownload.fetch(item.url, part, target, item.size,
                    item.sha256, control, progress);
            if (out.status == ResumableDownload.Status.COMPLETED) {
                if (item.isPackage()) {
                    Path dest = config.storage().dataDir().resolve(item.path).normalize();
                    int n = extractPackage(target, dest, item.archivePrefix, item.files);
                    writePackageMarker(dest, item.sha256);
                    Files.deleteIfExists(target);
                    s.state = "installed";
                    s.present = true;
                    s.verifiedBytes = item.files.size();
                    s.totalBytes = item.files.size();
                    s.path = dest.toString();
                    s.message = "extracted " + n + " files";
                    globalMessage = "Installed " + item.id;
                } else {
                    s.state = "verified";
                    s.present = true;
                    s.verifiedBytes = out.downloaded;
                    s.totalBytes = out.total > 0L ? out.total : item.size;
                    s.path = target.toString();
                    s.message = "downloaded";
                    globalMessage = "Downloaded " + item.id;
                }
                config.refreshDerivedPaths();
                if (item.kind.startsWith("asr")) {
                    config.save();
                }
            } else if (out.status == ResumableDownload.Status.PAUSED) {
                s.state = "paused";
                s.message = "paused at " + out.downloaded + (out.total > 0L ? " / " + out.total : "");
                globalMessage = "Download paused: " + item.id;
            } else {
                s.state = "missing";
                s.present = false;
                s.verifiedBytes = 0L;
                s.message = "cancelled";
                globalMessage = "Download cancelled: " + item.id;
            }
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice model download failed for {}: {}", item.id, t.toString());
            if (cancelRequested) {
                s.state = "missing";
                s.present = false;
                s.message = "cancelled";
                globalMessage = "Download cancelled: " + item.id;
            } else {
                s.state = "error";
                s.message = friendly(t);
                globalMessage = "Download failed for " + item.id;
            }
        } finally {
            synchronized (opLock) {
                activeDownload = "";
                pauseRequested = false;
                cancelRequested = false;
            }
        }
    }

    private static int extractPackage(Path zip, Path dest, String prefix, List<String> wanted) throws IOException {
        Files.createDirectories(dest);
        Path destNorm = dest.toAbsolutePath().normalize();
        int count = 0;
        ZipInputStream in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)));
        try {
            ZipEntry entry;
            byte[] buf = new byte[16384];
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (prefix != null && !prefix.isEmpty()) {
                    if (!name.startsWith(prefix)) {
                        continue;
                    }
                    name = name.substring(prefix.length());
                }
                if (!wanted.contains(name)) {
                    continue;
                }
                Path out = dest.resolve(name).normalize();
                if (!out.startsWith(destNorm) || name.contains("\\") || name.startsWith("/")
                        || name.contains("..") || name.contains(":")) {
                    throw new IOException("unsafe package member: " + entry.getName());
                }
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                Path tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
                java.io.OutputStream os = Files.newOutputStream(tmp);
                try {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (n > 0) {
                            os.write(buf, 0, n);
                        }
                    }
                } finally {
                    os.close();
                }
                try {
                    Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicUnsupported) {
                    Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
                }
                count++;
            }
        } finally {
            in.close();
        }
        if (count != wanted.size()) {
            throw new IOException("package is missing files (" + count + "/" + wanted.size() + ")");
        }
        return count;
    }

    // ------------------------------------------------------------------ management

    public void deleteManaged(final String id) {
        deleteManaged(id, null, null);
    }

    public void deleteManaged(final String id, final CountDownLatch waitBefore, final Runnable onDone) {
        if (manifest == null) {
            runDone(onDone);
            return;
        }
        final ModelManifest.Item item = manifest.find(id);
        if (item == null) {
            runDone(onDone);
            return;
        }
        if ("model".equals(item.kind)) {
            globalMessage = "Adopted/external models are never deleted";
            ItemStatus st = statuses.get(id);
            if (st != null) {
                st.message = "protected: adopted/external model is never deleted";
            }
            runDone(onDone);
            return;
        }
        if ("runtime-cpu".equals(item.id) || "runtime-vulkan".equals(item.id)) {
            globalMessage = "Bundled runtime is restored automatically from the mod JAR";
            runDone(onDone);
            return;
        }
        boolean rejected = false;
        synchronized (opLock) {
            if (busy()) {
                globalMessage = "Another operation is running";
                rejected = true;
            } else {
                verifying = true;
                verifyingItem = id;
                globalMessage = "Deleting " + id + "...";
                worker.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (waitBefore != null) {
                                boolean stopped = false;
                                try {
                                    stopped = waitBefore.await(8L, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                                if (!stopped) {
                                    throw new IOException("Host did not stop in time");
                                }
                            }
                            Path root = storageRootFor(item).normalize();
                            Path target;
                            if (item.isPackage()) {
                                target = config.storage().dataDir().resolve(item.path).normalize();
                            } else {
                                Path resolved = resolvedPath(item);
                                if (resolved == null) {
                                    return;
                                }
                                target = resolved.normalize();
                            }
                            if (!target.startsWith(root)) {
                                globalMessage = "Refusing to delete outside ChatVoice storage";
                                return;
                            }
                            if (item.isPackage()) {
                                for (String f : item.files) {
                                    Files.deleteIfExists(target.resolve(f));
                                }
                                Files.deleteIfExists(target.resolve(".package-sha256"));
                                deleteEmptyDirs(target);
                            } else {
                                Files.deleteIfExists(target);
                            }
                            Files.deleteIfExists(partPath(item));
                            if (item.isPackage()) {
                                Files.deleteIfExists(downloadTargetFor(item));
                            }
                            ItemStatus s = statuses.get(id);
                            if (s != null) {
                                s.state = "missing";
                                s.present = false;
                                s.verifiedBytes = 0L;
                                s.message = "deleted";
                            }
                            globalMessage = "Deleted managed item: " + id;
                            config.refreshDerivedPaths();
                            config.save();
                        } catch (Throwable t) {
                            LOGGER.warn("ChatVoice delete failed for {}: {}", id, t.toString());
                            globalMessage = "Delete failed: " + friendly(t);
                        } finally {
                            verifyingItem = "";
                            verifying = false;
                            runDone(onDone);
                        }
                    }
                });
            }
        }
        if (rejected) {
            runDone(onDone);
        }
    }

    private static void runDone(Runnable onDone) {
        if (onDone == null) {
            return;
        }
        try {
            onDone.run();
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice delete callback failed: {}", t.toString());
        }
    }

    private static void deleteEmptyDirs(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
            for (Path child : children) {
                if (Files.isDirectory(child)) {
                    deleteEmptyDirs(child);
                }
            }
        } catch (IOException e) {
            return;
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // not empty or concurrently used; leave it in place
        }
    }

    private static String friendly(Throwable t) {
        String m = t.getMessage();
        return m == null || m.trim().isEmpty() ? t.toString() : m;
    }
}
