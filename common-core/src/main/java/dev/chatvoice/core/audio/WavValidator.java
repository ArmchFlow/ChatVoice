package dev.chatvoice.core.audio;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Dependency-free WAV validation matching the native Host rules (PCM16/PCM24/float32,
 * mono/stereo, 8..192 kHz). Runs locally without Host so Voice Studio validation works
 * before the speech engine is started. Java 8.
 */
public final class WavValidator {
    public static final long MAX_FILE_BYTES = 200L * 1024L * 1024L;

    public static final class Issue {
        public final String code;
        public final String severity;
        public final String message;

        Issue(String code, String severity, String message) {
            this.code = code;
            this.severity = severity;
            this.message = message;
        }
    }

    public static final class Result {
        public boolean ok;
        public String code = "";
        public String message = "";
        public String sourceFormat = "";
        public int sourceSampleRate;
        public int sourceChannels;
        public int sourceBits;
        public double durationSeconds;
        public double sourceDurationSeconds;
        public double peak;
        public double rms;
        public double silenceRatio;
        public double clippingRatio;
        public double activeRatio;
        public double dcOffset;
        public boolean finite = true;
        public final List<Issue> issues = new ArrayList<Issue>();
    }

    private WavValidator() {}

    public static Result validate(Path path) {
        Result r = new Result();
        if (path == null) {
            return fail(r, "INVALID_PATH", "Audio path is empty.");
        }
        if (!Files.exists(path)) {
            return fail(r, "FILE_NOT_FOUND", "Cannot access the audio file.");
        }
        if (Files.isDirectory(path)) {
            return fail(r, "FILE_NOT_FOUND", "Audio path points to a directory.");
        }
        long fileSize;
        try {
            fileSize = Files.size(path);
        } catch (IOException e) {
            return fail(r, "READ_FAILED", "Cannot read the audio file.");
        }
        if (fileSize <= 0L || fileSize > MAX_FILE_BYTES) {
            return fail(r, "FILE_TOO_LARGE", "Audio file is empty or larger than the 200 MB limit.");
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(path.toFile(), "r");
            byte[] riff = new byte[12];
            if (raf.read(riff) != 12 || !tag(riff, 0, "RIFF") || !tag(riff, 8, "WAVE")) {
                return fail(r, "UNSUPPORTED_AUDIO_FORMAT",
                        "Only RIFF/WAVE PCM16, PCM24 or float32 files are supported by this version.");
            }
            boolean haveFmt = false;
            boolean haveData = false;
            int formatTag = 0;
            int channels = 0;
            int bits = 0;
            int sampleRate = 0;
            long dataOffset = 0L;
            long dataBytes = 0L;
            long pos = 12L;
            while (pos + 8L <= fileSize) {
                raf.seek(pos);
                byte[] ch = new byte[8];
                if (raf.read(ch) != 8) {
                    break;
                }
                long chunkSize = u32(ch, 4);
                long chunkStart = pos + 8L;
                long avail = Math.max(0L, fileSize - chunkStart);
                long actual = Math.min(chunkSize, avail);
                if (tag(ch, 0, "fmt ")) {
                    int toRead = (int) Math.min(actual, 64L);
                    if (actual < 16L || toRead < 16) {
                        return fail(r, "INVALID_WAV", "WAV fmt chunk is truncated.");
                    }
                    byte[] fmt = new byte[toRead];
                    raf.seek(chunkStart);
                    if (raf.read(fmt) != toRead) {
                        return fail(r, "INVALID_WAV", "WAV fmt chunk is truncated.");
                    }
                    formatTag = u16(fmt, 0);
                    channels = u16(fmt, 2);
                    sampleRate = (int) u32(fmt, 4);
                    bits = u16(fmt, 14);
                    if (formatTag == 0xFFFE && toRead >= 40 && chunkSize >= 40L) {
                        int sub = u16(fmt, 24);
                        if (sub == 1 || sub == 3) {
                            formatTag = sub;
                        }
                    }
                    haveFmt = true;
                } else if (tag(ch, 0, "data")) {
                    dataOffset = chunkStart;
                    dataBytes = actual;
                    haveData = true;
                    break;
                }
                long next = chunkStart + chunkSize + (chunkSize & 1L);
                if (next <= pos) {
                    break;
                }
                pos = next;
            }
            if (!haveFmt || !haveData) {
                return fail(r, "INVALID_WAV", "WAV file has no fmt or data chunk.");
            }
            if (channels != 1 && channels != 2) {
                return fail(r, "UNSUPPORTED_AUDIO_FORMAT", "Only mono or stereo WAV files are supported.");
            }
            if (sampleRate < 8000 || sampleRate > 192000) {
                return fail(r, "UNSUPPORTED_AUDIO_FORMAT", "Unsupported WAV sample rate.");
            }
            String formatName;
            if (formatTag == 1 && bits == 16) {
                formatName = "PCM16";
            } else if (formatTag == 1 && bits == 24) {
                formatName = "PCM24";
            } else if (formatTag == 3 && bits == 32) {
                formatName = "F32";
            } else {
                return fail(r, "UNSUPPORTED_AUDIO_FORMAT",
                        "Unsupported WAV encoding: use PCM16, PCM24 or float32.");
            }
            int bytesPerSample = bits / 8;
            int frameBytes = channels * bytesPerSample;
            long frames = frameBytes > 0 ? dataBytes / (long) frameBytes : 0L;
            r.sourceFormat = "WAV " + formatName;
            r.sourceSampleRate = sampleRate;
            r.sourceChannels = channels;
            r.sourceBits = bits;
            r.sourceDurationSeconds = sampleRate > 0 ? (double) frames / (double) sampleRate : 0.0D;
            if (frames <= 0L) {
                return fail(r, "EMPTY_AUDIO", "The WAV file contains no audio frames.");
            }
            return analyze(raf, r, dataOffset, frames, frameBytes, channels, formatTag, bits, sampleRate);
        } catch (IOException e) {
            return fail(r, "READ_FAILED", "Cannot read the audio file.");
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
    }

    private static Result analyze(RandomAccessFile raf, Result r, long dataOffset, long frames, int frameBytes,
                                  int channels, int formatTag, int bits, int sampleRate) throws IOException {
        raf.seek(dataOffset);
        int samplesPerBuffer = 4096;
        byte[] buf = new byte[samplesPerBuffer * frameBytes];
        long leftFrames = frames;
        double sum = 0.0D;
        double sumSq = 0.0D;
        double peak = 0.0D;
        long clipped = 0L;
        long nonFinite = 0L;
        long n = 0L;
        int frameLen = Math.max(1, sampleRate / 50);
        int frameCount = 0;
        int framePos = 0;
        double frameSq = 0.0D;
        int silentFrames = 0;
        int activeFrames = 0;
        int bytesPerSample = bits / 8;
        while (leftFrames > 0L) {
            int take = (int) Math.min(leftFrames, (long) samplesPerBuffer);
            int needBytes = take * frameBytes;
            int got = raf.read(buf, 0, needBytes);
            if (got < needBytes) {
                return fail(r, "DECODE_FAILED", "Failed to decode the WAV file.");
            }
            for (int i = 0; i < take; i++) {
                int base = i * frameBytes;
                float mono;
                if (formatTag == 3) {
                    float l = Float.intBitsToFloat((int) u32(buf, base));
                    if (channels == 2) {
                        float rr = Float.intBitsToFloat((int) u32(buf, base + 4));
                        mono = (l + rr) * 0.5F;
                    } else {
                        mono = l;
                    }
                } else if (bits == 16) {
                    double l = s16(buf, base) / 32768.0D;
                    if (channels == 2) {
                        double rr = s16(buf, base + 2) / 32768.0D;
                        mono = (float) ((l + rr) * 0.5D);
                    } else {
                        mono = (float) l;
                    }
                } else {
                    double l = s24(buf, base) / 8388608.0D;
                    if (channels == 2) {
                        double rr = s24(buf, base + 3) / 8388608.0D;
                        mono = (float) ((l + rr) * 0.5D);
                    } else {
                        mono = (float) l;
                    }
                }
                if (Float.isNaN(mono) || Float.isInfinite(mono)) {
                    nonFinite++;
                    continue;
                }
                double x = mono;
                sum += x;
                sumSq += x * x;
                double a = Math.abs(x);
                if (a > peak) {
                    peak = a;
                }
                if (a >= 0.999D) {
                    clipped++;
                }
                n++;
                frameSq += x * x;
                framePos++;
                if (framePos >= frameLen) {
                    double frms = Math.sqrt(frameSq / (double) framePos);
                    frameCount++;
                    if (frms < 0.0015D) {
                        silentFrames++;
                    }
                    if (frms >= 0.006D) {
                        activeFrames++;
                    }
                    framePos = 0;
                    frameSq = 0.0D;
                }
            }
            leftFrames -= take;
        }
        if (framePos > 0) {
            double frms = Math.sqrt(frameSq / (double) framePos);
            frameCount++;
            if (frms < 0.0015D) {
                silentFrames++;
            }
            if (frms >= 0.006D) {
                activeFrames++;
            }
        }
        r.sourceDurationSeconds = (double) frames / (double) sampleRate;
        r.durationSeconds = n > 0L ? (double) n / (double) sampleRate : 0.0D;
        if (nonFinite > 0L) {
            r.finite = false;
            return fail(r, "INVALID_AUDIO", "The audio contains non-finite samples.");
        }
        if (n <= 0L) {
            return fail(r, "EMPTY_AUDIO", "The audio contains no samples.");
        }
        double mean = sum / (double) n;
        r.peak = peak;
        r.rms = Math.sqrt(sumSq / (double) n);
        r.dcOffset = mean;
        r.clippingRatio = (double) clipped / (double) n;
        r.silenceRatio = frameCount > 0 ? (double) silentFrames / (double) frameCount : 0.0D;
        r.activeRatio = frameCount > 0 ? (double) activeFrames / (double) frameCount : 0.0D;

        if (r.durationSeconds < 2.0D) {
            add(r, "TOO_SHORT", "error", String.format(Locale.ROOT,
                    "Recording is too short (%.2f s). Use about 20 s (10-30 s) of clean speech without music, echo or background noise.",
                    r.durationSeconds));
        } else if (r.durationSeconds < 10.0D) {
            add(r, "SHORT", "warning", String.format(Locale.ROOT,
                    "Recording is short (%.2f s); about 20 s (10-30 s) gives better speaker detail.",
                    r.durationSeconds));
        }
        if (r.durationSeconds > 60.0D) {
            add(r, "TOO_LONG", "warning",
                    "Recording is longer than 60 s; it will be trimmed to 30 s.");
        } else if (r.durationSeconds > 30.0D) {
            add(r, "LONG", "warning", "Recording is longer than 30 s; it will be trimmed to 30 s.");
        }
        if (r.peak < 0.0005D || r.rms < 0.0002D) {
            add(r, "SILENT", "error", "Audio is effectively silent.");
        } else if (r.rms < 0.00316D) {
            add(r, "TOO_QUIET", "error",
                    "Audio is too quiet (below about -50 dBFS RMS). Move closer to the microphone or raise input gain.");
        } else if (r.rms < 0.012D) {
            add(r, "LOW_VOLUME", "warning", "Volume is low; a louder recording improves speaker detail.");
        }
        if (r.clippingRatio > 0.30D) {
            add(r, "HEAVY_CLIPPING", "error",
                    "A large part of the recording is clipped. Reduce input gain and re-record.");
        } else if (r.clippingRatio > 0.005D) {
            add(r, "CLIPPING", "warning",
                    "Parts of the recording may be clipped. Reduce input gain to avoid distortion.");
        }
        if (r.silenceRatio > 0.90D) {
            add(r, "MOSTLY_SILENCE", "error", "Most of the recording is silence. Trim pauses or re-record.");
        } else if (r.silenceRatio > 0.65D) {
            add(r, "EXCESSIVE_SILENCE", "warning",
                    "Much of the recording is silence. Trim leading and trailing pauses.");
        }
        if (frameCount > 0 && r.activeRatio < 0.03D) {
            add(r, "NO_SPEECH", "error",
                    "No clear speech activity detected. Use a recording with one person speaking clearly.");
        } else if (frameCount > 0 && r.activeRatio < 0.10D) {
            add(r, "LITTLE_SPEECH", "warning", "Only a small part of the recording contains speech.");
        }
        if (Math.abs(r.dcOffset) > 0.02D) {
            add(r, "DC_OFFSET", "warning", "Recording has a noticeable DC offset; it may reduce quality.");
        }
        boolean hasError = false;
        r.code = "";
        r.message = "";
        for (Issue issue : r.issues) {
            if ("error".equals(issue.severity)) {
                hasError = true;
                if (r.code.isEmpty()) {
                    r.code = issue.code;
                    r.message = issue.message;
                }
            }
        }
        r.ok = !hasError;
        return r;
    }

    private static void add(Result r, String code, String severity, String message) {
        r.issues.add(new Issue(code, severity, message));
    }

    private static Result fail(Result r, String code, String message) {
        r.ok = false;
        r.code = code;
        r.message = message;
        r.issues.clear();
        r.issues.add(new Issue(code, "error", message));
        return r;
    }

    private static boolean tag(byte[] b, int off, String expected) {
        for (int i = 0; i < 4; i++) {
            if ((b[off + i] & 0xFF) != (expected.charAt(i) & 0x7F)) {
                return false;
            }
        }
        return true;
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static double s16(byte[] b, int off) {
        int v = (b[off] & 0xFF) | (b[off + 1] << 8);
        return (short) v;
    }

    private static int s24(byte[] b, int off) {
        int v = (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | (b[off + 2] << 16);
        if ((v & 0x800000) != 0) {
            v |= 0xFF000000;
        }
        return v;
    }
}
