package dev.chatvoice.fabric.model;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.runtime.GpuPolicy;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/** Runs `chatvoice-tts-host.exe --probe` on a daemon worker for the setup wizard. */
public final class HardwareProbe {
    public static final class Device {
        public final int index;
        public final String name;
        public final String description;
        public final String type;
        public final String backend;
        public final double freeMB;
        public final double totalMB;
        public final boolean initOk;

        Device(int index, String name, String description, String type, String backend, double freeMB,
               double totalMB, boolean initOk) {
            this.index = index;
            this.name = name == null ? "" : name;
            this.description = description == null ? "" : description.trim();
            this.type = type == null ? "" : type;
            this.backend = backend == null ? "" : backend;
            this.freeMB = freeMB;
            this.totalMB = totalMB;
            this.initOk = initOk;
        }
    }

    private final ChatVoiceConfig config;
    private final ExecutorService worker;

    public volatile String state = "idle";
    public volatile String error = "";
    public volatile String requested = "";
    public volatile String selected = "";
    public volatile String buildBackend = "";
    public volatile String version = "";
    public volatile List<Device> devices = Collections.emptyList();

    public HardwareProbe(ChatVoiceConfig config) {
        this.config = config;
        ThreadFactory tf = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-Probe");
                t.setDaemon(true);
                return t;
            }
        };
        this.worker = Executors.newSingleThreadExecutor(tf);
    }

    public boolean isAvailable() {
        return config.hostExe != null && !config.hostExe.isEmpty() && Files.isRegularFile(Paths.get(config.hostExe));
    }

    public void probe(final String device) {
        if (state.equals("running")) {
            return;
        }
        if (!isAvailable()) {
            state = "error";
            error = "speech host executable not found";
            return;
        }
        state = "running";
        error = "";
        final String requestedDevice = device == null || device.trim().isEmpty() ? "auto" : device.trim();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    List<String> cmd = new ArrayList<String>();
                    cmd.add(config.hostExe);
                    cmd.add("--probe");
                    if (!"auto".equalsIgnoreCase(requestedDevice)) {
                        cmd.add("--device");
                        cmd.add(requestedDevice);
                    }
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                    Process p = pb.start();
                    InputStream in = p.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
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
                    in.close();
                    boolean done = p.waitFor(20L, TimeUnit.SECONDS);
                    if (!done) {
                        p.destroyForcibly();
                        throw new IllegalStateException("probe timed out");
                    }
                    if (p.exitValue() != 0) {
                        throw new IllegalStateException("probe exited with code " + p.exitValue());
                    }
                    Object parsed = Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
                    if (!(parsed instanceof Map)) {
                        throw new IllegalStateException("probe returned non-object JSON");
                    }
                    Map<?, ?> m = (Map<?, ?>) parsed;
                    if (!Boolean.TRUE.equals(m.get("ok"))) {
                        error = str(m.get("error"), "probe returned ok=false");
                        state = "error";
                        return;
                    }
                    requested = str(m.get("requested"), requestedDevice);
                    selected = str(m.get("selected"), "");
                    buildBackend = str(m.get("buildBackend"), "");
                    version = str(m.get("version"), "");
                    List<Device> list = new ArrayList<Device>();
                    if (m.get("devices") instanceof List) {
                        for (Object o : (List<?>) m.get("devices")) {
                            if (!(o instanceof Map)) {
                                continue;
                            }
                            Map<?, ?> d = (Map<?, ?>) o;
                            list.add(new Device(
                                    (int) dbl(d.get("index"), 0.0D),
                                    str(d.get("name"), ""),
                                    str(d.get("description"), ""),
                                    str(d.get("type"), ""),
                                    str(d.get("backend"), ""),
                                    dbl(d.get("freeMB"), 0.0D),
                                    dbl(d.get("totalMB"), 0.0D),
                                    Boolean.TRUE.equals(d.get("initOk"))));
                        }
                    }
                    devices = list;
                    List<String> gpuNames = new ArrayList<String>();
                    for (Device d : list) {
                        if ("GPU".equalsIgnoreCase(d.type) || "IGPU".equalsIgnoreCase(d.type)) {
                            gpuNames.add(d.description.isEmpty() ? d.name : d.description);
                        }
                    }
                    GpuPolicy.applyNames(gpuNames);
                    state = "done";
                } catch (Throwable t) {
                    error = t.getMessage() == null ? t.toString() : t.getMessage();
                    state = "error";
                }
            }
        });
    }

    public void shutdown() {
        worker.shutdownNow();
    }

    private static String str(Object v, String def) {
        return v instanceof String ? (String) v : def;
    }

    private static double dbl(Object v, double def) {
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }
}
