package dev.chatvoice.fabric.audio;

import net.minecraft.resources.Identifier;

import java.util.concurrent.ConcurrentHashMap;

/** Maps synthetic chatvoice:stream/<n> identifiers to streams for SoundBufferLibrary. */
public final class ChatVoiceStreamRegistry {
    private static final ConcurrentHashMap<String, ChatVoiceAudioStream> STREAMS =
            new ConcurrentHashMap<String, ChatVoiceAudioStream>();

    private ChatVoiceStreamRegistry() {}

    public static void put(Identifier id, ChatVoiceAudioStream stream) {
        STREAMS.put(id.toString(), stream);
    }

    public static ChatVoiceAudioStream take(Identifier id) {
        return STREAMS.remove(id.toString());
    }

    public static void remove(Identifier id) {
        STREAMS.remove(id.toString());
    }

    public static boolean isChatVoiceStream(Identifier id) {
        return id != null && "chatvoice".equals(id.getNamespace()) && id.getPath().startsWith("stream/");
    }
}
