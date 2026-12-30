package dev.chatvoice.core.voice;

/** A full custom ICL profile: metadata plus ref.spk, ref.rvq and ref.txt contents. Java 8. */
public final class CustomVoiceProfile {
    public final CustomVoiceMeta meta;
    public final byte[] spk;
    public final byte[] rvq;
    public final String refText;

    public CustomVoiceProfile(CustomVoiceMeta meta, byte[] spk, byte[] rvq, String refText) {
        this.meta = meta;
        this.spk = spk;
        this.rvq = rvq;
        this.refText = refText;
    }
}
