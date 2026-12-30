package dev.chatvoice.core.net;

import java.io.BufferedInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * HTTPS/HTTP resumable downloader with Range requests, pause/cancel, size and
 * SHA-256 verification and atomic install. Java 8 (HttpURLConnection + manual
 * redirects so the Range header survives CDN redirects).
 */
public final class ResumableDownload {
    public enum Status { COMPLETED, PAUSED, CANCELLED }

    public interface Control {
        boolean isPaused();
        boolean isCancelled();
    }

    public interface Progress {
        void onProgress(long downloaded, long total);
    }

    public static final class Outcome {
        public final Status status;
        public final long downloaded;
        public final long total;

        Outcome(Status status, long downloaded, long total) {
            this.status = status;
            this.downloaded = downloaded;
            this.total = total;
        }
    }

    private static final int MAX_REDIRECTS = 6;
    private static final int BUFFER_SIZE = 64 * 1024;

    private ResumableDownload() {}

    public static Outcome fetch(String url, Path partFile, Path targetFile, long expectedSize,
                                String expectedSha256, Control control, Progress progress) throws IOException {
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            throw new IOException("download url must be http(s): " + url);
        }
        if (control == null) {
            control = new Control() {
                @Override public boolean isPaused() { return false; }
                @Override public boolean isCancelled() { return false; }
            };
        }
        if (partFile.getParent() != null) {
            Files.createDirectories(partFile.getParent());
        }
        long existing = Files.exists(partFile) ? Files.size(partFile) : 0L;
        if (expectedSize > 0L && existing > expectedSize) {
            Files.deleteIfExists(partFile);
            existing = 0L;
        }
        if (expectedSize > 0L && existing == expectedSize) {
            return finalizePart(partFile, targetFile, expectedSize, expectedSha256, progress);
        }

        HttpURLConnection conn = null;
        try {
            conn = openWithRedirects(url, existing);
            int code = conn.getResponseCode();
            boolean append;
            if (code == 206 && existing > 0L) {
                String range = conn.getHeaderField("Content-Range");
                if (range != null && range.startsWith("bytes ")) {
                    String spec = range.substring(6);
                    int dash = spec.indexOf('-');
                    if (dash > 0) {
                        try {
                            long start = Long.parseLong(spec.substring(0, dash).trim());
                            if (start != existing) {
                                throw new IOException("unexpected Content-Range start " + start + " (expected " + existing + ")");
                            }
                        } catch (NumberFormatException ignored) {
                            // tolerate unparsable range as long as status is 206
                        }
                    }
                }
                append = true;
            } else if (code == 200) {
                append = false;
                existing = 0L;
            } else if (code == 416 && existing > 0L) {
                Files.deleteIfExists(partFile);
                throw new IOException("server rejected resume range (HTTP 416); partial file reset");
            } else {
                throw new IOException("download HTTP " + code + " for " + url);
            }
            long contentLength = conn.getContentLengthLong();
            long total = expectedSize > 0L ? expectedSize
                    : (contentLength >= 0L ? existing + contentLength : -1L);
            long downloaded = existing;
            if (progress != null) {
                progress.onProgress(downloaded, total);
            }
            InputStream in = new BufferedInputStream(conn.getInputStream(), BUFFER_SIZE);
            OutputStream out = new FileOutputStream(partFile.toFile(), append);
            byte[] buf = new byte[BUFFER_SIZE];
            boolean paused = false;
            boolean cancelled = false;
            try {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n == 0) {
                        continue;
                    }
                    if (control.isCancelled()) {
                        cancelled = true;
                        break;
                    }
                    if (control.isPaused()) {
                        paused = true;
                        break;
                    }
                    out.write(buf, 0, n);
                    downloaded += n;
                    if (progress != null) {
                        progress.onProgress(downloaded, total);
                    }
                }
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // ignore
                }
                try {
                    in.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
            if (cancelled || control.isCancelled()) {
                Files.deleteIfExists(partFile);
                return new Outcome(Status.CANCELLED, 0L, total);
            }
            if (paused || control.isPaused()) {
                return new Outcome(Status.PAUSED, downloaded, total);
            }
            return finishDownloaded(partFile, targetFile, expectedSize, expectedSha256, downloaded, total, progress);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static HttpURLConnection openWithRedirects(String url, long existing) throws IOException {
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL u = new URL(current);
            String scheme = u.getProtocol();
            if (!"https".equals(scheme) && !"http".equals(scheme)) {
                throw new IOException("unsupported download scheme: " + scheme);
            }
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "ChatVoice/0.1");
            conn.setRequestProperty("Accept", "*/*");
            if (existing > 0L) {
                conn.setRequestProperty("Range", "bytes=" + existing + "-");
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("redirect without Location for " + current);
                }
                current = new URL(u, location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("too many redirects downloading " + url);
    }

    private static Outcome finishDownloaded(Path partFile, Path targetFile, long expectedSize,
                                            String expectedSha256, long downloaded, long total,
                                            Progress progress) throws IOException {
        if (expectedSize > 0L && downloaded != expectedSize) {
            throw new IOException("download size mismatch: got " + downloaded + ", expected " + expectedSize);
        }
        return finalizePart(partFile, targetFile, downloaded, expectedSha256, progress);
    }

    private static Outcome finalizePart(Path partFile, Path targetFile, long expectedSize,
                                        String expectedSha256, Progress progress) throws IOException {
        long size = Files.exists(partFile) ? Files.size(partFile) : 0L;
        if (expectedSize > 0L && size != expectedSize) {
            throw new IOException("download size mismatch: got " + size + ", expected " + expectedSize);
        }
        if (expectedSha256 != null && !expectedSha256.isEmpty()) {
            String actual = sha256Hex(partFile);
            if (!expectedSha256.equalsIgnoreCase(actual)) {
                Files.deleteIfExists(partFile);
                throw new IOException("SHA-256 mismatch: got " + actual + ", expected " + expectedSha256);
            }
        }
        if (targetFile.getParent() != null) {
            Files.createDirectories(targetFile.getParent());
        }
        try {
            Files.move(partFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(partFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
        }
        if (progress != null) {
            progress.onProgress(size, expectedSize > 0L ? expectedSize : size);
        }
        return new Outcome(Status.COMPLETED, size, expectedSize > 0L ? expectedSize : size);
    }

    public static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = Files.newInputStream(file);
            try {
                byte[] buf = new byte[BUFFER_SIZE];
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
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
