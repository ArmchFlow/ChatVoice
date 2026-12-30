package dev.chatvoice.fabric.runtime;

import dev.chatvoice.core.storage.ChatVoiceStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts the embedded offline runtime (IPC DLL + CPU and Vulkan Host bundles) into the
 * shared data directory on first launch, and refreshes embedded bundles whenever the JAR
 * carries a newer archive (marker SHA-256 check). CUDA stays an optional package.
 */
public final class RuntimeBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final String BASE = "/assets/chatvoice/bootstrap/";

    private RuntimeBootstrap() {}

    public static void ensure(ChatVoiceStorage storage) {
        if (storage == null) {
            return;
        }
        try {
            Files.createDirectories(storage.dataDir());
            extractIpc(storage.ipcDll());
            ensureBundle(storage, "cpu");
            ensureBundle(storage, "vulkan");
        } catch (Throwable t) {
            LOGGER.error("ChatVoice: embedded runtime bootstrap failed: {}", t.toString());
        }
    }

    private static void extractIpc(Path target) throws IOException {
        byte[] data = readResource("chatvoice-ipc.dll");
        if (data == null) {
            return;
        }
        if (Files.isRegularFile(target)) {
            try {
                if (Arrays.equals(Files.readAllBytes(target), data)) {
                    return;
                }
            } catch (IOException ignored) {
                // fall through and refresh
            }
        }
        writeAtomic(target, data);
        LOGGER.info("ChatVoice: extracted/updated bundled {}", target.getFileName());
    }

    private static void ensureBundle(ChatVoiceStorage storage, String bundle) throws IOException {
        Path dir = storage.runtimeDir(bundle);
        Path host = dir.resolve("chatvoice-tts-host.exe");
        String zip = "runtime-" + bundle + ".zip";
        byte[] archive = readResource(zip);
        if (archive == null) {
            LOGGER.warn("ChatVoice: bundled runtime resource missing: {}", zip);
            return;
        }
        String sha = sha256Hex(archive);
        Path marker = dir.resolve(".bootstrap.sha256");
        String stored = "";
        if (Files.isRegularFile(marker)) {
            try {
                stored = new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim();
            } catch (IOException ignored) {
                stored = "";
            }
        }
        if (Files.isRegularFile(host) && sha.equalsIgnoreCase(stored)) {
            return;
        }
        Files.createDirectories(dir);
        Path dirNorm = dir.toAbsolutePath().normalize();
        int count = 0;
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(archive));
        try {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (name.indexOf('/') >= 0 || name.contains("..") || name.isEmpty()) {
                    throw new IOException("unsafe bundled runtime member: " + entry.getName());
                }
                Path out = dirNorm.resolve(name).normalize();
                if (!out.startsWith(dirNorm)) {
                    throw new IOException("unsafe bundled runtime member: " + entry.getName());
                }
                writeAtomicStream(out, zis, buf);
                count++;
            }
        } finally {
            zis.close();
        }
        writeAtomic(marker, (sha + "\n").getBytes(StandardCharsets.UTF_8));
        LOGGER.info("ChatVoice: extracted bundled runtime {} ({} files) -> {}", bundle, Integer.valueOf(count), dir);
    }

    private static void writeAtomicStream(Path out, InputStream in, byte[] buf) throws IOException {
        Path tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
        OutputStream os = Files.newOutputStream(tmp);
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
        moveAtomic(tmp, out);
    }

    private static byte[] readResource(String name) throws IOException {
        InputStream in = RuntimeBootstrap.class.getResourceAsStream(BASE + name);
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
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

    private static void writeAtomic(Path target, byte[] data) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.write(tmp, data);
        moveAtomic(tmp, target);
    }

    private static void moveAtomic(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
