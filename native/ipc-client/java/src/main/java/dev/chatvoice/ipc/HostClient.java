package dev.chatvoice.ipc;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.protocol.Protocol;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Java 8 IPC client for chatvoice-tts-host (protocol v1). Owns the JNI pipe
 * handles and two blocking reader threads (control + audio). All wait/helper
 * methods are synchronous and intended for background threads in Minecraft;
 * no method may be called from the game thread.
 */
public final class HostClient {
    private static final long WRITE_TIMEOUT_MS = 5000L;
    private static final long CHUNK = 1024L * 1024L;

    private final Object lock = new Object();
    private final Object controlWriteLock = new Object();
    private long ctlHandle;
    private long audioHandle;
    private final List<Map<String, Object>> events = new ArrayList<Map<String, Object>>();
    private final Map<Long, List<AudioFrame>> audioByRequest = new LinkedHashMap<Long, List<AudioFrame>>();
    private final List<AudioFrame> allAudio = new ArrayList<AudioFrame>();
    private final List<String> readerErrors = new ArrayList<String>();
    private Thread controlThread;
    private Thread audioThread;
    private boolean closed;
    private boolean closing;
    private String closeReason = "";
    private long requestCounter;

    private HostClient(long ctlHandle, long audioHandle) {
        this.ctlHandle = ctlHandle;
        this.audioHandle = audioHandle;
    }

    public static final class AudioFrame {
        public final long requestId;
        public final int sequence;
        public final boolean eos;
        public final int sampleRate;
        public final int channels;
        public final int format;
        public final int nSamples;
        public final byte[] data;
        public final long receivedNanos;

        AudioFrame(long requestId, int sequence, boolean eos, int sampleRate, int channels, int format,
                   int nSamples, byte[] data, long receivedNanos) {
            this.requestId = requestId;
            this.sequence = sequence;
            this.eos = eos;
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.format = format;
            this.nSamples = nSamples;
            this.data = data;
            this.receivedNanos = receivedNanos;
        }
    }

    public static final class SynthResult {
        public final long id;
        public final long submittedNanos;
        public final Map<String, Object> accepted;
        public final Map<String, Object> terminal;
        public final List<Map<String, Object>> events;
        public final List<AudioFrame> frames;

        SynthResult(long id, long submittedNanos, Map<String, Object> accepted, Map<String, Object> terminal,
                    List<Map<String, Object>> events, List<AudioFrame> frames) {
            this.id = id;
            this.submittedNanos = submittedNanos;
            this.accepted = accepted;
            this.terminal = terminal;
            this.events = events;
            this.frames = frames;
        }
    }

    /** Connects both pipes, sends HELLO and waits for HOST_READY. */
    public static HostClient connect(final String ctlPipe, final String audioPipe, final String token,
                                     final long connectTimeoutMs) throws IOException {
        final long deadline = System.currentTimeMillis() + connectTimeoutMs;
        long ctl = NativePipe.connect(ctlPipe, (int) Math.max(1L, connectTimeoutMs));
        long audio;
        try {
            audio = NativePipe.connect(audioPipe, (int) Math.max(1L, deadline - System.currentTimeMillis()));
        } catch (IOException e) {
            NativePipe.close(ctl);
            throw e;
        }
        final HostClient client = new HostClient(ctl, audio);
        // Start readers before HELLO: host follows HELLO with HOST_READY and then
        // engine lifecycle events immediately.
        final HostClient ref = client;
        client.controlThread = new Thread(new Runnable() {
            @Override
            public void run() {
                ref.controlLoop();
            }
        }, "chatvoice-ctl-reader");
        client.audioThread = new Thread(new Runnable() {
            @Override
            public void run() {
                ref.audioLoop();
            }
        }, "chatvoice-audio-reader");
        client.controlThread.setDaemon(true);
        client.audioThread.setDaemon(true);
        client.controlThread.start();
        client.audioThread.start();
        try {
            Map<String, Object> hello = new LinkedHashMap<String, Object>();
            hello.put("v", Long.valueOf(Protocol.VERSION));
            hello.put("type", "HELLO");
            hello.put("token", token);
            hello.put("protocol", Long.valueOf(Protocol.PROTOCOL));
            hello.put("client", "chatvoice-java8");
            client.send(hello);
            Map<String, Object> ready = client.waitAny(
                    java.util.Arrays.asList(
                            (Predicate<Map<String, Object>>) e -> "HOST_READY".equals(e.get("type")),
                            (Predicate<Map<String, Object>>) e -> "ERROR".equals(e.get("type"))),
                    Math.max(1000L, deadline - System.currentTimeMillis()));
            if (ready == null) {
                client.close();
                throw new IOException("HOST_READY not received");
            }
            if ("ERROR".equals(ready.get("type"))) {
                client.close();
                throw new IOException("host rejected HELLO: " + ready.get("code") + ": " + ready.get("message"));
            }
            return client;
        } catch (IOException e) {
            client.close();
            throw e;
        } catch (RuntimeException e) {
            client.close();
            throw new IOException("handshake failed: " + e.getMessage(), e);
        }
    }

    public long nextId() {
        synchronized (lock) {
            requestCounter++;
            return requestCounter;
        }
    }

    /** Sends one control JSON message (frame: u32 LE length + UTF-8 JSON). */
    public void send(Map<String, Object> message) throws IOException {
        byte[] jsonBytes = Json.stringify(message).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length == 0 || jsonBytes.length > Protocol.CONTROL_MAX_JSON) {
            throw new IOException("control JSON length out of range: " + jsonBytes.length);
        }
        byte[] frame = new byte[4 + jsonBytes.length];
        frame[0] = (byte) (jsonBytes.length & 0xFF);
        frame[1] = (byte) ((jsonBytes.length >>> 8) & 0xFF);
        frame[2] = (byte) ((jsonBytes.length >>> 16) & 0xFF);
        frame[3] = (byte) ((jsonBytes.length >>> 24) & 0xFF);
        System.arraycopy(jsonBytes, 0, frame, 4, jsonBytes.length);
        synchronized (controlWriteLock) {
            long h = ctlHandle;
            if (h == 0L) {
                throw new IOException("control pipe is closed");
            }
            NativePipe.writeAll(h, frame, 0, frame.length, (int) WRITE_TIMEOUT_MS);
        }
    }

    private void controlLoop() {
        try {
            byte[] lenBuf = new byte[4];
            for (;;) {
                NativePipe.readExact(ctlHandle, lenBuf, 0, 4);
                long len = (lenBuf[0] & 0xFFL) | ((lenBuf[1] & 0xFFL) << 8) | ((lenBuf[2] & 0xFFL) << 16)
                        | ((lenBuf[3] & 0xFFL) << 24);
                if (len <= 0 || len > Protocol.CONTROL_MAX_JSON) {
                    throw new IOException("invalid control frame length: " + len);
                }
                byte[] payload = new byte[(int) len];
                NativePipe.readExact(ctlHandle, payload, 0, (int) len);
                Object parsed;
                try {
                    parsed = Json.parse(new String(payload, StandardCharsets.UTF_8));
                } catch (RuntimeException ex) {
                    throw new IOException("invalid control JSON: " + ex.getMessage(), ex);
                }
                if (!(parsed instanceof Map)) {
                    throw new IOException("control JSON root is not an object");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> event = (Map<String, Object>) parsed;
                event.put("_recvNanos", Long.valueOf(System.nanoTime()));
                synchronized (lock) {
                    events.add(event);
                    lock.notifyAll();
                }
            }
        } catch (IOException e) {
            synchronized (lock) {
                if (!closing && !closed) {
                    readerErrors.add("control reader: " + e.getMessage());
                    closed = true;
                    closeReason = "control reader: " + e.getMessage();
                    lock.notifyAll();
                }
            }
        }
    }

    private void audioLoop() {
        try {
            byte[] header = new byte[Protocol.AUDIO_HEADER_SIZE];
            for (;;) {
                NativePipe.readExact(audioHandle, header, 0, header.length);
                if (header[0] != Protocol.AUDIO_MAGIC[0] || header[1] != Protocol.AUDIO_MAGIC[1]
                        || header[2] != Protocol.AUDIO_MAGIC[2] || header[3] != Protocol.AUDIO_MAGIC[3]) {
                    throw new IOException("bad audio frame magic");
                }
                int version = header[4] & 0xFF;
                int flags = header[5] & 0xFF;
                int format = header[6] & 0xFF;
                int channels = header[7] & 0xFF;
                long requestId = le64(header, 8);
                int seq = (int) le32(header, 16);
                int sampleRate = (int) le32(header, 20);
                int nSamples = (int) le32(header, 24);
                if (version != 1 || nSamples < 0 || nSamples > 5_000_000) {
                    throw new IOException("invalid audio header version/samples");
                }
                byte[] payload = new byte[nSamples * 4];
                if (nSamples > 0) {
                    NativePipe.readExact(audioHandle, payload, 0, payload.length);
                }
                AudioFrame frame = new AudioFrame(requestId, seq, (flags & 1) != 0, sampleRate, channels, format,
                        nSamples, payload, System.nanoTime());
                synchronized (lock) {
                    List<AudioFrame> list = audioByRequest.get(Long.valueOf(requestId));
                    if (list == null) {
                        list = new ArrayList<AudioFrame>();
                        audioByRequest.put(Long.valueOf(requestId), list);
                    }
                    list.add(frame);
                    allAudio.add(frame);
                    lock.notifyAll();
                }
            }
        } catch (IOException e) {
            synchronized (lock) {
                if (!closing && !closed) {
                    readerErrors.add("audio reader: " + e.getMessage());
                    closed = true;
                    closeReason = "audio reader: " + e.getMessage();
                    lock.notifyAll();
                }
            }
        }
    }

    private static long le32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v |= (b[off + i] & 0xFFL) << (8 * i);
        }
        return v;
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    public String closeReason() {
        synchronized (lock) {
            return closeReason;
        }
    }

    public List<String> readerErrors() {
        synchronized (lock) {
            return new ArrayList<String>(readerErrors);
        }
    }

    /** Waits for the first event matching any predicate (scans the full log). */
    public Map<String, Object> waitAny(List<Predicate<Map<String, Object>>> predicates, long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        synchronized (lock) {
            for (;;) {
                for (Map<String, Object> event : events) {
                    for (Predicate<Map<String, Object>> p : predicates) {
                        if (p.test(event)) {
                            return event;
                        }
                    }
                }
                if (timeoutMs <= 0L) {
                    return null;
                }
                final long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0L) {
                    return null;
                }
                try {
                    lock.wait(Math.min(remainingMs, 200L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
    }

    public Map<String, Object> waitEvent(final String type, final long timeoutMs) {
        return waitAny(java.util.Collections.singletonList((Predicate<Map<String, Object>>) e -> type.equals(e.get("type"))),
                timeoutMs);
    }

    public List<Map<String, Object>> allEvents() {
        synchronized (lock) {
            return new ArrayList<Map<String, Object>>(events);
        }
    }

    public List<Map<String, Object>> eventsFor(final long id) {
        synchronized (lock) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> e : events) {
                Object eid = e.get("id");
                if (eid instanceof Number && ((Number) eid).longValue() == id) {
                    out.add(e);
                }
            }
            return out;
        }
    }

    public List<AudioFrame> framesFor(final long id) {
        synchronized (lock) {
            List<AudioFrame> list = audioByRequest.get(Long.valueOf(id));
            return list == null ? new ArrayList<AudioFrame>() : new ArrayList<AudioFrame>(list);
        }
    }

    public boolean waitAudioDone(final long id, final long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        synchronized (lock) {
            for (;;) {
                List<AudioFrame> frames = audioByRequest.get(Long.valueOf(id));
                if (frames != null) {
                    for (AudioFrame f : frames) {
                        if (f.eos) {
                            return true;
                        }
                    }
                }
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0L) {
                    return false;
                }
                try {
                    lock.wait(Math.min(remainingMs, 200L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    public Map<String, Object> waitReady(long timeoutMs) throws IOException {
        Map<String, Object> ev = waitAny(java.util.Arrays.asList(
                (Predicate<Map<String, Object>>) e -> "WARMUP_COMPLETE".equals(e.get("type")),
                (Predicate<Map<String, Object>>) e -> "ENGINE_ERROR".equals(e.get("type"))), timeoutMs);
        if (ev == null) {
            throw new IOException("engine did not become ready in " + timeoutMs + " ms; closed=" + isClosed()
                    + " reason=" + closeReason());
        }
        if ("ENGINE_ERROR".equals(ev.get("type"))) {
            throw new IOException("engine error: " + ev.get("code") + " " + ev.get("message"));
        }
        return ev;
    }

    public Map<String, Object> request(Map<String, Object> body, String replyType, long timeoutMs)
            throws IOException {
        final long id = nextId();
        Map<String, Object> msg = new LinkedHashMap<String, Object>(body);
        msg.put("v", Long.valueOf(Protocol.VERSION));
        msg.put("id", Long.valueOf(id));
        send(msg);
        Map<String, Object> reply = waitAny(java.util.Arrays.asList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && replyType.equals(e.get("type")),
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && "ERROR".equals(e.get("type"))), timeoutMs);
        if (reply == null) {
            throw new IOException("no " + replyType + " reply for id " + id + " (closed=" + isClosed() + ")");
        }
        return reply;
    }

    public Map<String, Object> registerVoice(String voiceId, byte[] spk, byte[] rvq, String refText,
                                             String displayName, Integer frames) throws IOException {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("type", "VOICE_REGISTER");
        body.put("voiceId", voiceId);
        body.put("spkBase64", Base64.getEncoder().encodeToString(spk));
        body.put("rvqBase64", Base64.getEncoder().encodeToString(rvq));
        body.put("refText", refText);
        if (displayName != null) {
            body.put("displayName", displayName);
        }
        if (frames != null) {
            body.put("frames", Long.valueOf(frames.longValue()));
        }
        Map<String, Object> reply = request(body, "VOICE_REGISTERED", 10000L);
        if ("ERROR".equals(reply.get("type"))) {
            throw new IOException("VOICE_REGISTER failed: " + reply.get("code") + ": " + reply.get("message"));
        }
        return reply;
    }

    /** Starts an asynchronous synthesis request; returns its protocol id. */
    public long beginSynthesize(String text, String voice, String lang, Long seed, Boolean buffer)
            throws IOException {
        final long id = nextId();
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("v", Long.valueOf(Protocol.VERSION));
        msg.put("type", "SYNTHESIZE");
        msg.put("id", Long.valueOf(id));
        msg.put("text", text);
        if (voice != null) {
            msg.put("voice", voice);
        }
        if (lang != null) {
            msg.put("lang", lang);
        }
        if (seed != null) {
            msg.put("seed", seed);
        }
        if (buffer != null) {
            msg.put("buffer", buffer);
        }
        send(msg);
        return id;
    }

    public Map<String, Object> cancel(long targetId) throws IOException {
        final long id = nextId();
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("v", Long.valueOf(Protocol.VERSION));
        msg.put("type", "CANCEL_REQUEST");
        msg.put("id", Long.valueOf(id));
        msg.put("target", Long.valueOf(targetId));
        send(msg);
        Map<String, Object> ev = waitAny(java.util.Arrays.asList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && "ERROR".equals(e.get("type")),
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == targetId
                        && "SYNTHESIS_CANCELLED".equals(e.get("type"))), 5000L);
        return ev;
    }

    /** Synchronous synthesis for tests/helpers; production Minecraft adapter should use begin + events. */
    public SynthResult synthesize(String text, String voice, String lang, Long seed, Boolean buffer,
                                  long timeoutMs) throws IOException {
        final long submitted = System.nanoTime();
        final long id = beginSynthesize(text, voice, lang, seed, buffer);
        Map<String, Object> accepted = waitAny(java.util.Arrays.asList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && "SYNTHESIS_ACCEPTED".equals(e.get("type")),
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && "ERROR".equals(e.get("type"))), 10000L);
        if (accepted == null || "ERROR".equals(accepted.get("type"))) {
            return new SynthResult(id, submitted, accepted, null, eventsFor(id), framesFor(id));
        }
        Map<String, Object> terminal = waitAny(java.util.Collections.singletonList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id
                        && ("SYNTHESIS_COMPLETED".equals(e.get("type")) || "SYNTHESIS_FAILED".equals(e.get("type"))
                        || "SYNTHESIS_CANCELLED".equals(e.get("type")))), timeoutMs);
        if (terminal != null && "SYNTHESIS_COMPLETED".equals(terminal.get("type"))) {
            waitAudioDone(id, 10000L);
        }
        return new SynthResult(id, submitted, accepted, terminal, eventsFor(id), framesFor(id));
    }

    public SynthResult extractVoice(String voiceId, String audioPath, String refText, long timeoutMs)
            throws IOException {
        final long submitted = System.nanoTime();
        final long id = nextId();
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("v", Long.valueOf(Protocol.VERSION));
        msg.put("type", "EXTRACT_VOICE");
        msg.put("id", Long.valueOf(id));
        msg.put("voiceId", voiceId);
        msg.put("audioPath", audioPath);
        msg.put("refText", refText);
        send(msg);
        Map<String, Object> terminal = waitAny(java.util.Collections.singletonList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id
                        && ("EXTRACT_VOICE_COMPLETE".equals(e.get("type"))
                        || "EXTRACT_VOICE_FAILED".equals(e.get("type")) || "ERROR".equals(e.get("type")))),
                timeoutMs);
        return new SynthResult(id, submitted, null, terminal, eventsFor(id), new ArrayList<AudioFrame>());
    }

    /** Sends SHUTDOWN, waits for SHUTDOWN_COMPLETE, then closes handles and joins readers. */
    public void shutdown(long timeoutMs) {
        try {
            if (!isClosed() && ctlHandle != 0L) {
                Map<String, Object> msg = new LinkedHashMap<String, Object>();
                msg.put("v", Long.valueOf(Protocol.VERSION));
                msg.put("type", "SHUTDOWN");
                send(msg);
                waitEvent("SHUTDOWN_COMPLETE", timeoutMs);
            }
        } catch (IOException ignored) {
            // host may have already exited; close below
        } finally {
            close();
        }
    }

    public void close() {
        long ctl;
        long audio;
        synchronized (lock) {
            closing = true;
            ctl = ctlHandle;
            audio = audioHandle;
            ctlHandle = 0L;
            audioHandle = 0L;
            closed = true;
        }
        NativePipe.close(ctl);
        NativePipe.close(audio);
        joinQuietly(controlThread);
        joinQuietly(audioThread);
    }

    private static void joinQuietly(Thread t) {
        if (t == null || t == Thread.currentThread()) {
            return;
        }
        try {
            t.join(2000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
