package dev.chatvoice.core.util;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Bounded, atomic ZIP helpers for profile bundles. Java 8, no extraction to arbitrary paths. */
public final class ZipUtil {
    private ZipUtil() {}

    public interface EntryFilter {
        void check(String entryName) throws IOException;
    }

    public static Map<String, byte[]> read(Path zipFile, int maxEntries, long maxEntryBytes, long maxTotalBytes,
                                           EntryFilter filter) throws IOException {
        if (zipFile == null || !Files.isRegularFile(zipFile)) {
            throw new IOException("archive not found: " + zipFile);
        }
        Map<String, byte[]> out = new LinkedHashMap<String, byte[]>();
        long total = 0L;
        int count = 0;
        ZipInputStream in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipFile)));
        try {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = in.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty()) {
                    throw new IOException("archive contains an empty entry name");
                }
                if (name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
                    throw new IOException("unsafe archive entry name: " + name);
                }
                filter.check(name);
                count++;
                if (count > maxEntries) {
                    throw new IOException("archive has too many entries");
                }
                if (out.containsKey(name)) {
                    throw new IOException("duplicate archive entry: " + name);
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                long size = 0L;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    size += n;
                    if (size > maxEntryBytes) {
                        throw new IOException("archive entry is too large: " + name);
                    }
                    total += n;
                    if (total > maxTotalBytes) {
                        throw new IOException("archive is too large");
                    }
                    bytes.write(buf, 0, n);
                }
                out.put(name, bytes.toByteArray());
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
        if (out.isEmpty()) {
            throw new IOException("archive is empty");
        }
        return out;
    }

    public static void write(Path zipFile, Map<String, byte[]> entries) throws IOException {
        if (zipFile == null) {
            throw new IOException("archive path is missing");
        }
        Path parent = zipFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = zipFile.resolveSibling(zipFile.getFileName().toString() + ".tmp");
        ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp));
        try {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTime(0L);
                out.putNextEntry(ze);
                out.write(e.getValue());
                out.closeEntry();
            }
        } finally {
            out.close();
        }
        try {
            Files.move(tmp, zipFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, zipFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
