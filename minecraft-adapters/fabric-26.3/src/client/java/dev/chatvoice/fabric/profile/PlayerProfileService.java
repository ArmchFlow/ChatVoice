package dev.chatvoice.fabric.profile;

import com.mojang.authlib.GameProfile;
import dev.chatvoice.core.model.PlayerProfile;
import dev.chatvoice.core.model.ServerIdentity;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.profile.ProfileStore;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Server-scoped UUID player profiles. Persistence lives in common-core
 * ProfileStore (one versioned JSON per server, atomic write). IO runs on a
 * daemon executor so chat/game threads never wait on disk.
 */
public final class PlayerProfileService {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");

    public static final class Resolved {
        public final boolean enabled;
        public final String voiceId;
        public final float volume;

        Resolved(boolean enabled, String voiceId, float volume) {
            this.enabled = enabled;
            this.voiceId = voiceId;
            this.volume = volume;
        }
    }

    public static final class PlayerView {
        public UUID uuid;
        public String name;
        public boolean online;
        public String voiceId; // empty = server default
        public boolean enabled;
        public double volume;
    }

    private static final class ServerContext {
        final String key;
        final String displayName;
        final String kind;

        ServerContext(String key, String displayName, String kind) {
            this.key = key;
            this.displayName = displayName;
            this.kind = kind;
        }
    }

    private final ChatVoiceConfig config;
    private volatile ProfileStore store;
    private final ExecutorService io;
    private ServerProfile server;
    private String serverKey = "";
    private String serverDisplay = "";
    private boolean dirty;

    public PlayerProfileService(ChatVoiceConfig config) {
        this.config = config;
        ProfileStore st = null;
        try {
            st = new ProfileStore(config.serversDir());
        } catch (IOException e) {
            LOGGER.error("ChatVoice: cannot create server profile store", e);
        }
        this.store = st;
        ThreadFactory tf = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-Profiles");
                t.setDaemon(true);
                return t;
            }
        };
        this.io = Executors.newSingleThreadExecutor(tf);
    }

    /** Re-target the shared server profile store after the data folder changed. */
    public synchronized void rebindStore() {
        if (dirty && store != null && server != null) {
            try {
                store.save(ServerProfile.fromMap(server.toMap()));
                dirty = false;
            } catch (IOException e) {
                LOGGER.warn("ChatVoice: failed to flush server profile before storage move: {}", e.toString());
            }
        }
        try {
            store = new ProfileStore(config.serversDir());
        } catch (IOException e) {
            LOGGER.error("ChatVoice: cannot reopen server profile store", e);
            store = null;
        }
        if (server != null) {
            dirty = true;
            saveAsyncLocked();
        }
    }

    private ServerContext context(Minecraft mc) {
        if (mc == null) {
            return null;
        }
        try {
            MinecraftServer single = mc.getSingleplayerServer();
            if (single != null && mc.hasSingleplayerServer()) {
                String world = "";
                try {
                    world = single.getWorldData().getLevelName();
                } catch (Throwable ignored) {
                    // fall through to fallback below
                }
                String key = ServerIdentity.singleplayerKey(world);
                return new ServerContext(key, world, "singleplayer");
            }
            ServerData sd = mc.getCurrentServer();
            if (sd != null) {
                String addr = sd.ip == null ? "" : sd.ip;
                String key = ServerIdentity.multiplayerKey(addr);
                String name = sd.name == null || sd.name.trim().isEmpty() ? addr : sd.name;
                return new ServerContext(key, name, "multiplayer");
            }
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice: server context resolution failed: {}", t.toString());
        }
        return null;
    }

    public synchronized void onJoin(Minecraft mc) {
        ServerContext ctx = context(mc);
        if (ctx == null) {
            server = null;
            serverKey = "";
            serverDisplay = "";
            return;
        }
        serverKey = ctx.key;
        serverDisplay = ctx.displayName;
        ServerProfile loaded = null;
        if (store != null) {
            try {
                loaded = store.loadOrCreate(ctx.key, ctx.displayName, ctx.kind);
            } catch (IOException e) {
                LOGGER.error("ChatVoice: failed to load server profile {}: {}", ctx.key, e.toString());
            }
        }
        server = loaded != null ? loaded : new ServerProfile(ctx.key, ctx.displayName, ctx.kind);
        dirty = false;
        LOGGER.info("ChatVoice server profile active: {} ({} known players)", ctx.key, Integer.valueOf(server.players.size()));
    }

    public synchronized void onDisconnect() {
        if (dirty) {
            saveAsyncLocked();
        }
        server = null;
        serverKey = "";
        serverDisplay = "";
    }

    public synchronized Resolved resolve(UUID playerId, String name) {
        if (playerId == null) {
            return new Resolved(true, config.defaultVoice, (float) config.volume);
        }
        if (server == null) {
            return new Resolved(true, config.defaultVoice, (float) config.volume);
        }
        PlayerProfile p = server.getOrCreate(playerId, name);
        if (name != null && !name.isEmpty() && !name.equals(p.lastName)) {
            p.lastName = name;
            dirty = true;
        }
        p.lastSeenEpochMs = System.currentTimeMillis();
        dirty = true;
        String voice = p.usesDefaultVoice() ? config.defaultVoice : p.voiceId;
        double vol = config.volume * p.clampedVolume();
        return new Resolved(p.enabled, voice, (float) Math.max(0.0D, Math.min(2.0D, vol)));
    }

    private void saveAsyncLocked() {
        if (store == null || server == null) {
            return;
        }
        final ServerProfile snapshot = ServerProfile.fromMap(server.toMap());
        dirty = false;
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    store.save(snapshot);
                } catch (IOException e) {
                    LOGGER.error("ChatVoice: failed to save server profile {}: {}", snapshot.serverKey, e.toString());
                }
            }
        });
    }

    private synchronized PlayerProfile profileForEdit(UUID id, String name) {
        if (server == null) {
            return null;
        }
        PlayerProfile p = server.getOrCreate(id, name == null ? "" : name);
        dirty = true;
        return p;
    }

    public void setVoice(UUID id, String name, String voiceId) {
        synchronized (this) {
            PlayerProfile p = profileForEdit(id, name);
            if (p == null) {
                return;
            }
            p.voiceId = voiceId == null ? "" : voiceId.trim();
            saveAsyncLocked();
        }
    }

    public void setEnabled(UUID id, String name, boolean enabled) {
        synchronized (this) {
            PlayerProfile p = profileForEdit(id, name);
            if (p == null) {
                return;
            }
            p.enabled = enabled;
            saveAsyncLocked();
        }
    }

    public void setVolume(UUID id, String name, double volume) {
        synchronized (this) {
            PlayerProfile p = profileForEdit(id, name);
            if (p == null) {
                return;
            }
            p.volume = Math.max(0.0D, Math.min(2.0D, volume));
            saveAsyncLocked();
        }
    }

    public void resetPlayer(UUID id, String name) {
        synchronized (this) {
            if (server == null || id == null) {
                return;
            }
            server.remove(id);
            server.getOrCreate(id, name == null ? "" : name);
            dirty = true;
            saveAsyncLocked();
        }
    }

    /** Online players first, then previously encountered players from this server profile. */
    public List<PlayerView> views(Minecraft mc) {
        Map<UUID, PlayerView> out = new LinkedHashMap<UUID, PlayerView>();
        synchronized (this) {
            if (mc != null && mc.getConnection() != null) {
                Collection<PlayerInfo> online = mc.getConnection().getOnlinePlayers();
                if (online != null) {
                    for (PlayerInfo info : online) {
                        GameProfile gp = info.getProfile();
                        if (gp == null || gp.id() == null) {
                            continue;
                        }
                        PlayerProfile p = server == null ? null : server.get(gp.id());
                        PlayerView v = new PlayerView();
                        v.uuid = gp.id();
                        v.name = gp.name() == null ? "" : gp.name();
                        v.online = true;
                        v.voiceId = p == null ? "" : p.voiceId;
                        v.enabled = p == null || p.enabled;
                        v.volume = p == null ? 1.0D : p.clampedVolume();
                        out.put(v.uuid, v);
                    }
                }
            }
            if (server != null) {
                for (PlayerProfile p : server.players.values()) {
                    PlayerView v = out.get(p.playerId);
                    if (v == null) {
                        v = new PlayerView();
                        v.uuid = p.playerId;
                        v.name = p.lastName;
                        v.online = false;
                        out.put(p.playerId, v);
                    }
                    v.voiceId = p.voiceId;
                    v.enabled = p.enabled;
                    v.volume = p.clampedVolume();
                }
            }
        }
        return new ArrayList<PlayerView>(out.values());
    }

    public synchronized String serverKey() {
        return serverKey;
    }

    public synchronized String serverDisplayName() {
        return serverDisplay;
    }

    public ProfileStore store() {
        return store;
    }

    public synchronized ServerProfile snapshot() {
        return server == null ? null : ServerProfile.fromMap(server.toMap());
    }

    /** Reloads the active server profile from disk (used after importing its ZIP bundle). */
    public synchronized void reloadActive() {
        if (store == null || serverKey == null || serverKey.isEmpty()) {
            return;
        }
        try {
            ServerProfile loaded = store.load(serverKey);
            if (loaded != null) {
                server = loaded;
                dirty = false;
                LOGGER.info("ChatVoice server profile reloaded: {} ({} known players)", serverKey,
                        Integer.valueOf(server.players.size()));
            }
        } catch (IOException e) {
            LOGGER.error("ChatVoice: failed to reload server profile {}: {}", serverKey, e.toString());
        }
    }

    /** Removes references to a deleted custom voice from the active server profile. */
    public synchronized void clearVoiceReferences(String voiceId) {
        if (server == null || voiceId == null || voiceId.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (PlayerProfile p : server.players.values()) {
            if (voiceId.equals(p.voiceId)) {
                p.voiceId = "";
                changed = true;
            }
        }
        if (changed) {
            dirty = true;
            saveAsyncLocked();
        }
    }
}
