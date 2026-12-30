package dev.chatvoice.fabric.audio;

import net.minecraft.client.sounds.AudioStream;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Minecraft AudioStream for one ChatVoice utterance: Float32 24 kHz mono from
 * the native Host is converted to S16LE and queued as bounded byte chunks.
 * read() is called on Minecraft's single sound-engine thread and therefore
 * never blocks: it returns buffered bytes, null at EOF, or null on underrun.
 */
public final class ChatVoiceAudioStream implements AudioStream {
    public static final float SAMPLE_RATE = 24000.0f;
    private static final int MAX_QUEUED_BYTES = 16 * 1024 * 1024;
    private volatile float gain = 1.0f;

    public ChatVoiceAudioStream() {}

    /**
     * Stream with the digital gain already applied to the first converted chunk.
     * Gain must be known before {@link #offerFloat32Le} converts the floats to S16
     * (buffered synthesis offers every frame before playback starts).
     */
    public ChatVoiceAudioStream(float initialGain) {
        setGain(initialGain);
    }

    private final Object lock = new Object();
    private final AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
    private final Deque<byte[]> chunks = new ArrayDeque<byte[]>();
    private int firstOffset;
    private long queuedBytes;
    private boolean eof;
    private boolean eofDelivered;
    private boolean closed;
    private long underruns;

    /** Digital gain applied before S16 conversion (0..2 typical; values above 1 boost loudness). */
    public void setGain(float gain) {
        this.gain = Math.max(0.0f, Math.min(4.0f, gain));
    }

    public float gain() {
        return gain;
    }

    /** Converts nSamples float32 little-endian samples to S16LE (with gain + hard limiter) and appends them. */
    public boolean offerFloat32Le(byte[] data, int nSamples) {
        if (nSamples <= 0) {
            return true;
        }
        if (data.length < nSamples * 4) {
            return false;
        }
        FloatBufferView in = new FloatBufferView(data, nSamples);
        byte[] s16 = new byte[nSamples * 2];
        for (int i = 0; i < nSamples; i++) {
            float f = in.get(i);
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                f = 0.0f;
            }
            f *= gain;
            if (f > 1.0f) {
                f = 1.0f;
            } else if (f < -1.0f) {
                f = -1.0f;
            }
            int v = Math.round(f * 32767.0f);
            if (v > 32767) {
                v = 32767;
            } else if (v < -32768) {
                v = -32768;
            }
            s16[i * 2] = (byte) (v & 0xFF);
            s16[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        synchronized (lock) {
            if (closed) {
                return false;
            }
            if (queuedBytes + s16.length > MAX_QUEUED_BYTES) {
                return false;
            }
            chunks.addLast(s16);
            queuedBytes += s16.length;
            return true;
        }
    }

    private static final class FloatBufferView {
        private final ByteBuffer buf;

        FloatBufferView(byte[] data, int nSamples) {
            this.buf = ByteBuffer.wrap(data, 0, nSamples * 4).order(ByteOrder.LITTLE_ENDIAN);
        }

        float get(int index) {
            return buf.getFloat(index * 4);
        }
    }

    public void markEof() {
        synchronized (lock) {
            eof = true;
        }
    }

    public long queuedBytes() {
        synchronized (lock) {
            return queuedBytes;
        }
    }

    public long underruns() {
        synchronized (lock) {
            return underruns;
        }
    }

    public boolean isEofDelivered() {
        synchronized (lock) {
            return eofDelivered;
        }
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public ByteBuffer read(int byteSize) throws IOException {
        synchronized (lock) {
            if (closed) {
                return null;
            }
            if (queuedBytes == 0L) {
                if (eof) {
                    eofDelivered = true;
                    return null;
                }
                underruns++;
                return null;
            }
            int toRead = (int) Math.min((long) byteSize, queuedBytes);
            if ((toRead & 1) != 0) {
                toRead--;
            }
            if (toRead <= 0) {
                return null;
            }
            ByteBuffer out = ByteBuffer.allocateDirect(toRead);
            int copied = 0;
            while (copied < toRead) {
                byte[] head = chunks.peekFirst();
                if (head == null) {
                    break;
                }
                int available = head.length - firstOffset;
                int take = Math.min(available, toRead - copied);
                out.put(head, firstOffset, take);
                copied += take;
                firstOffset += take;
                queuedBytes -= take;
                if (firstOffset >= head.length) {
                    chunks.removeFirst();
                    firstOffset = 0;
                }
            }
            out.flip();
            return out;
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (lock) {
            closed = true;
            chunks.clear();
            queuedBytes = 0L;
            firstOffset = 0;
        }
    }
}
