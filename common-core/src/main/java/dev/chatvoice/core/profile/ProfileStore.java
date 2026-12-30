package dev.chatvoice.core.profile;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.model.ServerIdentity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Stores one versioned JSON file per server profile; atomic write via temp + move. Java 8. */
public final class ProfileStore {
    private final Path dir;

    public ProfileStore(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
    }

    public Path directory() {
        return dir;
    }

    public Path fileFor(String serverKey) {
        return dir.resolve(ServerIdentity.fileNameFor(serverKey));
    }

    public boolean exists(String serverKey) {
        return Files.isRegularFile(fileFor(serverKey));
    }

    public ServerProfile loadOrCreate(String serverKey, String displayName, String kind) throws IOException {
        ServerProfile p = load(serverKey);
        if (p != null) {
            if (displayName != null && !displayName.isEmpty()) {
                p.displayName = displayName;
            }
            return p;
        }
        ServerProfile fresh = new ServerProfile(serverKey, displayName == null ? "" : displayName,
                kind == null ? ServerIdentity.kindOf(serverKey) : kind);
        fresh.updatedEpochMs = System.currentTimeMillis();
        return fresh;
    }

    public ServerProfile load(String serverKey) throws IOException {
        Path file = fileFor(serverKey);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IOException("corrupt server profile " + file.getFileName() + ": " + e.getMessage(), e);
        }
        if (!(root instanceof Map)) {
            throw new IOException("server profile root is not an object: " + file.getFileName());
        }
        try {
            ServerProfile p = ServerProfile.fromMap((Map<?, ?>) root);
            if (!serverKey.equals(p.serverKey)) {
                throw new IOException("server profile key mismatch in " + file.getFileName());
            }
            return p;
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid server profile " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    public void save(ServerProfile profile) throws IOException {
        if (profile == null || profile.serverKey == null || profile.serverKey.isEmpty()) {
            throw new IOException("refusing to save profile without serverKey");
        }
        Files.createDirectories(dir);
        profile.updatedEpochMs = System.currentTimeMillis();
        Path target = fileFor(profile.serverKey);
        Path tmp = dir.resolve(target.getFileName().toString() + ".tmp");
        byte[] data = (Json.stringify(profile.toMap()) + "\n").getBytes(StandardCharsets.UTF_8);
        Files.write(tmp, data);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public List<ServerProfile> loadAll() throws IOException {
        List<ServerProfile> out = new ArrayList<ServerProfile>();
        DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json");
        try {
            for (Path p : stream) {
                String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                try {
                    Object root = Json.parse(text);
                    if (root instanceof Map) {
                        out.add(ServerProfile.fromMap((Map<?, ?>) root));
                    }
                } catch (RuntimeException ignored) {
                    // skip foreign/corrupt files when enumerating; load(key) still reports errors
                }
            }
        } finally {
            stream.close();
        }
        return out;
    }
}
