package dev.chatvoice.fabric.runtime;

import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.model.HardwareProbe;
import dev.chatvoice.fabric.speech.SpeechController;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Creates a local diagnostics ZIP (no automatic upload): version/OS/CPU/RAM/GPU,
 * cached probe data, sanitized settings, host log tails and chat debug log tail.
 */
public final class DiagnosticsExporter {
    private DiagnosticsExporter() {}

    public static Path export(ChatVoiceConfig config, HardwareProbe probe, SpeechController controller)
            throws IOException {
        Path exports = config.exportsDir();
        Files.createDirectories(exports);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path zip = exports.resolve("chatvoice-diagnostics-" + stamp + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            put(out, "report.txt", buildReport(config, probe, controller));
            put(out, "probe.json", buildProbeJson(config, probe));
            put(out, "settings.sanitized.json", sanitizedSettings(config));
            List<Path> hostLogs = hostLogs(config);
            for (int i = 0; i < hostLogs.size(); i++) {
                put(out, "host-" + (i + 1) + "-" + hostLogs.get(i).getFileName(), tail(hostLogs.get(i), 250, 128 * 1024));
            }
            Path chatDebug = config.logDir().resolve("chatvoice-chat-debug.log");
            if (Files.isRegularFile(chatDebug)) {
                put(out, "chatvoice-chat-debug.tail.log", tail(chatDebug, 250, 128 * 1024));
            }
            Path latest = config.logDir().resolve("latest.log");
            if (Files.isRegularFile(latest)) {
                put(out, "latest.tail.log", tail(latest, 200, 96 * 1024));
            }
        }
        return zip;
    }

    private static void put(ZipOutputStream out, String name, String text) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    private static String modVersion() {
        try {
            Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer("chatvoice");
            if (mod.isPresent()) {
                return mod.get().getMetadata().getVersion().getFriendlyString();
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return "unknown";
    }

    private static String buildReport(ChatVoiceConfig config, HardwareProbe probe, SpeechController controller) {
        StringBuilder sb = new StringBuilder();
        sb.append("ChatVoice diagnostics\n");
        sb.append("time=").append(LocalDateTime.now()).append('\n');
        sb.append("modVersion=").append(modVersion()).append('\n');
        sb.append("os=").append(System.getProperty("os.name", "")).append(' ')
                .append(System.getProperty("os.version", "")).append(" (")
                .append(System.getProperty("os.arch", "")).append(")\n");
        sb.append("java=").append(System.getProperty("java.version", "")).append(" (")
                .append(System.getProperty("java.vendor", "")).append(")\n");
        sb.append("cpuCores=").append(Runtime.getRuntime().availableProcessors()).append('\n');
        sb.append("ramMaxMB=").append(Runtime.getRuntime().maxMemory() / 1048576L)
                .append(" ramTotalMB=").append(Runtime.getRuntime().totalMemory() / 1048576L)
                .append(" ramFreeMB=").append(Runtime.getRuntime().freeMemory() / 1048576L).append('\n');
        sb.append("configDevice=").append(nullSafe(config.device))
                .append(" configGpu=").append(nullSafe(config.gpu))
                .append(" hostDevice=").append(nullSafe(config.hostDevice())).append('\n');
        sb.append("cudaAllowed=").append(GpuPolicy.cudaAllowed())
                .append(" cudaBlockReason=").append(nullSafe(GpuPolicy.cudaBlockReason()))
                .append(" rtx50=").append(GpuPolicy.isRtx50()).append('\n');
        sb.append("engineState=").append(controller == null ? "-" : controller.engineStateLabel()).append('\n');
        sb.append("engineError=").append(controller == null ? "-" : nullSafe(controller.lastErrorDetail())).append('\n');
        sb.append("gpuDevices:\n");
        for (GpuPolicy.GpuDevice d : GpuPolicy.gpuDevices()) {
            sb.append("  - name=").append(nullSafe(d.name)).append(" description=").append(nullSafe(d.description))
                    .append(" type=").append(nullSafe(d.type)).append(" freeMB=").append(Math.round(d.freeMB))
                    .append(" totalMB=").append(Math.round(d.totalMB)).append(" lowTotal=").append(d.lowTotalVram())
                    .append(" lowFree=").append(d.lowFreeVram()).append(" integrated=").append(d.integrated())
                    .append('\n');
        }
        if (probe != null) {
            sb.append("probe.state=").append(nullSafe(probe.state)).append(" requested=").append(nullSafe(probe.requested))
                    .append(" selected=").append(nullSafe(probe.selected)).append(" backend=")
                    .append(nullSafe(probe.buildBackend)).append(" version=").append(nullSafe(probe.version))
                    .append(" error=").append(nullSafe(probe.error)).append('\n');
            for (HardwareProbe.Device d : probe.devices) {
                sb.append("  probe.device=").append(d.index).append(" name=").append(nullSafe(d.name))
                        .append(" description=").append(nullSafe(d.description)).append(" type=")
                        .append(nullSafe(d.type)).append(" backend=").append(nullSafe(d.backend))
                        .append(" freeMB=").append(Math.round(d.freeMB)).append(" totalMB=")
                        .append(Math.round(d.totalMB)).append(" initOk=").append(d.initOk).append('\n');
            }
        }
        Path dataDir = config.storage().dataDir();
        try {
            long free = Files.getFileStore(dataDir).getUsableSpace();
            sb.append("dataDiskFreeMB=").append(free / 1048576L).append('\n');
        } catch (Throwable ignored) {
            sb.append("dataDiskFreeMB=unknown\n");
        }
        sb.append("dataDir=").append(sanitizePath(String.valueOf(dataDir))).append('\n');
        sb.append("hostExe=").append(sanitizePath(nullSafe(config.hostExe))).append('\n');
        sb.append("logDir=").append(sanitizePath(nullSafe(config.logDir))).append('\n');
        return sb.toString();
    }

    private static String buildProbeJson(ChatVoiceConfig config, HardwareProbe probe) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"schema\": 1,\n");
        sb.append("  \"configDevice\": \"").append(json(nullSafe(config.device))).append("\",\n");
        sb.append("  \"configGpu\": \"").append(json(nullSafe(config.gpu))).append("\",\n");
        sb.append("  \"hostDevice\": \"").append(json(nullSafe(config.hostDevice()))).append("\",\n");
        sb.append("  \"cudaAllowed\": ").append(GpuPolicy.cudaAllowed()).append(",\n");
        sb.append("  \"cudaBlockReason\": \"").append(json(nullSafe(GpuPolicy.cudaBlockReason()))).append("\",\n");
        sb.append("  \"gpuDevices\": [");
        List<GpuPolicy.GpuDevice> devices = GpuPolicy.gpuDevices();
        for (int i = 0; i < devices.size(); i++) {
            GpuPolicy.GpuDevice d = devices.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\n    {\"name\": \"").append(json(nullSafe(d.name)))
                    .append("\", \"description\": \"").append(json(nullSafe(d.description)))
                    .append("\", \"type\": \"").append(json(nullSafe(d.type)))
                    .append("\", \"freeMB\": ").append(df(d.freeMB))
                    .append(", \"totalMB\": ").append(df(d.totalMB)).append('}');
        }
        sb.append("\n  ],\n");
        sb.append("  \"probe\": {");
        if (probe != null) {
            sb.append("\"state\": \"").append(json(nullSafe(probe.state)))
                    .append("\", \"requested\": \"").append(json(nullSafe(probe.requested)))
                    .append("\", \"selected\": \"").append(json(nullSafe(probe.selected)))
                    .append("\", \"backend\": \"").append(json(nullSafe(probe.buildBackend)))
                    .append("\", \"version\": \"").append(json(nullSafe(probe.version)))
                    .append("\", \"error\": \"").append(json(nullSafe(probe.error))).append("\"");
        }
        sb.append("}\n}\n");
        return sb.toString();
    }

    private static String sanitizedSettings(ChatVoiceConfig config) {
        String raw = "{}";
        try {
            Path file = config.configRoot().resolve("settings.json");
            if (Files.isRegularFile(file)) {
                raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            raw = "{}";
        }
        String sanitized = raw.replaceAll("(?i)[A-Z]:\\\\[^\"\\r\\n]*", "<path>");
        sanitized = sanitized.replaceAll("(?i)[A-Z]:/[^\"\\r\\n]*", "<path>");
        return sanitized;
    }

    private static List<Path> hostLogs(ChatVoiceConfig config) {
        List<Path> result = new ArrayList<Path>();
        try {
            Path dir = config.logDir();
            if (dir == null || !Files.isDirectory(dir)) {
                return result;
            }
            List<Path> found = new ArrayList<Path>();
            try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
                stream.forEach(p -> {
                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (n.startsWith("chatvoice-host-") && n.endsWith(".log") && Files.isRegularFile(p)) {
                        found.add(p);
                    }
                });
            }
            found.sort(Comparator.comparingLong((Path p) -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (IOException e) {
                    return 0L;
                }
            }).reversed());
            for (int i = 0; i < Math.min(2, found.size()); i++) {
                result.add(found.get(i));
            }
        } catch (Throwable ignored) {
            // no logs
        }
        return result;
    }

    private static String tail(Path file, int maxLines, int maxBytes) {
        try {
            long size = Files.size(file);
            long start = Math.max(0L, size - maxBytes);
            byte[] buf = new byte[(int) Math.min(size, maxBytes)];
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.seek(start);
                raf.readFully(buf);
            }
            String text = new String(buf, StandardCharsets.UTF_8);
            String[] lines = text.split("\\r?\\n", -1);
            int from = Math.max(0, lines.length - maxLines);
            StringBuilder sb = new StringBuilder();
            if (start > 0L) {
                sb.append("... (truncated) ...\n");
            }
            for (int i = from; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "(cannot read log: " + t.getClass().getSimpleName() + ")\n";
        }
    }

    private static String sanitizePath(String path) {
        if (path == null || path.isEmpty()) {
            return "-";
        }
        String user = System.getProperty("user.name", "");
        String s = path;
        if (!user.isEmpty()) {
            s = s.replaceAll("(?i)" + java.util.regex.Pattern.quote(user), "<user>");
        }
        return s;
    }

    private static String json(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static String df(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
