package dev.chatvoice.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** All ChatVoice player settings for one server or singleplayer world. */
public final class ServerProfile {
    public static final int SCHEMA_VERSION = 1;

    public int schemaVersion = SCHEMA_VERSION;
    public String serverKey = "";
    public String displayName = "";
    public String kind = "multiplayer";
    public long updatedEpochMs;
    public final Map<UUID, PlayerProfile> players = new LinkedHashMap<UUID, PlayerProfile>();

    public ServerProfile() {}

    public ServerProfile(String serverKey, String displayName, String kind) {
        this.serverKey = serverKey == null ? "" : serverKey;
        this.displayName = displayName == null ? "" : displayName;
        this.kind = kind == null ? "multiplayer" : kind;
    }

    public PlayerProfile get(UUID uuid) {
        return uuid == null ? null : players.get(uuid);
    }

    public PlayerProfile getOrCreate(UUID uuid, String name) {
        if (uuid == null) {
            throw new IllegalArgumentException("uuid is null");
        }
        PlayerProfile p = players.get(uuid);
        if (p == null) {
            p = new PlayerProfile(uuid);
            players.put(uuid, p);
        }
        if (name != null && !name.isEmpty()) {
            p.lastName = name;
        }
        return p;
    }

    public PlayerProfile remove(UUID uuid) {
        return uuid == null ? null : players.remove(uuid);
    }

    public PlayerProfile findByName(String name) {
        if (name == null) {
            return null;
        }
        for (PlayerProfile p : players.values()) {
            if (name.equalsIgnoreCase(p.lastName)) {
                return p;
            }
        }
        return null;
    }

    public List<PlayerProfile> playersNamed(String prefix) {
        List<PlayerProfile> out = new ArrayList<PlayerProfile>();
        String q = prefix == null ? "" : prefix.trim().toLowerCase(java.util.Locale.ROOT);
        for (PlayerProfile p : players.values()) {
            if (q.isEmpty() || p.lastName.toLowerCase(java.util.Locale.ROOT).contains(q)
                    || p.playerId.toString().startsWith(q)) {
                out.add(p);
            }
        }
        return out;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("schemaVersion", Integer.valueOf(schemaVersion));
        m.put("serverKey", serverKey == null ? "" : serverKey);
        m.put("displayName", displayName == null ? "" : displayName);
        m.put("kind", kind == null ? "multiplayer" : kind);
        m.put("updatedEpochMs", Long.valueOf(updatedEpochMs));
        List<Object> list = new ArrayList<Object>();
        for (PlayerProfile p : players.values()) {
            list.add(p.toMap());
        }
        m.put("players", list);
        return m;
    }

    public static ServerProfile fromMap(Map<?, ?> m) {
        ServerProfile s = new ServerProfile();
        Object sv = m.get("schemaVersion");
        s.schemaVersion = sv instanceof Number ? ((Number) sv).intValue() : 0;
        if (s.schemaVersion > SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported server profile schema version " + s.schemaVersion);
        }
        if (s.schemaVersion < 1) {
            throw new IllegalArgumentException("invalid server profile schema version " + s.schemaVersion);
        }
        Object sk = m.get("serverKey");
        s.serverKey = sk instanceof String ? (String) sk : "";
        Object dn = m.get("displayName");
        s.displayName = dn instanceof String ? (String) dn : "";
        Object kd = m.get("kind");
        s.kind = kd instanceof String ? (String) kd : "multiplayer";
        Object up = m.get("updatedEpochMs");
        s.updatedEpochMs = up instanceof Number ? ((Number) up).longValue() : 0L;
        Object pl = m.get("players");
        if (pl instanceof List) {
            for (Object o : (List<?>) pl) {
                if (o instanceof Map) {
                    PlayerProfile p = PlayerProfile.fromMap((Map<?, ?>) o);
                    s.players.put(p.playerId, p);
                }
            }
        }
        return s;
    }
}
