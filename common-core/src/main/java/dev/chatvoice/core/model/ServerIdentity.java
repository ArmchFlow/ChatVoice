package dev.chatvoice.core.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Stable, privacy-conscious server/world keys (never game credentials). */
public final class ServerIdentity {
    private ServerIdentity() {}

    public static String normalizeMultiplayerAddress(String rawAddress) {
        String s = rawAddress == null ? "" : rawAddress.trim().toLowerCase(Locale.ROOT);
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        // ServerData.ip has no scheme/userinfo; strip any accidental userinfo defensively.
        int at = s.lastIndexOf('@');
        if (at >= 0) {
            s = s.substring(at + 1);
        }
        return s.isEmpty() ? "unknown-server" : s;
    }

    public static String multiplayerKey(String rawAddress) {
        return "multiplayer:" + normalizeMultiplayerAddress(rawAddress);
    }

    public static String singleplayerKey(String worldId) {
        String s = worldId == null ? "" : worldId.trim().toLowerCase(Locale.ROOT);
        return "singleplayer:" + (s.isEmpty() ? "unknown-world" : s);
    }

    public static String kindOf(String serverKey) {
        return serverKey != null && serverKey.startsWith("singleplayer:") ? "singleplayer" : "multiplayer";
    }

    /** Returns a stable URL-safe file name (SHA-256 hex) for a server key. */
    public static String fileNameFor(String serverKey) {
        return sha256Hex(serverKey == null ? "" : serverKey).substring(0, 40) + ".json";
    }

    public static String sha256Hex(String utf8) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((utf8 == null ? "" : utf8).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format("%02x", Integer.valueOf(b & 0xFF)));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
