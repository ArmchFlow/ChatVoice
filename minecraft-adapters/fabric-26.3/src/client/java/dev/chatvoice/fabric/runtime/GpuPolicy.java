package dev.chatvoice.fabric.runtime;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.storage.ChatVoiceStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * GPU capability policy detected through the bundled Vulkan probe. The current CUDA runtime
 * covers NVIDIA GTX 10xx through RTX 40xx; RTX 50 (Blackwell) and non-NVIDIA GPUs stay on
 * Vulkan, while NVIDIA cards older than GTX 10xx fall back to Vulkan/CPU as well.
 */
public final class GpuPolicy {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final Pattern RTX50 = Pattern.compile("(?i)\\bRTX\\s*50[5-9]0(?:\\s*(?:Ti|D))?\\b");
    private static final Pattern LEGACY_NVIDIA = Pattern.compile(
            "(?i)\\b(?:GTX\\s*(?:[45789]\\d{2}|\\d{3})|GT\\s*[45789]\\d{2}|TITAN\\s+(?:V|Z|X(?!p))|"
                    + "TESLA\\s*[KMPV]|QUADRO\\s*(?:K|M|P\\d{3,4}))\\b");
    private static final Pattern NVIDIA_NAME = Pattern.compile(
            "(?i)\\b(?:nvidia|geforce|quadro|tesla|titan|gtx|rtx)\\b");

    /** Hard minimum total VRAM for any GPU synthesis; cards below 6 GB are blocked. */
    public static final double MIN_TOTAL_VRAM_MB = 6144.0D;
    public static final double RECOMMENDED_TOTAL_VRAM_MB = MIN_TOTAL_VRAM_MB;
    /** Minimum free VRAM for automatic GPU selection; a 6-GB card can still use an explicit GPU. */
    public static final double MIN_FREE_VRAM_MB = 4096.0D;

    public static final class GpuDevice {
        public final String name;
        public final String description;
        public final String type;
        public final double freeMB;
        public final double totalMB;

        public GpuDevice(String name, String description, String type, double freeMB, double totalMB) {
            this.name = name == null ? "" : name;
            this.description = description == null ? "" : description.trim();
            this.type = type == null ? "" : type;
            this.freeMB = freeMB;
            this.totalMB = totalMB;
        }

        public String label() {
            String base = description.isEmpty() ? name : description + " (" + name + ")";
            if (totalMB > 0.0D) {
                base += " | " + Math.round(freeMB) + "/" + Math.round(totalMB) + " MB";
            }
            return base;
        }

        /** True when the card has at least 6 GB total VRAM and may be used at all. */
        public boolean supportedForGpu() {
            return totalMB >= MIN_TOTAL_VRAM_MB;
        }

        public boolean lowTotalVram() {
            return !supportedForGpu();
        }

        public boolean lowFreeVram() {
            return supportedForGpu() && freeMB < MIN_FREE_VRAM_MB;
        }

        public boolean integrated() {
            return "IGPU".equalsIgnoreCase(type);
        }
    }

    private static final Object LOCK = new Object();
    private static boolean detectionStarted;
    private static volatile boolean detected;
    private static volatile String primaryGpu = "";
    private static volatile List<String> gpuNames = Collections.emptyList();
    private static volatile List<GpuDevice> gpuDevices = Collections.emptyList();
    private static volatile String cudaBlockReason = "";

    private GpuPolicy() {}

    public static boolean isRtx50Name(String text) {
        return text != null && RTX50.matcher(text).find();
    }

    public static boolean isLegacyNvidiaName(String text) {
        return text != null && LEGACY_NVIDIA.matcher(text).find();
    }

    public static boolean isNvidiaName(String text) {
        return text != null && NVIDIA_NAME.matcher(text).find();
    }

    /** Detects GPU names through the already-extracted Vulkan Host; safe to call repeatedly. */
    public static void ensureDetected(ChatVoiceStorage storage) {
        boolean run = false;
        synchronized (LOCK) {
            if (!detectionStarted) {
                detectionStarted = true;
                run = true;
            }
        }
        if (run) {
            detectNow(storage);
        }
    }

    public static void applyNames(final List<String> names) {
        if (overrideName() != null && detected) {
            return;
        }
        List<String> gpuOnly = new ArrayList<String>();
        if (names != null) {
            for (String n : names) {
                if (n != null && !n.trim().isEmpty()) {
                    gpuOnly.add(n.trim());
                }
            }
        }
        if (gpuOnly.isEmpty()) {
            return;
        }
        String chosen = "";
        boolean rtx50 = false;
        for (String name : gpuOnly) {
            if (isRtx50Name(name)) {
                rtx50 = true;
            }
            if (chosen.isEmpty() || (!isNvidiaName(chosen) && isNvidiaName(name))) {
                chosen = name;
            }
        }
        String reason = "";
        if (rtx50 || isRtx50Name(chosen)) {
            reason = "rtx50";
        } else if (!chosen.isEmpty() && isLegacyNvidiaName(chosen)) {
            reason = "legacy";
        } else if (!chosen.isEmpty() && !isNvidiaName(chosen)) {
            reason = "non_nvidia";
        }
        gpuNames = gpuOnly;
        primaryGpu = chosen;
        cudaBlockReason = reason;
        detected = true;
        if (!gpuOnly.isEmpty()) {
            LOGGER.info("ChatVoice: GPU detected: {} (CUDA: {})", chosen,
                    Boolean.valueOf(reason.isEmpty()));
        }
        synchronized (LOCK) {
            LOCK.notifyAll();
        }
    }

    public static String primaryGpu() {
        return primaryGpu;
    }

    public static List<String> gpuNames() {
        return gpuNames;
    }

    public static List<GpuDevice> gpuDevices() {
        return gpuDevices;
    }

    /** Devices that pass the hard 6 GB total-VRAM minimum and may be shown/used. */
    public static List<GpuDevice> eligibleGpuDevices() {
        List<GpuDevice> out = new ArrayList<GpuDevice>();
        for (GpuDevice d : gpuDevices) {
            if (d.supportedForGpu()) {
                out.add(d);
            }
        }
        return out;
    }

    public static boolean hasEligibleGpu() {
        for (GpuDevice d : gpuDevices) {
            if (d.supportedForGpu()) {
                return true;
            }
        }
        return false;
    }

    /** Whether an eligible NVIDIA discrete GPU (>=6 GB) exists for the CUDA backend. */
    public static boolean hasEligibleCudaGpu() {
        for (GpuDevice d : gpuDevices) {
            if (!d.supportedForGpu() || d.integrated()) {
                continue;
            }
            if (isNvidiaName(d.description) || isNvidiaName(d.name)) {
                return true;
            }
        }
        return false;
    }

    public static GpuDevice findDevice(String name) {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        for (GpuDevice d : gpuDevices) {
            if (d.name.equalsIgnoreCase(name.trim())) {
                return d;
            }
        }
        return null;
    }

    /**
     * Preferred explicit Vulkan device for automatic selection: discrete GPU with at least 4 GiB free,
     * otherwise the best integrated GPU when no discrete GPU exists, otherwise CPU. Returns "auto" when
     * the Vulkan probe did not report any devices.
     */
    public static String preferredVulkanDevice() {
        return choosePreferredVulkanDevice(gpuDevices);
    }

    public static String choosePreferredVulkanDevice(List<GpuDevice> list) {
        if (list == null || list.isEmpty()) {
            return "auto";
        }
        boolean hasDiscrete = false;
        for (GpuDevice d : list) {
            if ("GPU".equalsIgnoreCase(d.type)) {
                hasDiscrete = true;
                break;
            }
        }
        GpuDevice best = null;
        for (GpuDevice d : list) {
            if (hasDiscrete && !"GPU".equalsIgnoreCase(d.type)) {
                continue;
            }
            if (!fitsAuto(d)) {
                continue;
            }
            if (best == null || scoreGpu(d) > scoreGpu(best)) {
                best = d;
            }
        }
        if (best == null) {
            return "cpu";
        }
        return best.name;
    }

    private static boolean fitsAuto(GpuDevice d) {
        if (!d.supportedForGpu()) {
            return false;
        }
        return d.freeMB >= MIN_FREE_VRAM_MB;
    }

    private static double scoreGpu(GpuDevice d) {
        return d.freeMB + (isNvidiaName(d.description) ? 1.0D : 0.0D);
    }

    public static boolean isRtx50() {
        return "rtx50".equals(cudaBlockReason) || isRtx50Name(primaryGpu);
    }

    public static String cudaBlockReason() {
        return cudaBlockReason;
    }

    public static boolean cudaAllowed() {
        return cudaBlockReason == null || cudaBlockReason.isEmpty();
    }

    public static void resetForTests() {
        synchronized (LOCK) {
            detectionStarted = false;
            detected = false;
            primaryGpu = "";
            gpuNames = Collections.emptyList();
            gpuDevices = Collections.emptyList();
            cudaBlockReason = "";
        }
    }

    public static boolean hasSystemDll(String name) {
        String root = System.getenv("SystemRoot");
        if (root == null || root.trim().isEmpty()) {
            root = "C:\\Windows";
        }
        return Files.isRegularFile(Paths.get(root, "System32", name));
    }

    private static String overrideName() {
        String override = System.getProperty("cvTestGpuName");
        if (override == null || override.trim().isEmpty()) {
            override = System.getenv("CV_TEST_GPU_NAME");
        }
        return override == null || override.trim().isEmpty() ? null : override.trim();
    }

    private static double dbl(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0D;
    }

    private static void detectNow(ChatVoiceStorage storage) {
        try {
            String override = overrideName();
            if (override != null) {
                List<String> names = new ArrayList<String>();
                names.add(override);
                applyNames(names);
                return;
            }
            if (storage == null || !hasSystemDll("vulkan-1.dll")) {
                detected = true;
                return;
            }
            Path exe = storage.runtimeDir("vulkan").resolve("chatvoice-tts-host.exe");
            if (!Files.isRegularFile(exe)) {
                detected = true;
                return;
            }
            ProcessBuilder pb = new ProcessBuilder(exe.toString(), "--probe", "--device", "vulkan");
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process p = pb.start();
            boolean done = p.waitFor(4L, TimeUnit.SECONDS);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (done) {
                InputStream in = p.getInputStream();
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (n > 0) {
                            out.write(buf, 0, n);
                        }
                        if (out.size() > 1024 * 1024) {
                            break;
                        }
                    }
                } finally {
                    in.close();
                }
            } else {
                p.destroyForcibly();
            }
            if (!done || p.exitValue() != 0) {
                detected = true;
                return;
            }
            Object parsed = Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
            if (!(parsed instanceof Map)) {
                detected = true;
                return;
            }
            List<String> names = new ArrayList<String>();
            List<GpuDevice> foundDevices = new ArrayList<GpuDevice>();
            Object devs = ((Map<?, ?>) parsed).get("devices");
            if (devs instanceof List) {
                for (Object o : (List<?>) devs) {
                    if (!(o instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> d = (Map<?, ?>) o;
                    String type = d.get("type") instanceof String ? (String) d.get("type") : "";
                    if (!"GPU".equalsIgnoreCase(type) && !"IGPU".equalsIgnoreCase(type)) {
                        continue;
                    }
                    String desc = d.get("description") instanceof String ? ((String) d.get("description")).trim() : "";
                    String name = d.get("name") instanceof String ? ((String) d.get("name")).trim() : "";
                    foundDevices.add(new GpuDevice(name, desc, type, dbl(d.get("freeMB")), dbl(d.get("totalMB"))));
                    names.add(desc.isEmpty() ? name : desc);
                }
            }
            gpuDevices = foundDevices;
            applyNames(names);
        } catch (Throwable t) {
            LOGGER.debug("ChatVoice: GPU policy detection skipped: {}", t.toString());
            detected = true;
        }
    }
}
