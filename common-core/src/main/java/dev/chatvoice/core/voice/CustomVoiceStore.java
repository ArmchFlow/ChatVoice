package dev.chatvoice.core.voice;

import dev.chatvoice.core.json.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fast-catalog store of user-created voice profiles:
 * {@code <root>/<voiceId>/{voice.json,ref.spk,ref.rvq,ref.txt}}.
 * Path-safe ids, verified file sizes/hashes, atomic per-file writes. Java 8.
 */
public final class CustomVoiceStore {
    public static final int SPK_BYTES = 8192;
    private static final long MAX_RVQ_BYTES = 1024L * 1024L;
    private static final long MAX_JSON_BYTES = 64L * 1024L;

    private final Path root;

    public CustomVoiceStore(Path rootDir) throws IOException {
        Files.createDirectories(rootDir);
        this.root = rootDir.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public static boolean isValidVoiceId(String id) {
        if (id == null || id.isEmpty() || id.length() > 64) {
            return false;
        }
        if (".".equals(id) || "..".equals(id)) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        String upper = id.toUpperCase(Locale.ROOT);
        int dot = upper.indexOf('.');
        String base = dot >= 0 ? upper.substring(0, dot) : upper;
        if (base.isEmpty()) {
            return false;
        }
        if ("CON".equals(base) || "PRN".equals(base) || "AUX".equals(base) || "NUL".equals(base)) {
            return false;
        }
        if (base.length() == 4 && (base.startsWith("COM") || base.startsWith("LPT"))
                && base.charAt(3) >= '1' && base.charAt(3) <= '9') {
            return false;
        }
        return true;
    }

    public static boolean isValidRefText(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        if (text.indexOf('\0') >= 0) {
            return false;
        }
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        return bytes >= 1 && bytes <= 8192;
    }

    /**
     * Normalizes a reference transcript for ICL conditioning: single spaces between
     * words, no spaces before punctuation, and a space after punctuation followed by
     * a word. Missing spaces after sentence punctuation noticeably degrade cloned
     * voice quality (noisy output), so transcripts are normalized before saving and
     * before registering voices with the Host.
     */
    public static String normalizeTranscript(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder ws = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == '\u00A0') {
                c = ' ';
            }
            ws.append(c);
        }
        String raw = ws.toString();
        StringBuilder compact = new StringBuilder(raw.length());
        boolean pendingSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ') {
                pendingSpace = true;
                continue;
            }
            if (isTranscriptPunctuation(c)) {
                if (compact.length() > 0 && compact.charAt(compact.length() - 1) == ' ') {
                    compact.setLength(compact.length() - 1);
                }
            } else if (pendingSpace && compact.length() > 0 && compact.charAt(compact.length() - 1) != ' ') {
                compact.append(' ');
            }
            compact.append(c);
            pendingSpace = false;
        }
        String collapsed = compact.toString().trim();
        StringBuilder out = new StringBuilder(collapsed.length() + 8);
        for (int i = 0; i < collapsed.length(); i++) {
            char c = collapsed.charAt(i);
            out.append(c);
            if (isTranscriptPunctuation(c) && i + 1 < collapsed.length()) {
                char n = collapsed.charAt(i + 1);
                boolean closing = n == ')' || n == ']' || n == '"' || n == '\'' || n == '»' || n == '”' || n == '.'
                        || n == '…';
                boolean startsWord = Character.isLetterOrDigit(n) || n == '«' || n == '“' || n == '(';
                if (!closing && n != ' ' && startsWord) {
                    boolean decimal = c == '.' && i > 0 && Character.isDigit(collapsed.charAt(i - 1))
                            && Character.isDigit(n);
                    if (!decimal) {
                        out.append(' ');
                    }
                }
            }
        }
        return out.toString();
    }

    private static boolean isTranscriptPunctuation(char c) {
        return c == ',' || c == '.' || c == '!' || c == '?' || c == ';' || c == ':' || c == '…';
    }

    public static String normalizeDisplayName(String name) {
        if (name == null) {
            return null;
        }
        String t = name.trim();
        if (t.isEmpty() || t.length() > 128) {
            return null;
        }
        for (int i = 0; i < t.length(); i++) {
            if (Character.isISOControl(t.charAt(i))) {
                return null;
            }
        }
        return t;
    }

    public Path dirFor(String id) {
        if (!isValidVoiceId(id)) {
            throw new IllegalArgumentException("invalid voice id: " + id);
        }
        Path p = root.resolve(id).normalize();
        if (!p.startsWith(root) || p.equals(root)) {
            throw new IllegalArgumentException("voice id escapes store root: " + id);
        }
        return p;
    }

    public boolean exists(String id) {
        if (!isValidVoiceId(id)) {
            return false;
        }
        return Files.isRegularFile(dirFor(id).resolve("voice.json"));
    }

    public static void validateProfile(CustomVoiceProfile p) throws IOException {
        if (p == null || p.meta == null) {
            throw new IOException("voice profile is missing metadata");
        }
        CustomVoiceMeta m = p.meta;
        if (m.schemaVersion != CustomVoiceMeta.SCHEMA_VERSION) {
            throw new IOException("unsupported voice metadata schema version " + m.schemaVersion);
        }
        if (!isValidVoiceId(m.id)) {
            throw new IOException("invalid voice id: " + m.id);
        }
        if (normalizeDisplayName(m.displayName) == null) {
            throw new IOException("invalid voice display name");
        }
        if (!isValidRefText(p.refText)) {
            throw new IOException("invalid reference transcript (1..8192 UTF-8 bytes, no NUL)");
        }
        if (m.refText == null || !m.refText.equals(p.refText)) {
            throw new IOException("voice metadata transcript does not match ref.txt");
        }
        if (p.spk == null || p.spk.length != SPK_BYTES) {
            throw new IOException("speaker embedding must be exactly " + SPK_BYTES + " bytes");
        }
        if (p.rvq == null || p.rvq.length == 0 || (long) p.rvq.length > MAX_RVQ_BYTES) {
            throw new IOException("invalid voice codec payload size");
        }
        if (m.frames <= 0 || m.numCodebooks <= 0) {
            throw new IOException("invalid voice frame/codebook metadata");
        }
        long expected = ((long) m.frames * (long) m.numCodebooks * 11L + 7L) / 8L;
        if (expected != (long) p.rvq.length) {
            throw new IOException("voice codec payload size does not match frames/codebooks");
        }
        if (m.spkBytes > 0 && m.spkBytes != p.spk.length) {
            throw new IOException("speaker embedding size mismatch");
        }
        if (m.rvqBytes > 0 && m.rvqBytes != p.rvq.length) {
            throw new IOException("voice codec payload size mismatch");
        }
        String spkHash = sha256Hex(p.spk);
        if (m.spkSha256 != null && !m.spkSha256.isEmpty() && !spkHash.equals(m.spkSha256)) {
            throw new IOException("speaker embedding hash mismatch");
        }
        String rvqHash = sha256Hex(p.rvq);
        if (m.rvqSha256 != null && !m.rvqSha256.isEmpty() && !rvqHash.equals(m.rvqSha256)) {
            throw new IOException("voice codec payload hash mismatch");
        }
    }

    public CustomVoiceProfile load(String id) throws IOException {
        Path dir = dirFor(id);
        Path metaFile = dir.resolve("voice.json");
        if (!Files.isRegularFile(metaFile)) {
            throw new IOException("voice not found: " + id);
        }
        Object rootObj;
        try {
            rootObj = Json.parse(new String(readLimited(metaFile, MAX_JSON_BYTES), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("corrupt voice metadata for " + id + ": " + e.getMessage(), e);
        }
        if (!(rootObj instanceof Map)) {
            throw new IOException("voice metadata root is not an object: " + id);
        }
        CustomVoiceMeta meta;
        try {
            meta = CustomVoiceMeta.fromMap((Map<?, ?>) rootObj);
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid voice metadata for " + id + ": " + e.getMessage(), e);
        }
        if (!id.equals(meta.id)) {
            throw new IOException("voice metadata id mismatch in " + id);
        }
        byte[] spk = readLimited(dir.resolve("ref.spk"), SPK_BYTES);
        byte[] rvq = readLimited(dir.resolve("ref.rvq"), MAX_RVQ_BYTES);
        byte[] txtBytes = readLimited(dir.resolve("ref.txt"), MAX_JSON_BYTES);
        String refText = new String(txtBytes, StandardCharsets.UTF_8);
        CustomVoiceProfile profile = new CustomVoiceProfile(meta, spk, rvq, refText);
        validateProfile(profile);
        return profile;
    }

    public List<CustomVoiceProfile> loadAll() {
        List<CustomVoiceProfile> out = new ArrayList<CustomVoiceProfile>();
        DirectoryStream<Path> stream = null;
        try {
            stream = Files.newDirectoryStream(root);
            for (Path p : stream) {
                if (!Files.isDirectory(p)) {
                    continue;
                }
                String id = p.getFileName().toString();
                if (!isValidVoiceId(id)) {
                    continue;
                }
                try {
                    out.add(load(id));
                } catch (IOException ignored) {
                    // corrupt or partial profile: skip it, keep the rest of the catalog
                } catch (IllegalArgumentException ignored) {
                    // skip unsafe entry names
                }
            }
        } catch (IOException ignored) {
            // empty catalog on unreadable root
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
        Collections.sort(out, new Comparator<CustomVoiceProfile>() {
            @Override
            public int compare(CustomVoiceProfile a, CustomVoiceProfile b) {
                int c = Long.compare(a.meta.createdAtEpochMs, b.meta.createdAtEpochMs);
                return c != 0 ? c : a.meta.id.compareTo(b.meta.id);
            }
        });
        return out;
    }

    public List<CustomVoiceMeta> list() {
        List<CustomVoiceProfile> all = loadAll();
        List<CustomVoiceMeta> out = new ArrayList<CustomVoiceMeta>(all.size());
        for (CustomVoiceProfile p : all) {
            out.add(p.meta);
        }
        return out;
    }

    public void save(CustomVoiceProfile p) throws IOException {
        if (p == null || p.meta == null) {
            throw new IOException("voice profile is missing metadata");
        }
        CustomVoiceMeta m = p.meta;
        if (!isValidVoiceId(m.id)) {
            throw new IOException("invalid voice id: " + m.id);
        }
        String display = normalizeDisplayName(m.displayName);
        if (display == null) {
            throw new IOException("invalid voice display name");
        }
        long now = System.currentTimeMillis();
        m.schemaVersion = CustomVoiceMeta.SCHEMA_VERSION;
        m.displayName = display;
        m.refText = p.refText;
        m.spkBytes = p.spk == null ? 0 : p.spk.length;
        m.rvqBytes = p.rvq == null ? 0 : p.rvq.length;
        m.spkSha256 = p.spk == null ? "" : sha256Hex(p.spk);
        m.rvqSha256 = p.rvq == null ? "" : sha256Hex(p.rvq);
        if (m.createdAtEpochMs <= 0L) {
            m.createdAtEpochMs = now;
        }
        m.updatedAtEpochMs = now;
        validateProfile(p);
        Path dir = dirFor(m.id);
        Files.createDirectories(dir);
        writeAtomic(dir.resolve("ref.spk"), p.spk);
        writeAtomic(dir.resolve("ref.rvq"), p.rvq);
        writeAtomic(dir.resolve("ref.txt"), p.refText.getBytes(StandardCharsets.UTF_8));
        writeAtomic(dir.resolve("voice.json"),
                (Json.stringify(m.toMap()) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    public void rename(String id, String newDisplayName) throws IOException {
        String display = normalizeDisplayName(newDisplayName);
        if (display == null) {
            throw new IOException("invalid voice display name");
        }
        CustomVoiceProfile p = load(id);
        p.meta.displayName = display;
        save(p);
    }

    public boolean delete(String id) throws IOException {
        Path dir = dirFor(id);
        if (!Files.exists(dir)) {
            return false;
        }
        deleteTree(dir);
        return true;
    }

    public static void deleteTree(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data == null ? new byte[0] : data);
            char[] hex = "0123456789abcdef".toCharArray();
            char[] out = new char[d.length * 2];
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = hex[v >>> 4];
                out[i * 2 + 1] = hex[v & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static byte[] readLimited(Path file, long maxBytes) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("missing voice file: " + file.getFileName());
        }
        long size = Files.size(file);
        if (size > maxBytes) {
            throw new IOException("voice file is too large: " + file.getFileName());
        }
        return Files.readAllBytes(file);
    }

    private static void writeAtomic(Path target, byte[] data) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.write(tmp, data);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
