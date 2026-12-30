package dev.chatvoice.fabric.audio;

import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusException;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Lightweight audio conversion to 24 kHz mono PCM16 WAV for Voice Studio.
 * Uses Java Sound + bundled JLayer/MP3SPI, JOrbis (own Ogg Vorbis packet walker),
 * jFLAC and Concentus (Ogg Opus demux + decode); output is capped at 30 s.
 * No FFmpeg and no native dependencies.
 */
public final class AudioTranscoder {
    public static final int OUT_RATE = 24000;
    public static final int TRIM_SECONDS = 30;
    private static final String[] EXTENSIONS = new String[] {
            "wav", "aif", "aiff", "mp3", "ogg", "oga", "flac", "opus"
    };
    private static final long MAX_OUT_FRAMES = (long) OUT_RATE * TRIM_SECONDS;

    public static final class ConvertException extends Exception {
        public final String code;

        public ConvertException(String code, String message) {
            super(message);
            this.code = code == null || code.isEmpty() ? "CONVERSION_FAILED" : code;
        }
    }

    public static final class ConvertResult {
        public final boolean trimmed;
        public final long frames;
        public final double seconds;

        ConvertResult(boolean trimmed, long frames) {
            this.trimmed = trimmed;
            this.frames = frames;
            this.seconds = frames / (double) OUT_RATE;
        }
    }

    private AudioTranscoder() {}

    public static String[] supportedExtensions() {
        return EXTENSIONS.clone();
    }

    public static boolean isSupportedExtension(String fileName) {
        String ext = extension(fileName);
        for (String e : EXTENSIONS) {
            if (e.equals(ext)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isDirectWav(String fileName) {
        return "wav".equals(extension(fileName));
    }

    public static String supportedLabel() {
        return "WAV, AIFF, MP3, OGG Vorbis, FLAC, OGG Opus";
    }

    private static String extension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        int dot = fileName.lastIndexOf('.');
        if (dot <= slash || dot + 1 >= fileName.length()) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static ConvertResult convert(Path source, Path destination) throws ConvertException {
        if (source == null || destination == null) {
            throw new ConvertException("CONVERSION_FAILED", "Audio path is empty");
        }
        String ext = extension(source.getFileName() == null ? "" : source.getFileName().toString());
        boolean supported = false;
        for (String e : EXTENSIONS) {
            if (e.equals(ext)) {
                supported = true;
                break;
            }
        }
        if (!supported) {
            throw new ConvertException("UNSUPPORTED_FORMAT",
                    "Unsupported audio format ." + ext + ". Supported: " + supportedLabel());
        }
        try {
            Files.createDirectories(destination.getParent());
        } catch (IOException e) {
            throw new ConvertException("CONVERSION_FAILED", "Cannot create staging folder: " + e.getMessage());
        }
        Sink sink = null;
        try {
            sink = new Sink(destination);
            if ("opus".equals(ext) || (("ogg".equals(ext) || "oga".equals(ext)) && looksLikeOpus(source))) {
                decodeOpus(source, sink);
            } else if ("ogg".equals(ext) || "oga".equals(ext)) {
                decodeVorbis(source, sink);
            } else {
                decodeJavaSound(source, sink);
            }
            sink.finish();
            return new ConvertResult(sink.trimmed(), sink.frames());
        } catch (ConvertException e) {
            closeQuietly(sink);
            deleteQuietly(destination);
            throw e;
        } catch (Throwable t) {
            closeQuietly(sink);
            deleteQuietly(destination);
            String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            throw new ConvertException("CONVERSION_FAILED", "Audio conversion failed: " + msg);
        }
    }

    private static void decodeJavaSound(Path source, Sink sink) throws Exception {
        AudioInputStream original;
        try {
            original = AudioSystem.getAudioInputStream(source.toFile());
        } catch (UnsupportedAudioFileException e) {
            throw new ConvertException("CONVERSION_FAILED",
                    "No decoder for this audio file (supported: " + supportedLabel() + ")");
        } catch (IOException e) {
            throw new ConvertException("CONVERSION_FAILED", "Cannot read audio file: " + e.getMessage());
        }
        AudioInputStream pcm = original;
        try {
            AudioFormat base = original.getFormat();
            float rate = base.getSampleRate();
            int channels = base.getChannels();
            if (rate <= 0.0F || channels <= 0) {
                throw new ConvertException("CONVERSION_FAILED", "Audio stream has no valid sample rate or channels");
            }
            boolean already = AudioFormat.Encoding.PCM_SIGNED.equals(base.getEncoding())
                    && base.getSampleSizeInBits() == 16 && !base.isBigEndian();
            if (!already) {
                AudioFormat target = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels,
                        channels * 2, rate, false);
                try {
                    pcm = AudioSystem.getAudioInputStream(target, original);
                } catch (IllegalArgumentException e) {
                    throw new ConvertException("CONVERSION_FAILED",
                            "Unsupported PCM conversion (" + base.getEncoding() + ", " + rate + " Hz, "
                                    + channels + " ch)");
                }
            }
            decodePcmStream(pcm, rate, channels, sink);
        } finally {
            if (pcm != original) {
                closeQuietly(pcm);
            }
            closeQuietly(original);
        }
    }

    private static void decodePcmStream(AudioInputStream pcm, float rate, int channels, Sink sink)
            throws IOException, ConvertException {
        int frameSize = Math.max(2, channels * 2);
        Resampler resampler = new Resampler(rate, sink);
        byte[] buf = new byte[frameSize * 2048 + frameSize];
        int carry = 0;
        boolean eof = false;
        while (!eof && !sink.trimmed()) {
            int n = pcm.read(buf, carry, buf.length - carry);
            if (n < 0) {
                eof = true;
            } else if (n == 0) {
                continue;
            } else {
                carry += n;
            }
            int frames = carry / frameSize;
            if (frames > 0) {
                float[] mono = new float[frames];
                for (int f = 0; f < frames; f++) {
                    int off = f * frameSize;
                    float sum = 0.0F;
                    for (int c = 0; c < channels; c++) {
                        int lo = buf[off + c * 2] & 0xFF;
                        int hi = buf[off + c * 2 + 1];
                        short s = (short) ((hi << 8) | lo);
                        sum += s / 32768.0F;
                    }
                    mono[f] = sum / channels;
                }
                resampler.push(mono);
                if (sink.trimmed()) {
                    break;
                }
                int used = frames * frameSize;
                int left = carry - used;
                if (left > 0) {
                    System.arraycopy(buf, used, buf, 0, left);
                }
                carry = left;
            }
        }
        resampler.finish();
    }

    // ---------------------------------------------------------------- Ogg Vorbis (JOrbis)

    private static void decodeVorbis(Path source, Sink sink) throws ConvertException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(source), 65536)) {
            SyncState oy = new SyncState();
            StreamState os = new StreamState();
            Page og = new Page();
            Packet op = new Packet();
            Info vi = new Info();
            Comment vc = new Comment();
            DspState vd = new DspState();
            Block vb = new Block(vd);
            oy.init();
            try {
                int index = oy.buffer(4096);
                int bytes = in.read(oy.data, index, 4096);
                if (bytes <= 0) {
                    throw new ConvertException("CONVERSION_FAILED", "Ogg Vorbis file is empty");
                }
                oy.wrote(bytes);
                if (oy.pageout(og) != 1) {
                    throw new ConvertException("CONVERSION_FAILED", "Invalid Ogg Vorbis stream");
                }
                os.init(og.serialno());
                vi.init();
                vc.init();
                if (os.pagein(og) < 0 || os.packetout(op) != 1 || vi.synthesis_headerin(vc, op) < 0) {
                    throw new ConvertException("CONVERSION_FAILED", "Invalid Ogg Vorbis headers");
                }
                int headers = 0;
                while (headers < 2) {
                    int result = oy.pageout(og);
                    if (result == 0) {
                        index = oy.buffer(4096);
                        bytes = in.read(oy.data, index, 4096);
                        if (bytes <= 0) {
                            throw new ConvertException("CONVERSION_FAILED", "Truncated Ogg Vorbis headers");
                        }
                        oy.wrote(bytes);
                        continue;
                    }
                    if (result == -1) {
                        continue;
                    }
                    os.pagein(og);
                    while (headers < 2) {
                        int pr = os.packetout(op);
                        if (pr == 0) {
                            break;
                        }
                        if (pr == -1 || vi.synthesis_headerin(vc, op) < 0) {
                            throw new ConvertException("CONVERSION_FAILED", "Corrupt Ogg Vorbis headers");
                        }
                        headers++;
                    }
                }
                int channels = vi.channels;
                int rate = vi.rate;
                if (channels < 1 || channels > 2 || rate <= 0) {
                    throw new ConvertException("CONVERSION_FAILED", "Unsupported Ogg Vorbis channel layout");
                }
                vd.synthesis_init(vi);
                vb.init(vd);
                Resampler resampler = new Resampler((float) rate, sink);
                float[][][] pcmHolder = new float[1][][];
                int[] pcmIndex = new int[channels];
                int convSize = Math.max(1, 4096 / channels);
                boolean done = false;
                while (!done && !sink.trimmed()) {
                    int result = oy.pageout(og);
                    if (result == 0) {
                        index = oy.buffer(4096);
                        bytes = in.read(oy.data, index, 4096);
                        if (bytes <= 0) {
                            break;
                        }
                        oy.wrote(bytes);
                        continue;
                    }
                    if (result == -1) {
                        continue;
                    }
                    os.pagein(og);
                    for (;;) {
                        int pr = os.packetout(op);
                        if (pr == 0) {
                            break;
                        }
                        if (pr == -1) {
                            continue;
                        }
                        if (vb.synthesis(op) == 0) {
                            vd.synthesis_blockin(vb);
                        }
                        int samples;
                        while ((samples = vd.synthesis_pcmout(pcmHolder, pcmIndex)) > 0) {
                            float[][] pcm = pcmHolder[0];
                            int bout = Math.min(samples, convSize);
                            float[] mono = new float[bout];
                            for (int c = 0; c < channels; c++) {
                                float[] ch = pcm[c];
                                int base = pcmIndex[c];
                                for (int j = 0; j < bout; j++) {
                                    mono[j] += ch[base + j] / channels;
                                }
                            }
                            resampler.push(mono);
                            vd.synthesis_read(bout);
                            if (sink.trimmed()) {
                                done = true;
                                break;
                            }
                        }
                        if (done) {
                            break;
                        }
                    }
                    if (og.eos() != 0) {
                        break;
                    }
                }
                resampler.finish();
                if (sink.frames() == 0 && !sink.trimmed()) {
                    throw new ConvertException("CONVERSION_FAILED", "Ogg Vorbis stream contains no audio");
                }
            } finally {
                oy.clear();
            }
        } catch (ConvertException e) {
            throw e;
        } catch (Throwable t) {
            throw new ConvertException("CONVERSION_FAILED", "Ogg Vorbis decode failed: " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------- Opus / Ogg

    private static boolean looksLikeOpus(Path source) {
        byte[] head = new byte[8192];
        int n;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(source))) {
            n = in.read(head);
        } catch (IOException e) {
            return false;
        }
        if (n < 8) {
            return false;
        }
        byte[] magic = "OpusHead".getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + magic.length <= n; i++) {
            for (int j = 0; j < magic.length; j++) {
                if (head[i + j] != magic[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static void decodeOpus(Path source, Sink sink) throws Exception {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(source), 65536)) {
            byte[] header = new byte[27];
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            long serial = -1L;
            boolean foundSerial = false;
            OpusDecoder decoder = null;
            Resampler resampler = null;
            int channels = 0;
            int preSkip = 0;
            long decodedFrames = 0L;
            long outputFrames = 0L;
            boolean sawAudio = false;
            pages:
            for (;;) {
                if (!readFully(in, header, 0, 27)) {
                    break;
                }
                if (header[0] != 'O' || header[1] != 'g' || header[2] != 'g' || header[3] != 'S') {
                    throw new ConvertException("CONVERSION_FAILED", "Invalid Ogg Opus stream (bad page magic)");
                }
                long pageSerial = le32(header, 14) & 0xFFFFFFFFL;
                int segCount = header[26] & 0xFF;
                byte[] lacing = new byte[segCount];
                if (!readFully(in, lacing, 0, segCount)) {
                    break;
                }
                int payloadSize = 0;
                for (int i = 0; i < segCount; i++) {
                    payloadSize += lacing[i] & 0xFF;
                }
                byte[] payload = new byte[payloadSize];
                if (payloadSize > 0 && !readFully(in, payload, 0, payloadSize)) {
                    break;
                }
                if (!foundSerial) {
                    if (startsWith(payload, payloadSize, "OpusHead")) {
                        serial = pageSerial;
                        foundSerial = true;
                    } else {
                        continue;
                    }
                }
                if (pageSerial != serial) {
                    continue;
                }
                int off = 0;
                for (int i = 0; i < segCount; i++) {
                    int seg = lacing[i] & 0xFF;
                    packet.write(payload, off, seg);
                    off += seg;
                    if (seg < 255) {
                        byte[] pkt = packet.toByteArray();
                        packet.reset();
                        if (startsWith(pkt, pkt.length, "OpusHead")) {
                            if (pkt.length < 19 || pkt[8] != 1) {
                                throw new ConvertException("CONVERSION_FAILED", "Unsupported Ogg Opus header");
                            }
                            channels = pkt[9] & 0xFF;
                            preSkip = u16le(pkt, 10);
                            int mapping = pkt[18] & 0xFF;
                            if (channels < 1 || channels > 2 || mapping > 1) {
                                throw new ConvertException("CONVERSION_FAILED",
                                        "Only mono/stereo Ogg Opus is supported");
                            }
                            try {
                                decoder = new OpusDecoder(48000, channels);
                            } catch (OpusException e) {
                                throw new ConvertException("CONVERSION_FAILED", "Opus init failed: " + e.getMessage());
                            }
                            resampler = new Resampler(48000.0F, sink);
                        } else if (startsWith(pkt, pkt.length, "OpusTags")) {
                            // metadata packet
                        } else if (decoder != null && pkt.length > 0) {
                            if (sink.full()) {
                                sink.markTrimmed();
                                break pages;
                            }
                            short[] pcm = new short[5760 * channels];
                            int samples;
                            try {
                                samples = decoder.decode(pkt, 0, pkt.length, pcm, 0, 5760, false);
                            } catch (OpusException e) {
                                throw new ConvertException("CONVERSION_FAILED", "Opus packet decode failed: "
                                        + e.getMessage());
                            }
                            if (samples < 0) {
                                throw new ConvertException("CONVERSION_FAILED", "Opus packet decode failed");
                            }
                            float[] mono = new float[samples];
                            for (int f = 0; f < samples; f++) {
                                long global = decodedFrames + f;
                                if (global < preSkip) {
                                    mono[f] = 0.0F;
                                } else {
                                    float sum = 0.0F;
                                    for (int c = 0; c < channels; c++) {
                                        sum += pcm[f * channels + c] / 32768.0F;
                                    }
                                    mono[f] = sum / channels;
                                }
                            }
                            decodedFrames += samples;
                            int start = 0;
                            if (decodedFrames - samples < preSkip) {
                                long skip = preSkip - (decodedFrames - samples);
                                start = (int) Math.min(samples, skip);
                            }
                            if (start < samples) {
                                float[] actual = new float[samples - start];
                                System.arraycopy(mono, start, actual, 0, actual.length);
                                resampler.push(actual);
                                outputFrames += actual.length;
                                sawAudio = true;
                                if (sink.trimmed()) {
                                    break pages;
                                }
                            }
                        }
                    }
                }
            }
            if (!foundSerial || decoder == null) {
                throw new ConvertException("CONVERSION_FAILED", "No Ogg Opus stream found");
            }
            if (!sawAudio) {
                throw new ConvertException("CONVERSION_FAILED", "Ogg Opus stream contains no audio packets");
            }
            resampler.finish();
        }
    }

    private static boolean readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(buf, off + got, len - got);
            if (n < 0) {
                return got > 0 && len == 0;
            }
            got += n;
        }
        return true;
    }

    private static boolean startsWith(byte[] data, int len, String magic) {
        byte[] m = magic.getBytes(StandardCharsets.US_ASCII);
        if (data.length < m.length || len < m.length) {
            return false;
        }
        for (int i = 0; i < m.length; i++) {
            if (data[i] != m[i]) {
                return false;
            }
        }
        return true;
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    // ---------------------------------------------------------------- output

    private static final class Resampler {
        private final Sink sink;
        private final int integerRatio;
        private final double ratio;
        private long base;
        private double nextPos;
        private float prev;
        private boolean hasPrev;
        private boolean finished;
        private double sum;
        private int count;

        Resampler(float srcRate, Sink sink) {
            this.sink = sink;
            double r = srcRate / (double) OUT_RATE;
            if (r <= 0.0) {
                r = 1.0;
            }
            this.ratio = r;
            int ir = (int) Math.round(r);
            this.integerRatio = (ir >= 1 && Math.abs(r - ir) < 1e-6) ? ir : 0;
        }

        void push(float[] mono) throws ConvertException {
            if (finished || mono.length == 0) {
                return;
            }
            if (sink.full()) {
                sink.markTrimmed();
                return;
            }
            if (integerRatio > 0) {
                for (int i = 0; i < mono.length; i++) {
                    if (sink.full()) {
                        sink.markTrimmed();
                        return;
                    }
                    sum += mono[i];
                    count++;
                    if (count == integerRatio) {
                        boolean ok = sink.writeMono(sum / count);
                        sum = 0.0;
                        count = 0;
                        if (!ok) {
                            return;
                        }
                    }
                }
                return;
            }
            long end = base + mono.length;
            for (;;) {
                if (sink.full()) {
                    sink.markTrimmed();
                    return;
                }
                long i0 = (long) Math.floor(nextPos);
                double frac = nextPos - i0;
                if (i0 > end - 1) {
                    break;
                }
                if (i0 >= end - 1 && frac > 0.0) {
                    break;
                }
                float s0;
                float s1;
                if (i0 >= base) {
                    s0 = mono[(int) (i0 - base)];
                } else if (i0 == base - 1 && hasPrev) {
                    s0 = prev;
                } else {
                    break;
                }
                long i1 = i0 + 1;
                if (i1 >= base && i1 < end) {
                    s1 = mono[(int) (i1 - base)];
                } else if (i1 == base - 1 && hasPrev) {
                    s1 = prev;
                } else {
                    break;
                }
                if (!sink.writeMono(s0 + (s1 - s0) * frac)) {
                    return;
                }
                nextPos += ratio;
            }
            prev = mono[mono.length - 1];
            hasPrev = true;
            base = end;
        }

        void finish() throws ConvertException {
            if (finished) {
                return;
            }
            finished = true;
            if (integerRatio > 0 || sink.trimmed()) {
                return;
            }
            while (hasPrev) {
                if (sink.full()) {
                    sink.markTrimmed();
                    break;
                }
                long i0 = (long) Math.floor(nextPos);
                if (i0 < base - 1) {
                    break;
                }
                if (i0 > base - 1) {
                    break;
                }
                if (!sink.writeMono(prev)) {
                    break;
                }
                nextPos += ratio;
            }
        }
    }

    private static final class Sink implements AutoCloseable {
        private final Path file;
        private final OutputStream out;
        private final byte[] sample = new byte[2];
        private long frames;
        private boolean trimmed;

        Sink(Path file) throws IOException {
            this.file = file;
            this.out = new BufferedOutputStream(new FileOutputStream(file.toFile()), 65536);
            byte[] zero = new byte[44];
            out.write(zero);
        }

        long frames() {
            return frames;
        }

        boolean full() {
            return frames >= MAX_OUT_FRAMES;
        }

        boolean trimmed() {
            return trimmed;
        }

        void markTrimmed() {
            trimmed = true;
        }

        @Override
        public void close() throws IOException {
            out.close();
        }

        boolean writeMono(double sampleValue) throws ConvertException {
            if (full()) {
                trimmed = true;
                return false;
            }
            double clamped = sampleValue;
            if (clamped > 1.0) {
                clamped = 1.0;
            } else if (clamped < -1.0) {
                clamped = -1.0;
            }
            int s = (int) Math.round(clamped * 32767.0);
            if (s > 32767) {
                s = 32767;
            } else if (s < -32768) {
                s = -32768;
            }
            sample[0] = (byte) (s & 0xFF);
            sample[1] = (byte) ((s >> 8) & 0xFF);
            try {
                out.write(sample, 0, 2);
            } catch (IOException e) {
                throw new ConvertException("CONVERSION_FAILED", "Cannot write converted audio: " + e.getMessage());
            }
            frames++;
            return true;
        }

        void finish() throws IOException {
            out.flush();
            out.close();
            long dataBytes = frames * 2L;
            long riffSize = 36L + dataBytes;
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
                raf.seek(0L);
                raf.write(new byte[] {'R', 'I', 'F', 'F'});
                writeLe32(raf, (int) riffSize);
                raf.write(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
                writeLe32(raf, 16);
                writeLe16(raf, 1);
                writeLe16(raf, 1);
                writeLe32(raf, OUT_RATE);
                writeLe32(raf, OUT_RATE * 2);
                writeLe16(raf, 2);
                writeLe16(raf, 16);
                raf.write(new byte[] {'d', 'a', 't', 'a'});
                writeLe32(raf, (int) dataBytes);
            }
        }

        private static void writeLe16(RandomAccessFile raf, int v) throws IOException {
            raf.write(v & 0xFF);
            raf.write((v >> 8) & 0xFF);
        }

        private static void writeLe32(RandomAccessFile raf, int v) throws IOException {
            raf.write(v & 0xFF);
            raf.write((v >> 8) & 0xFF);
            raf.write((v >> 16) & 0xFF);
            raf.write((v >> 24) & 0xFF);
        }
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            if (p != null) {
                Files.deleteIfExists(p);
            }
        } catch (Throwable ignored) {
            // ignore
        }
    }
}
