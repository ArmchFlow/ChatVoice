package dev.chatvoice.core.protocol;

/** Version and framing constants shared by the Java 8 IPC client (protocol v1). */
public final class Protocol {
    private Protocol() {}

    public static final int VERSION = 1;
    public static final int PROTOCOL = 1;
    public static final int CONTROL_MAX_JSON = 1024 * 1024;
    public static final int AUDIO_HEADER_SIZE = 32;
    public static final int AUDIO_SAMPLE_RATE = 24000;
    public static final int AUDIO_CHANNELS = 1;
    public static final int AUDIO_FORMAT_F32LE = 1;
    public static final long HEARTBEAT_MS = 2000L;
    public static final byte[] AUDIO_MAGIC = new byte[] {'C', 'V', 'A', '1'};

    public static final String EVENT_SYNTHESIS_COMPLETED = "SYNTHESIS_COMPLETED";
    public static final String EVENT_SYNTHESIS_FAILED = "SYNTHESIS_FAILED";
    public static final String EVENT_SYNTHESIS_CANCELLED = "SYNTHESIS_CANCELLED";
    public static final String EVENT_SYNTHESIS_ACCEPTED = "SYNTHESIS_ACCEPTED";
    public static final String EVENT_EXTRACT_COMPLETE = "EXTRACT_VOICE_COMPLETE";
    public static final String EVENT_EXTRACT_FAILED = "EXTRACT_VOICE_FAILED";
}
