package dev.chatvoice.core.storage;

import dev.chatvoice.core.json.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Portable storage layout shared by every Minecraft instance/version/loader.
 * Bootstrap pointer lives in %LOCALAPPDATA%\ChatVoice\storage.json (outside Minecraft
 * instances); it may redirect dataDir and modelsDir to any local folder. No drive letters,
 * repository paths or machine-specific defaults are compiled into the mod. Java 8.
 */
public final class ChatVoiceStorage {
    public static final int SCHEMA_VERSION = 1;
    public static final String QWEN_SUBDIR = "qwen3-tts-1.7b-ru-stress";
    public static final String TALKER_FILE = "talker-q8_0.gguf";
    public static final String TOKENIZER_FILE = "tokenizer-q8_0.gguf";
    public static final String WHISPER_SUBDIR = "whisper";
    public static final String WHISPER_MODEL_FILE = "ggml-small-q8_0.bin";

    private final Path storageHome;
    private final Path storageFile;
    private volatile Path dataDir;
    private volatile Path modelsDir;
    private volatile boolean explicitModelsDir;

    private ChatVoiceStorage(Path storageHome) {
        this.storageHome = storageHome.toAbsolutePath().normalize();
        this.storageFile = this.storageHome.resolve("storage.json");
        this.dataDir = this.storageHome.resolve("data").toAbsolutePath().normalize();
        this.modelsDir = this.dataDir.resolve("models").toAbsolutePath().normalize();
    }

    public static Path defaultStorageHome() {
        String prop = trim(System.getProperty("chatvoice.storageHome"));
        if (!prop.isEmpty()) {
            return Paths.get(prop).toAbsolutePath().normalize();
        }
        String local = trim(System.getenv("LOCALAPPDATA"));
        if (!local.isEmpty()) {
            return Paths.get(local, "ChatVoice").toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.home", "."), ".chatvoice").toAbsolutePath().normalize();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static Path parsePath(String raw) {
        String s = trim(raw);
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Paths.get(s).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static ChatVoiceStorage load() {
        ChatVoiceStorage st = new ChatVoiceStorage(defaultStorageHome());
        Path fileData = null;
        Path fileModels = null;
        boolean fileExplicitModels = false;
        if (Files.isRegularFile(st.storageFile)) {
            try {
                Object root = Json.parse(new String(Files.readAllBytes(st.storageFile), StandardCharsets.UTF_8));
                if (root instanceof Map) {
                    Map<?, ?> m = (Map<?, ?>) root;
                    fileData = parsePath(str(m, "dataDir"));
                    String rawModels = trim(str(m, "modelsDir"));
                    if (!rawModels.isEmpty()) {
                        fileModels = parsePath(rawModels);
                        fileExplicitModels = fileModels != null;
                    }
                }
            } catch (Exception ignored) {
                // fall through to defaults; bootstrap is recreated on next save
            }
        }
        Path propData = parsePath(System.getProperty("chatvoice.dataDir"));
        Path propModels = parsePath(System.getProperty("chatvoice.modelsDir"));
        st.dataDir = propData != null ? propData : (fileData != null ? fileData : st.dataDir);
        st.explicitModelsDir = propModels != null || (propModels == null && fileExplicitModels);
        st.modelsDir = propModels != null ? propModels
                : (fileExplicitModels ? fileModels : st.dataDir.resolve("models"));
        st.modelsDir = st.modelsDir.toAbsolutePath().normalize();
        return st;
    }

    private static String str(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : "";
    }

    public Path storageHome() {
        return storageHome;
    }

    public Path storageFile() {
        return storageFile;
    }

    public Path dataDir() {
        return dataDir;
    }

    public Path modelsDir() {
        return modelsDir;
    }

    public Path defaultModelsDir() {
        return dataDir.resolve("models").toAbsolutePath().normalize();
    }

    public boolean explicitModelsDir() {
        return explicitModelsDir;
    }

    public void setDataDir(String raw) {
        Path p = parsePath(raw);
        if (p == null) {
            return;
        }
        dataDir = p;
        if (!explicitModelsDir) {
            modelsDir = dataDir.resolve("models").toAbsolutePath().normalize();
        }
    }

    /** Point modelsDir at an existing models folder; empty/null returns to &lt;dataDir&gt;/models. */
    public void setModelsDir(String raw) {
        Path p = parsePath(raw);
        if (p == null) {
            explicitModelsDir = false;
            modelsDir = defaultModelsDir();
        } else {
            explicitModelsDir = true;
            modelsDir = p;
        }
    }

    public void save() {
        try {
            Files.createDirectories(storageHome);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("schemaVersion", Integer.valueOf(SCHEMA_VERSION));
            m.put("dataDir", dataDir.toString());
            if (explicitModelsDir) {
                m.put("modelsDir", modelsDir.toString());
            }
            Path tmp = storageFile.resolveSibling(storageFile.getFileName().toString() + ".tmp");
            Files.write(tmp, Json.stringify(m).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, storageFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, storageFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot save storage config: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ layout

    /** Shared optional RUAccent native package directory. */
    public Path accentDir() {
        return dataDir.resolve("accent").resolve("ruaccent").normalize();
    }

    public Path data(String relative) {
        return dataDir.resolve(relative).normalize();
    }

    public Path runtimeDir(String bundle) {
        return dataDir.resolve("engine/runtime").resolve(bundle).normalize();
    }

    public Path ipcDll() {
        return dataDir.resolve("chatvoice-ipc.dll");
    }

    public Path logsDir() {
        return dataDir.resolve("logs");
    }

    public Path downloadsDir() {
        return dataDir.resolve("downloads");
    }

    public Path stagingDir() {
        return dataDir.resolve("staging");
    }

    public Path exportsDir() {
        return dataDir.resolve("exports");
    }

    public Path asrDir() {
        return dataDir.resolve("asr");
    }

    public Path whisperBinDir() {
        return asrDir().resolve("whisper");
    }

    public Path customVoicesDir() {
        return dataDir.resolve("voices/custom");
    }

    public Path serversDir() {
        return dataDir.resolve("profiles/servers");
    }

    public Path qwenDir() {
        Path std = modelsDir.resolve(QWEN_SUBDIR);
        boolean stdPair = Files.isRegularFile(std.resolve(TALKER_FILE)) && Files.isRegularFile(std.resolve(TOKENIZER_FILE));
        boolean flatPair = Files.isRegularFile(modelsDir.resolve(TALKER_FILE))
                && Files.isRegularFile(modelsDir.resolve(TOKENIZER_FILE));
        if (stdPair) {
            return std;
        }
        if (flatPair) {
            return modelsDir;
        }
        boolean anyFlat = Files.exists(modelsDir.resolve(TALKER_FILE)) || Files.exists(modelsDir.resolve(TOKENIZER_FILE));
        boolean anyStd = Files.exists(std.resolve(TALKER_FILE)) || Files.exists(std.resolve(TOKENIZER_FILE));
        if (anyFlat && !anyStd) {
            return modelsDir;
        }
        return std;
    }

    public Path qwenFile(String name) {
        return qwenDir().resolve(name);
    }

    public Path whisperModelFile() {
        return modelsDir.resolve(WHISPER_SUBDIR).resolve(WHISPER_MODEL_FILE);
    }

    public Path whisperExe() {
        return whisperBinDir().resolve("whisper-cli.exe");
    }

    /**
     * Finds a folder holding talker-q8_0.gguf + tokenizer-q8_0.gguf: the selected folder
     * itself (flat), its qwen3-tts-1.7b-ru-stress subfolder, or one immediate child folder.
     * Returns the modelsDir root to persist (selected parent for standard layout, or the
     * selected/child folder for flat layout), or null when no pair is present.
     */
    public static Path findQwenModelsRoot(Path selected) {
        if (selected == null) {
            return null;
        }
        Path dir = selected.toAbsolutePath().normalize();
        if (hasQwenFiles(dir)) {
            return dir;
        }
        Path std = dir.resolve(QWEN_SUBDIR);
        if (hasQwenFiles(std)) {
            return dir;
        }
        try {
            if (Files.isDirectory(dir)) {
                List<Path> children = new ArrayList<Path>();
                java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir);
                try {
                    for (Path p : ds) {
                        if (Files.isDirectory(p)) {
                            children.add(p);
                        }
                    }
                } finally {
                    ds.close();
                }
                for (Path child : children) {
                    if (hasQwenFiles(child)) {
                        return child;
                    }
                }
            }
        } catch (IOException ignored) {
            // treat as not found
        }
        return null;
    }

    public static boolean hasQwenFiles(Path dir) {
        return dir != null && Files.isRegularFile(dir.resolve(TALKER_FILE))
                && Files.isRegularFile(dir.resolve(TOKENIZER_FILE));
    }

    /** SHA-256 hex (lowercase) of a regular file; Java 8. */
    public static String sha256(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = Files.newInputStream(file);
            try {
                byte[] buf = new byte[1024 * 1024];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        md.update(buf, 0, n);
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
}
