package dev.chatvoice.fabric.chat;

import com.mojang.authlib.GameProfile;
import dev.chatvoice.core.chat.ServerChatParser;
import dev.chatvoice.core.speech.ChatTextFilter;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.profile.PlayerProfileService;
import dev.chatvoice.fabric.speech.SpeechController;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Intercepts displayed player chat through Fabric's structured CHAT event and the GAME/overlay
 * events used by plugin servers. UUID comes from the sender profile, the online player list,
 * the local player, a cached online UUID or a deterministic offline-style fallback for
 * confidently parsed nicknames. Per-server profile resolves voice/mute/volume.
 */
public final class ChatInterceptor {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final long DEDUP_WINDOW_MS = 600L;
    private static final long DEBUG_LOG_MAX_BYTES = 512L * 1024L;
    private static final Object DEBUG_LOCK = new Object();
    private static final int MAX_KNOWN_CACHE = 500;
    private static long rejectWindowStart;
    private static int rejectWindowCount;

    private ChatInterceptor() {}

    public static void register(final SpeechController controller, final PlayerProfileService profiles,
                                final ChatVoiceConfig config) {
        final Map<String, Long> recent = new ConcurrentHashMap<String, Long>();
        final Map<String, String> knownCache = new ConcurrentHashMap<String, String>();
        final Map<String, UUID> uuidCache = new ConcurrentHashMap<String, UUID>();
        ClientReceiveMessageEvents.CHAT.register(new ClientReceiveMessageEvents.Chat() {
            @Override
            public void onReceiveChatMessage(Component message, PlayerChatMessage signedMessage, GameProfile sender,
                                             net.minecraft.network.chat.ChatType.Bound chatType,
                                             java.time.Instant receptionTimestamp) {
                try {
                    if (sender == null || sender.id() == null) {
                        String raw = message == null ? null : message.getString();
                        debugLog(config, "CHAT", raw, null, "rejected", "null_sender");
                        return;
                    }
                    UUID senderId = sender.id();
                    if (sender.name() != null && !sender.name().isEmpty()) {
                        rememberKnown(knownCache, uuidCache, sender.name(), sender.id());
                    }
                    Minecraft mc = Minecraft.getInstance();
                    boolean self = mc != null && mc.player != null && senderId.equals(mc.player.getUUID());
                    if (self && !config.speakSelf) {
                        return;
                    }
                    if (signedMessage != null && signedMessage.isFullyFiltered()) {
                        debugLog(config, "CHAT", message == null ? null : message.getString(), null, "rejected",
                                "filtered_by_server");
                        return;
                    }
                    String text = null;
                    if (signedMessage != null) {
                        text = signedMessage.signedContent();
                    }
                    if (text == null || text.trim().isEmpty()) {
                        text = message.getString();
                    }
                    if (text == null) {
                        return;
                    }
                    text = text.trim();
                    if (!ChatTextFilter.shouldSpeak(text, config.minChars, config.maxChars, config.blockedWords)) {
                        return;
                    }
                    PlayerProfileService.Resolved resolved = profiles.resolve(senderId, sender.name());
                    if (resolved == null || !resolved.enabled) {
                        return;
                    }
                    if (isDuplicate(recent, senderId.toString() + "|" + text)) {
                        return;
                    }
                    debugLog(config, "CHAT", message == null ? text : message.getString(), null, "accepted",
                            "sender=" + sender.name() + ", text=" + text + ", self=" + self);
                    controller.enqueuePlayerChat(sender.name(), senderId, text, resolved.voiceId, resolved.volume);
                } catch (Throwable t) {
                    LOGGER.warn("ChatVoice chat interception failed: {}", t.toString());
                }
            }
        });
        ClientReceiveMessageEvents.GAME.register(new ClientReceiveMessageEvents.Game() {
            @Override
            public void onReceiveGameMessage(Component message, boolean overlay) {
                String channel = overlay ? "GAME/overlay" : "GAME";
                String raw = null;
                try {
                    if (message == null) {
                        return;
                    }
                    raw = message.getString();
                    if (raw == null || raw.trim().isEmpty()) {
                        return;
                    }
                    Minecraft mc = Minecraft.getInstance();
                    if (mc == null || mc.player == null) {
                        return;
                    }
                    String selfName = selfName(mc);
                    List<String> known = collectKnown(mc, selfName, knownCache, uuidCache);
                    ServerChatParser.Parsed parsed = ServerChatParser.parse(raw, known, true);
                    if (parsed == null) {
                        debugLog(config, channel, raw, known, "rejected", "no_match");
                        return;
                    }
                    UUID senderId = null;
                    String displayName = parsed.name;
                    boolean self = selfName != null && selfName.equalsIgnoreCase(parsed.name);
                    boolean fallbackUuid = false;
                    if (self) {
                        senderId = mc.player.getUUID();
                        displayName = selfName;
                        if (!config.speakSelf) {
                            debugLog(config, channel, raw, known, "rejected", "self_disabled");
                            return;
                        }
                    } else if (mc.getConnection() != null) {
                        Collection<PlayerInfo> online = mc.getConnection().getOnlinePlayers();
                        if (online != null) {
                            for (PlayerInfo info : online) {
                                GameProfile gp = info.getProfile();
                                if (gp != null && gp.id() != null && gp.name() != null
                                        && gp.name().equalsIgnoreCase(parsed.name)) {
                                    senderId = gp.id();
                                    displayName = gp.name();
                                    break;
                                }
                            }
                        }
                    }
                    if (senderId == null) {
                        UUID cached = uuidCache.get(parsed.name.toLowerCase(Locale.ROOT));
                        if (cached != null) {
                            senderId = cached;
                        }
                    }
                    if (senderId == null) {
                        senderId = fallbackUuid(parsed.name);
                        fallbackUuid = true;
                    }
                    String text = parsed.text.trim();
                    if (!ChatTextFilter.shouldSpeak(text, config.minChars, config.maxChars, config.blockedWords)) {
                        debugLog(config, channel, raw, known, "rejected", "text_filter");
                        return;
                    }
                    PlayerProfileService.Resolved resolved = profiles.resolve(senderId, displayName);
                    if (resolved == null || !resolved.enabled) {
                        debugLog(config, channel, raw, known, "rejected", "profile_disabled");
                        return;
                    }
                    if (isDuplicate(recent, senderId.toString() + "|" + text)) {
                        debugLog(config, channel, raw, known, "rejected", "duplicate");
                        return;
                    }
                    String outcome = "name=" + displayName + ", text=" + text + ", known=" + parsed.known
                            + ", fallbackUuid=" + fallbackUuid + ", self=" + self;
                    debugLog(config, channel, raw, known, "accepted", outcome);
                    LOGGER.info("ChatVoice server chat parsed: {} ({} chars, self={}, known={}, fallbackUuid={})",
                            displayName, Integer.valueOf(text.length()), Boolean.valueOf(self),
                            Boolean.valueOf(parsed.known), Boolean.valueOf(fallbackUuid));
                    controller.enqueuePlayerChat(displayName, senderId, text, resolved.voiceId, resolved.volume);
                } catch (Throwable t) {
                    LOGGER.warn("ChatVoice game chat interception failed: {}", t.toString());
                    debugLog(config, channel, raw, null, "error", t.toString());
                }
            }
        });
    }

    private static boolean isDuplicate(Map<String, Long> recent, String key) {
        long now = System.currentTimeMillis();
        Long prev = recent.put(key, Long.valueOf(now));
        if (prev != null && now - prev.longValue() < DEDUP_WINDOW_MS) {
            return true;
        }
        if (recent.size() > 128) {
            for (Map.Entry<String, Long> e : recent.entrySet()) {
                if (now - e.getValue().longValue() > 5000L) {
                    recent.remove(e.getKey());
                }
            }
        }
        return false;
    }

    private static String selfName(Minecraft mc) {
        try {
            GameProfile gp = mc.player.getGameProfile();
            if (gp != null && gp.name() != null && !gp.name().isEmpty()) {
                return gp.name();
            }
        } catch (Throwable ignored) {
            // fallback below
        }
        return mc.player.getName().getString();
    }

    private static void rememberKnown(Map<String, String> knownCache, Map<String, UUID> uuidCache,
                                      String name, UUID id) {
        if (name == null || name.isEmpty()) {
            return;
        }
        String key = name.toLowerCase(Locale.ROOT);
        knownCache.put(key, name);
        if (id != null) {
            uuidCache.put(key, id);
        }
        if (knownCache.size() > MAX_KNOWN_CACHE) {
            int toDrop = Math.max(1, knownCache.size() - MAX_KNOWN_CACHE);
            for (String k : new ArrayList<String>(knownCache.keySet())) {
                if (toDrop-- <= 0) {
                    break;
                }
                knownCache.remove(k);
            }
        }
    }

    private static List<String> collectKnown(Minecraft mc, String selfName, Map<String, String> knownCache,
                                             Map<String, UUID> uuidCache) {
        List<String> names = new ArrayList<String>();
        if (selfName != null && !selfName.isEmpty()) {
            names.add(selfName);
            UUID selfId = mc.player == null ? null : mc.player.getUUID();
            rememberKnown(knownCache, uuidCache, selfName, selfId);
        }
        try {
            if (mc.getConnection() != null) {
                Collection<PlayerInfo> online = mc.getConnection().getOnlinePlayers();
                if (online != null) {
                    for (PlayerInfo info : online) {
                        GameProfile gp = info.getProfile();
                        if (gp != null && gp.name() != null && !gp.name().isEmpty()) {
                            boolean dup = false;
                            for (String n : names) {
                                if (n.equalsIgnoreCase(gp.name())) {
                                    dup = true;
                                    break;
                                }
                            }
                            if (!dup) {
                                names.add(gp.name());
                            }
                            rememberKnown(knownCache, uuidCache, gp.name(), gp.id());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // self/cache still available
        }
        for (String cached : knownCache.values()) {
            if (cached == null || cached.isEmpty()) {
                continue;
            }
            boolean dup = false;
            for (String n : names) {
                if (n.equalsIgnoreCase(cached)) {
                    dup = true;
                    break;
                }
            }
            if (!dup && names.size() < 80) {
                names.add(cached);
            }
        }
        return names;
    }

    private static UUID fallbackUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static void debugLog(ChatVoiceConfig config, String channel, String raw, Collection<String> known,
                                 String outcome, String reason) {
        if (config == null) {
            return;
        }
        if ("rejected".equals(outcome)) {
            long nowMs = System.currentTimeMillis();
            synchronized (DEBUG_LOCK) {
                if (nowMs - rejectWindowStart > 1000L) {
                    rejectWindowStart = nowMs;
                    rejectWindowCount = 0;
                }
                if (rejectWindowCount >= 20) {
                    return;
                }
                rejectWindowCount++;
            }
        }
        try {
            Path dir = config.logDir();
            if (dir == null) {
                return;
            }
            Files.createDirectories(dir);
            Path file = dir.resolve("chatvoice-chat-debug.log");
            StringBuilder knownText = new StringBuilder();
            if (known != null) {
                int i = 0;
                for (String n : known) {
                    if (i >= 24) {
                        knownText.append(",+").append(Math.max(0, known.size() - i));
                        break;
                    }
                    if (i > 0) {
                        knownText.append(',');
                    }
                    knownText.append(n == null ? "-" : n);
                    i++;
                }
            }
            String line = Instant.now() + " [" + channel + "] " + outcome + " reason=" + reason
                    + " known=[" + knownText + "] raw=\"" + clean(raw) + "\"\n";
            byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
            synchronized (DEBUG_LOCK) {
                if (Files.exists(file) && Files.size(file) + bytes.length > DEBUG_LOG_MAX_BYTES) {
                    Path old = dir.resolve("chatvoice-chat-debug.log.old");
                    try {
                        Files.move(file, old, StandardCopyOption.REPLACE_EXISTING);
                    } catch (Throwable ignored) {
                        Files.deleteIfExists(file);
                    }
                }
                Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Throwable ignored) {
            // diagnostics must never break chat handling
        }
    }

    private static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace("\r", "\\r").replace("\n", "\\n").replace("\"", "\\\"");
        return s.length() <= 400 ? s : s.substring(0, 400) + "...";
    }
}
