package dev.chatvoice.fabric.speech;

import java.util.UUID;

/** One queued chat utterance. */
public final class SpeechRequest {
    public final String playerName;
    public final UUID playerId;
    public final String text;
    public final String voiceId;
    public final String language;
    public final float volume;
    public final long enqueuedNanos;

    public SpeechRequest(String playerName, UUID playerId, String text, String voiceId, String language) {
        this(playerName, playerId, text, voiceId, language, 1.0f);
    }

    public SpeechRequest(String playerName, UUID playerId, String text, String voiceId, String language, float volume) {
        this.playerName = playerName == null ? "" : playerName;
        this.playerId = playerId;
        this.text = text;
        this.voiceId = voiceId;
        this.language = language;
        this.volume = Math.max(0.0f, Math.min(2.0f, volume));
        this.enqueuedNanos = System.nanoTime();
    }
}
