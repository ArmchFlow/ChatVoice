package dev.chatvoice.core.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Per-server player profile keyed by UUID. Java 8 compatible. */
public final class PlayerProfile {
    public UUID playerId;
    public String lastName = "";
    public String voiceId = "";
    public boolean enabled = true;
    public double volume = 1.0D;
    public long lastSeenEpochMs;

    public PlayerProfile() {}

    public PlayerProfile(UUID playerId) {
        this.playerId = playerId;
    }

    public boolean usesDefaultVoice() {
        return voiceId == null || voiceId.trim().isEmpty();
    }

    public static final double MAX_VOLUME = 2.0D;

    public double clampedVolume() {
        if (Double.isNaN(volume) || volume < 0.0D) {
            return 0.0D;
        }
        return Math.min(MAX_VOLUME, volume);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("uuid", playerId == null ? "" : playerId.toString());
        m.put("lastName", lastName == null ? "" : lastName);
        m.put("voiceId", voiceId == null ? "" : voiceId);
        m.put("enabled", Boolean.valueOf(enabled));
        m.put("volume", Double.valueOf(clampedVolume()));
        m.put("lastSeenEpochMs", Long.valueOf(lastSeenEpochMs));
        return m;
    }

    public static PlayerProfile fromMap(Map<?, ?> m) {
        PlayerProfile p = new PlayerProfile();
        Object id = m.get("uuid");
        if (!(id instanceof String)) {
            throw new IllegalArgumentException("player profile uuid missing");
        }
        try {
            p.playerId = UUID.fromString((String) id);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid player uuid: " + id);
        }
        Object ln = m.get("lastName");
        p.lastName = ln instanceof String ? (String) ln : "";
        Object v = m.get("voiceId");
        p.voiceId = v instanceof String ? (String) v : "";
        Object en = m.get("enabled");
        p.enabled = !(en instanceof Boolean) || ((Boolean) en).booleanValue();
        Object vol = m.get("volume");
        p.volume = vol instanceof Number ? ((Number) vol).doubleValue() : 1.0D;
        if (Double.isNaN(p.volume) || p.volume < 0.0D) {
            p.volume = 0.0D;
        } else if (p.volume > MAX_VOLUME) {
            p.volume = MAX_VOLUME;
        }
        Object seen = m.get("lastSeenEpochMs");
        p.lastSeenEpochMs = seen instanceof Number ? ((Number) seen).longValue() : 0L;
        return p;
    }
}
