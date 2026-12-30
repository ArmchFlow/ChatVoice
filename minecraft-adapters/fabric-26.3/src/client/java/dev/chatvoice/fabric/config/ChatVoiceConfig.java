package dev.chatvoice.fabric.config;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.speech.ChatTextFilter;
import dev.chatvoice.core.storage.ChatVoiceStorage;
import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.runtime.RuntimeBootstrap;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Portable ChatVoice settings. Per-instance file keeps only transferable preferences
 * (no absolute machine paths); shared data/models/runtime/voices/profiles live under
 * {@link ChatVoiceStorage} (default %LOCALAPPDATA%\ChatVoice\data + ...\models).
 */
public final class ChatVoiceConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");

    public boolean speechEnabled = true;
    public boolean notifications = true;
    public boolean speakSelf = false;
    public boolean accentEnabled = true;
    public boolean wizardDone = false;
    public boolean modelSetupDismissed = false;
    public int minChars = 2;
    public int maxChars = 500;
    public List<String> blockedWords = new ArrayList<String>();
    public String defaultVoice = "serena";
    public String language = "auto";
    public double volume = 1.0D;
    public int maxQueue = 15;
    public String device = "";
    public String gpu = "";
    public String asrLanguage = "ru";

    // Derived from shared storage on every resolvePaths(); never persisted.
    public transient String hostExe = "";
    private transient String resolvedBundle = "";
    public transient String ipcDll = "";
    public transient String talker = "";
    public transient String tokenizer = "";
    public transient String logDir = "";
    public transient String asrExe = "";
    public transient String asrModel = "";

    private transient Path configRoot;
    private transient Path settingsFile;
    private transient ChatVoiceStorage storage;
    private transient Runnable dataDirListener;

    public static ChatVoiceConfig load() {
        ChatVoiceConfig c = new ChatVoiceConfig();
        c.configRoot = FabricLoader.getInstance().getConfigDir().resolve("chatvoice");
        c.settingsFile = c.configRoot.resolve("settings.json");
        c.storage = ChatVoiceStorage.load();
        RuntimeBootstrap.ensure(c.storage);
        if (!Files.isRegularFile(c.storage.storageFile())) {
            try {
                c.storage.save();
            } catch (RuntimeException ignored) {
                // portable defaults still work without the bootstrap file
            }
        }
        c.readSettings();
        c.applySystemOverrides();
        c.resolvePaths();
        return c;
    }

    private void readSettings() {
        if (!Files.isRegularFile(settingsFile)) {
            return;
        }
        try {
            Object root = Json.parse(new String(Files.readAllBytes(settingsFile), StandardCharsets.UTF_8));
            if (!(root instanceof Map)) {
                return;
            }
            Map<?, ?> m = (Map<?, ?>) root;
            speechEnabled = bool(m, "speechEnabled", speechEnabled);
            notifications = bool(m, "notifications", notifications);
            speakSelf = bool(m, "speakSelf", speakSelf);
            accentEnabled = bool(m, "accentEnabled", accentEnabled);
            wizardDone = bool(m, "wizardDone", wizardDone);
            modelSetupDismissed = bool(m, "modelSetupDismissed", modelSetupDismissed);
            minChars = Math.max(1, Math.min(1000, integer(m, "minChars", minChars)));
            maxChars = Math.max(minChars, Math.min(5000, integer(m, "maxChars", maxChars)));
            blockedWords = ChatTextFilter.normalizeBlockedWords(strList(m, "blockedWords"));
            defaultVoice = mapLegacyBuiltinVoice(str(m, "defaultVoice", defaultVoice));
            language = str(m, "language", language);
            volume = dbl(m, "volume", volume);
            maxQueue = integer(m, "maxQueue", maxQueue);
            device = str(m, "device", device);
            gpu = str(m, "gpu", gpu);
            asrLanguage = str(m, "asrLanguage", asrLanguage);
            volume = clampVolume(volume);
        } catch (Exception e) {
            LOGGER.warn("ChatVoice: failed to read {}: {}", settingsFile, e.toString());
        }
    }

    private void applySystemOverrides() {
        speechEnabled = sysBool("chatvoice.speechEnabled", speechEnabled);
        notifications = sysBool("chatvoice.notifications", notifications);
        speakSelf = sysBool("chatvoice.speakSelf", speakSelf);
        defaultVoice = sysStr("chatvoice.defaultVoice", defaultVoice);
        language = sysStr("chatvoice.language", language);
        device = sysStr("chatvoice.device", device);
        asrLanguage = sysStr("chatvoice.asrLanguage", asrLanguage);
        String v = System.getProperty("chatvoice.volume");
        if (v != null) {
            try {
                volume = clampVolume(Double.parseDouble(v));
            } catch (NumberFormatException ignored) {
                // keep previous
            }
        }
    }

    private static boolean sysBool(String key, boolean def) {
        String v = System.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    private static String sysStr(String key, String def) {
        String v = System.getProperty(key);
        return v == null || v.trim().isEmpty() ? def : v.trim();
    }

    private static boolean bool(Map<?, ?> m, String k, boolean def) {
        Object v = m.get(k);
        return v instanceof Boolean ? ((Boolean) v).booleanValue() : def;
    }

    private static String str(Map<?, ?> m, String k, String def) {
        Object v = m.get(k);
        return v instanceof String ? ((String) v) : def;
    }

    private static double dbl(Map<?, ?> m, String k, double def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }

    private static int integer(Map<?, ?> m, String k, int def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private static List<String> strList(Map<?, ?> m, String k) {
        Object v = m.get(k);
        List<String> out = new ArrayList<String>();
        if (v instanceof List) {
            for (Object o : (List<?>) v) {
                if (o instanceof String) {
                    out.add((String) o);
                }
            }
        }
        return out;
    }

    private void resolvePaths() {
        if (storage == null) {
            storage = ChatVoiceStorage.load();
        }
        final boolean hasVulkanLoader = GpuPolicy.hasSystemDll("vulkan-1.dll");
        final boolean hasNvcuda = GpuPolicy.hasSystemDll("nvcuda.dll");
        final boolean vulkanExe = Files.isRegularFile(
                storage.runtimeDir("vulkan").resolve("chatvoice-tts-host.exe"));
        final boolean cudaExe = Files.isRegularFile(
                storage.runtimeDir("cuda").resolve("chatvoice-tts-host.exe"));
        if (hasVulkanLoader && vulkanExe) {
            GpuPolicy.ensureDetected(storage);
        }
        String gpuSel = gpu == null ? "" : gpu.trim();
        String gpuFam = gpuFamily(gpuSel);
        boolean gpuBlocked = false;
        if (!gpuSel.isEmpty()) {
            boolean known = "cpu".equals(gpuFam) || "cuda".equals(gpuFam);
            if ("vulkan".equals(gpuFam)) {
                known = !GpuPolicy.gpuDevices().isEmpty();
                boolean found = false;
                for (GpuPolicy.GpuDevice d : GpuPolicy.gpuDevices()) {
                    if (gpuSel.equalsIgnoreCase(d.name)) {
                        if (!d.supportedForGpu()) {
                            gpuBlocked = true;
                            LOGGER.warn("ChatVoice: GPU {} blocked ({} MB total VRAM; minimum is {} MB)",
                                    d.name, Long.toString(Math.round(d.totalMB)),
                                    Long.toString(Math.round(GpuPolicy.MIN_TOTAL_VRAM_MB)));
                            break;
                        }
                        gpuSel = d.name;
                        gpu = d.name;
                        found = true;
                        break;
                    }
                }
                known = known && found && !gpuBlocked;
            }
            if (!known || gpuFam.isEmpty()) {
                LOGGER.warn("ChatVoice: selected GPU {} is unavailable; using automatic selection", gpuSel);
                gpuSel = "";
                gpuFam = "";
                gpu = "";
            }
        }
        String requested = device == null || device.trim().isEmpty()
                ? "auto" : device.trim().toLowerCase(Locale.ROOT);
        if (!gpuFam.isEmpty()) {
            requested = gpuFam;
            device = gpuFam;
        }
        if (gpuBlocked) {
            requested = "cpu";
            device = "cpu";
            gpu = "";
            gpuFam = "";
            gpuSel = "";
            LOGGER.warn("ChatVoice: GPU below 6 GB is blocked; using CPU");
        }
        if ("cuda".equals(requested)) {
            String why = "";
            if (!hasNvcuda) {
                why = "nvcuda.dll not found";
            } else if (!GpuPolicy.cudaAllowed()) {
                why = "CUDA is not supported on " + GpuPolicy.primaryGpu()
                        + " (" + GpuPolicy.cudaBlockReason() + ")";
            } else if (!GpuPolicy.gpuDevices().isEmpty() && !GpuPolicy.hasEligibleCudaGpu()) {
                why = "no NVIDIA GPU with at least 6 GB VRAM detected";
            }
            if (!why.isEmpty()) {
                requested = (hasVulkanLoader && vulkanExe) ? "vulkan" : "cpu";
                if ("vulkan".equals(requested) && !GpuPolicy.gpuDevices().isEmpty()
                        && !GpuPolicy.hasEligibleGpu()) {
                    requested = "cpu";
                }
                LOGGER.warn("ChatVoice: CUDA requested but {}; using {}", why, requested);
                device = requested;
                if (!gpuFam.isEmpty()) {
                    gpu = "";
                    gpuFam = "";
                }
            }
        } else if ("vulkan".equals(requested) && !hasVulkanLoader) {
            requested = "cpu";
            LOGGER.warn("ChatVoice: Vulkan requested but vulkan-1.dll not found; using cpu");
            device = requested;
            if (!gpuFam.isEmpty()) {
                gpu = "";
                gpuFam = "";
            }
        } else if ("vulkan".equals(requested) && !GpuPolicy.gpuDevices().isEmpty()
                && !GpuPolicy.hasEligibleGpu()) {
            requested = "cpu";
            LOGGER.warn("ChatVoice: no Vulkan GPU with at least 6 GB VRAM detected; using cpu");
            device = requested;
            if (!gpuFam.isEmpty()) {
                gpu = "";
                gpuFam = "";
            }
        }
        final List<String> bundles = new ArrayList<String>();
        if ("auto".equals(requested)) {
            if (cudaExe && hasNvcuda && GpuPolicy.cudaAllowed()
                    && (GpuPolicy.gpuDevices().isEmpty() || GpuPolicy.hasEligibleCudaGpu())) {
                bundles.add("cuda");
            }
            if (hasVulkanLoader && vulkanExe) {
                String preferred = GpuPolicy.preferredVulkanDevice();
                if (!"cpu".equalsIgnoreCase(preferred)) {
                    bundles.add("vulkan");
                }
            }
            bundles.add("cpu");
        } else if ("cuda".equals(requested) || "vulkan".equals(requested) || "cpu".equals(requested)) {
            bundles.add(requested);
            if (!"cpu".equals(requested)) {
                bundles.add("cpu");
            }
        } else {
            bundles.add(requested);
            bundles.add("cpu");
        }
        String matchedHost = "";
        String matchedBundle = "";
        for (String bundle : bundles) {
            Path exe = storage.runtimeDir(bundle).resolve("chatvoice-tts-host.exe");
            if (Files.isRegularFile(exe)) {
                matchedHost = exe.toAbsolutePath().toString();
                matchedBundle = bundle;
                break;
            }
        }
        hostExe = matchedHost;
        resolvedBundle = matchedBundle;
        if (!"auto".equals(requested) && !matchedBundle.isEmpty() && !requested.equals(matchedBundle)) {
            LOGGER.warn("ChatVoice: runtime bundle {} is not installed; using {}", requested, matchedBundle);
            device = matchedBundle;
            if (!gpuFam.isEmpty() && !gpuFam.equals(matchedBundle)) {
                gpu = "";
                gpuFam = "";
            }
        }
        if (device == null || device.trim().isEmpty()) {
            device = "auto";
        }

        Path ipc = storage.ipcDll();
        ipcDll = Files.isRegularFile(ipc) ? ipc.toAbsolutePath().toString() : "";

        Path t = storage.qwenFile(ChatVoiceStorage.TALKER_FILE);
        Path k = storage.qwenFile(ChatVoiceStorage.TOKENIZER_FILE);
        talker = Files.isRegularFile(t) ? t.toAbsolutePath().toString() : "";
        tokenizer = Files.isRegularFile(k) ? k.toAbsolutePath().toString() : "";

        logDir = storage.logsDir().toAbsolutePath().toString();

        Path we = storage.whisperExe();
        asrExe = Files.isRegularFile(we) ? we.toAbsolutePath().toString() : "";
        Path wm = storage.whisperModelFile();
        asrModel = Files.isRegularFile(wm) ? wm.toAbsolutePath().toString() : "";
        if (asrLanguage == null || asrLanguage.trim().isEmpty()) {
            asrLanguage = "ru";
        }
        try {
            Files.createDirectories(storage.dataDir());
            Files.createDirectories(storage.modelsDir());
            Files.createDirectories(storage.logsDir());
            Files.createDirectories(configRoot);
        } catch (IOException ignored) {
            // Host log creation reports details later
        }
    }

    /** Old fixed_* built-in ids (before the padded profiles became default) map to the base id. */
    public static String mapLegacyBuiltinVoice(String id) {
        if (id == null) {
            return null;
        }
        String v = id.trim();
        if (v.startsWith("fixed_") && v.length() > 6) {
            String base = v.substring(6);
            if ("serena".equals(base) || "vivian".equals(base) || "uncle_fu".equals(base)
                    || "ryan".equals(base) || "aiden".equals(base) || "ono_anna".equals(base)
                    || "sohee".equals(base) || "eric".equals(base) || "dylan".equals(base)) {
                return base;
            }
        }
        return v;
    }

    public static final double MAX_VOLUME = 2.0D;

    public static double clampVolume(double vol) {
        if (Double.isNaN(vol) || vol < 0.0D) {
            return 0.0D;
        }
        return Math.min(MAX_VOLUME, vol);
    }

    private static String gpuFamily(String value) {
        String s = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("vulkan")) {
            return "vulkan";
        }
        if (s.startsWith("cuda")) {
            return "cuda";
        }
        if ("cpu".equals(s)) {
            return "cpu";
        }
        return "";
    }

    /** Normalized engine family actually used by Host: "auto", "cuda", "vulkan" or "cpu". */
    public String effectiveDevice() {
        String g = gpu == null ? "" : gpu.trim();
        String gf = gpuFamily(g);
        if (!gf.isEmpty()) {
            if ("cuda".equals(gf) && !GpuPolicy.cudaAllowed()) {
                return GpuPolicy.hasSystemDll("vulkan-1.dll") ? "vulkan" : "cpu";
            }
            return gf;
        }
        String d = device == null ? "" : device.trim();
        if ("cuda".equalsIgnoreCase(d)) {
            if (!GpuPolicy.cudaAllowed()) {
                return GpuPolicy.hasSystemDll("vulkan-1.dll") ? "vulkan" : "cpu";
            }
            return "cuda";
        }
        if ("vulkan".equalsIgnoreCase(d) || "cpu".equalsIgnoreCase(d)) {
            return d.toLowerCase(Locale.ROOT);
        }
        return "auto";
    }

    /** Concrete device passed to Host: explicit GPU name (e.g. Vulkan1), auto-preferred discrete GPU, or family/auto. */
    public String hostDevice() {
        String g = gpu == null ? "" : gpu.trim();
        if (!g.isEmpty()) {
            return g;
        }
        String eff = effectiveDevice();
        if ("vulkan".equals(resolvedBundle) && ("auto".equals(eff) || "vulkan".equals(eff))) {
            String preferred = GpuPolicy.preferredVulkanDevice();
            if (preferred != null && preferred.toLowerCase(Locale.ROOT).startsWith("vulkan")) {
                return preferred;
            }
        }
        return eff;
    }

    public boolean hasHostPaths() {
        return !hostExe.isEmpty() && Files.isRegularFile(Paths.get(hostExe))
                && !ipcDll.isEmpty() && Files.isRegularFile(Paths.get(ipcDll));
    }

    public boolean hasModelPaths() {
        return !talker.isEmpty() && Files.isRegularFile(Paths.get(talker))
                && !tokenizer.isEmpty() && Files.isRegularFile(Paths.get(tokenizer));
    }

    /** First-run/recovery wizard is due when setup was never finished or the model is still missing. */
    public boolean needsWizard() {
        return !wizardDone || (!hasModelPaths() && !modelSetupDismissed);
    }

    public boolean hasRuntimeBundle(String bundle) {
        return storage != null && Files.isRegularFile(storage.runtimeDir(bundle).resolve("chatvoice-tts-host.exe"));
    }

    public Path configRoot() {
        return configRoot;
    }

    public ChatVoiceStorage storage() {
        return storage;
    }

    public void setDataDirListener(Runnable listener) {
        this.dataDirListener = listener;
    }

    public void notifyDataDirChanged() {
        Runnable r = dataDirListener;
        if (r != null) {
            r.run();
        }
    }

    public Path dataDir() {
        return storage.dataDir();
    }

    public Path modelsDir() {
        return storage.modelsDir();
    }

    public Path logDir() {
        return Paths.get(logDir);
    }

    public Path customVoicesDir() {
        return storage.customVoicesDir();
    }

    public Path serversDir() {
        return storage.serversDir();
    }

    public Path voiceStagingDir() {
        return storage.stagingDir().resolve("voice-studio");
    }

    public Path exportsDir() {
        return storage.exportsDir();
    }

    public Path downloadsDir() {
        return storage.downloadsDir();
    }

    public Path modelsInstalledDir() {
        return storage.modelsDir();
    }

    public Path asrDir() {
        return storage.asrDir();
    }

    /** Re-runs runtime/model/ASR discovery after files were installed or settings changed. */
    public void refreshDerivedPaths() {
        resolvePaths();
    }

    public void save() {
        try {
            resolvePaths();
            Files.createDirectories(configRoot);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("speechEnabled", Boolean.valueOf(speechEnabled));
            m.put("notifications", Boolean.valueOf(notifications));
            m.put("speakSelf", Boolean.valueOf(speakSelf));
            m.put("accentEnabled", Boolean.valueOf(accentEnabled));
            m.put("wizardDone", Boolean.valueOf(wizardDone));
            m.put("modelSetupDismissed", Boolean.valueOf(modelSetupDismissed));
            m.put("minChars", Integer.valueOf(minChars));
            m.put("maxChars", Integer.valueOf(maxChars));
            blockedWords = ChatTextFilter.normalizeBlockedWords(blockedWords);
            List<Object> blockedList = new ArrayList<Object>();
            for (String w : blockedWords) {
                blockedList.add(w);
            }
            m.put("blockedWords", blockedList);
            m.put("defaultVoice", defaultVoice);
            m.put("language", language);
            m.put("volume", Double.valueOf(clampVolume(volume)));
            m.put("maxQueue", Integer.valueOf(maxQueue));
            m.put("device", effectiveDevice());
            m.put("gpu", gpu == null ? "" : gpu.trim());
            m.put("asrLanguage", asrLanguage);
            Path tmp = settingsFile.resolveSibling("settings.json.tmp");
            Files.write(tmp, Json.stringify(m).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, settingsFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, settingsFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.warn("ChatVoice: failed to save settings: {}", e.toString());
        }
    }
}
