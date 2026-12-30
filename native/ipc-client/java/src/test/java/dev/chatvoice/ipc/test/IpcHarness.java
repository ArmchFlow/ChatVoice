package dev.chatvoice.ipc.test;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.ipc.HostClient;
import dev.chatvoice.ipc.HostProcessManager;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Phase 3 test application: Java 8 IPC client controls the native Host through JNI. */
public final class IpcHarness {
    private static final List<Map<String, Object>> CHECKS = new ArrayList<Map<String, Object>>();
    private static final List<String> FAILURES = new ArrayList<String>();
    private static final Map<String, Object> MEASUREMENTS = new LinkedHashMap<String, Object>();

    private static boolean rec(String name, boolean ok, Object detail) {
        Map<String, Object> c = new LinkedHashMap<String, Object>();
        c.put("name", name);
        c.put("ok", Boolean.valueOf(ok));
        if (detail != null) {
            c.put("detail", detail);
        }
        CHECKS.add(c);
        if (!ok) {
            FAILURES.add(name);
        }
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null ? "" : " :: " + Json.stringify(detail)));
        return ok;
    }

    private static byte[] readBytes(File file) throws IOException {
        return Files.readAllBytes(file.toPath());
    }

    private static String readText(File file) throws IOException {
        return new String(readBytes(file), StandardCharsets.UTF_8);
    }

    private static String arg(String[] args, String key, String def) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(key)) {
                return args[i + 1];
            }
        }
        return def;
    }

    private static long num(Map<String, Object> m, String key, long def) {
        if (m == null) {
            return def;
        }
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static String str(Map<String, Object> m, String key, String def) {
        if (m == null) {
            return def;
        }
        Object v = m.get(key);
        return v instanceof String ? (String) v : def;
    }

    private static String sha256Hex(List<HostClient.AudioFrame> frames) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (HostClient.AudioFrame f : frames) {
            if (!f.eos && f.data.length > 0) {
                md.update(f.data);
            }
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", Integer.valueOf(b & 0xFF)));
        }
        return sb.toString();
    }

    private static Map<String, Object> audioStats(List<HostClient.AudioFrame> frames) throws Exception {
        Map<String, Object> s = new LinkedHashMap<String, Object>();
        int dataFrames = 0;
        int eosFrames = 0;
        long totalSamples = 0;
        TreeSet<Integer> rates = new TreeSet<Integer>();
        TreeSet<Integer> channels = new TreeSet<Integer>();
        TreeSet<Integer> formats = new TreeSet<Integer>();
        List<Integer> seqs = new ArrayList<Integer>();
        for (HostClient.AudioFrame f : frames) {
            rates.add(Integer.valueOf(f.sampleRate));
            channels.add(Integer.valueOf(f.channels));
            formats.add(Integer.valueOf(f.format));
            if (f.eos) {
                eosFrames++;
            } else {
                dataFrames++;
                totalSamples += f.nSamples;
                seqs.add(Integer.valueOf(f.sequence));
            }
        }
        boolean contiguous = true;
        for (int i = 0; i < seqs.size(); i++) {
            if (seqs.get(i).intValue() != i) {
                contiguous = false;
                break;
            }
        }
        s.put("dataFrames", Long.valueOf(dataFrames));
        s.put("eosFrames", Long.valueOf(eosFrames));
        s.put("sequenceContiguous", Boolean.valueOf(contiguous));
        s.put("totalSamples", Long.valueOf(totalSamples));
        s.put("audioSec", Double.valueOf(totalSamples / 24000.0));
        s.put("sampleRates", new ArrayList<Integer>(rates));
        s.put("channels", new ArrayList<Integer>(channels));
        s.put("formats", new ArrayList<Integer>(formats));
        s.put("sha256", sha256Hex(frames));
        return s;
    }

    private static Map<String, Object> describeSynth(HostClient.SynthResult r) throws Exception {
        Map<String, Object> d = new LinkedHashMap<String, Object>();
        Map<String, Object> t = r.terminal;
        List<String> types = new ArrayList<String>();
        for (Map<String, Object> e : r.events) {
            types.add(String.valueOf(e.get("type")));
        }
        d.put("id", Long.valueOf(r.id));
        d.put("eventTypes", types);
        d.put("terminal", t);
        Map<String, Object> stats = audioStats(r.frames);
        d.put("stats", stats);
        long firstFrameNanos = 0L;
        for (HostClient.AudioFrame f : r.frames) {
            if (!f.eos) {
                firstFrameNanos = f.receivedNanos;
                break;
            }
        }
        if (firstFrameNanos != 0L) {
            d.put("clientTtfaMs", Double.valueOf((firstFrameNanos - r.submittedNanos) / 1.0E6));
        }
        return d;
    }

    private static boolean synthCompletedOk(HostClient.SynthResult r, boolean expectBuffered) throws Exception {
        if (r == null || r.terminal == null || !"SYNTHESIS_COMPLETED".equals(r.terminal.get("type"))) {
            return false;
        }
        Map<String, Object> s = audioStats(r.frames);
        boolean audioOk = ((Number) s.get("eosFrames")).intValue() == 1
                && Boolean.TRUE.equals(s.get("sequenceContiguous"))
                && ((Number) s.get("totalSamples")).longValue() > 0
                && s.get("sampleRates").equals(Arrays.asList(Integer.valueOf(24000)))
                && s.get("channels").equals(Arrays.asList(Integer.valueOf(1)))
                && s.get("formats").equals(Arrays.asList(Integer.valueOf(1)));
        boolean modeOk = r.terminal.get("buffered") == null
                || Boolean.valueOf(expectBuffered).equals(r.terminal.get("buffered"));
        return audioOk && modeOk;
    }

    private static boolean hasEvent(HostClient c, final String type) {
        return c.waitAny(java.util.Collections.singletonList((Predicate<Map<String, Object>>) e -> type.equals(e.get("type"))),
                0L) != null;
    }

    private static Map<String, Object> waitId(HostClient c, final long id, final String type, long timeoutMs) {
        return c.waitAny(java.util.Collections.singletonList(
                (Predicate<Map<String, Object>>) e -> e.get("id") instanceof Number
                        && ((Number) e.get("id")).longValue() == id && type.equals(e.get("type"))), timeoutMs);
    }

    private static int countEvent(HostClient c, String type) {
        int n = 0;
        for (Map<String, Object> e : c.allEvents()) {
            if (type.equals(e.get("type"))) {
                n++;
            }
        }
        return n;
    }

    private static void shutdownQuietly(HostProcessManager manager) {
        try {
            if (manager != null && manager.isAlive()) {
                manager.stop(4000L);
            }
        } catch (Exception ignored) {
            // best effort
        }
    }

    public static void main(String[] args) throws Exception {
        final String exe = arg(args, "--exe", "");
        final String dll = arg(args, "--ipc-dll", "");
        final String talker = arg(args, "--talker", "");
        final String tokenizer = arg(args, "--tokenizer", "");
        final String device = arg(args, "--device", "cuda");
        final String lang = arg(args, "--lang", "russian");
        final String voicesRoot = arg(args, "--voices-root", "");
        final String fixturesDir = arg(args, "--fixtures-dir", "");
        final String refWav = arg(args, "--ref-wav", "");
        final String outFile = arg(args, "--out-file", "");
        final String logDir = arg(args, "--log-dir", "");

        final boolean expectBuffered = "cpu".equals(device);
        final Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("phase", Long.valueOf(3));
        result.put("device", device);
        result.put("javaVersion", System.getProperty("java.version"));
        result.put("javaHome", System.getProperty("java.home"));
        result.put("checks", CHECKS);
        result.put("measurements", MEASUREMENTS);
        result.put("failures", FAILURES);
        result.put("started", Long.valueOf(System.currentTimeMillis()));

        HostProcessManager manager = null;
        try {
            final File serenaDir = new File(voicesRoot, "serena");
            final File warmDir = new File(voicesRoot, "serena-warm");
            final String spk = "serena";
            final String warm = "serena-warm";
            final String natural = readText(new File(fixturesDir, "natural_ru.txt")).trim();
            final byte[] naturalBytes = natural.getBytes(StandardCharsets.UTF_8);
            final String logPrefix = new File(logDir, "phase3_java_host_" + device).getPath();

            manager = new HostProcessManager(exe, dll, talker, tokenizer, device, lang, logPrefix, 1);
            final long tStart = System.nanoTime();
            HostClient c = manager.start();
            Map<String, Object> ready = c.waitReady(300000L);
            long startupMs = (System.nanoTime() - tStart) / 1_000_000L;
            Map<String, Object> startup = new LinkedHashMap<String, Object>();
            startup.put("readyMs", Long.valueOf(startupMs));
            startup.put("warmup", ready);
            MEASUREMENTS.put("startup", startup);
            rec("startup.ready", "WARMUP_COMPLETE".equals(ready.get("type")), startup);
            boolean lifecycle = hasEvent(c, "HOST_READY") && hasEvent(c, "ENGINE_INITIALIZING")
                    && hasEvent(c, "MODEL_LOADING") && hasEvent(c, "MODEL_READY")
                    && hasEvent(c, "WARMUP_STARTED") && hasEvent(c, "WARMUP_COMPLETE");
            rec("startup.lifecycle_events", lifecycle, null);

            // Voice registration
            byte[] spkBytes = readBytes(new File(serenaDir, "ref.spk"));
            byte[] rvqBytes = readBytes(new File(serenaDir, "ref.rvq"));
            String refTxt = readText(new File(serenaDir, "ref.txt"));
            Map<String, Object> reg = c.registerVoice(spk, spkBytes, rvqBytes, refTxt, "Serena", null);
            rec("voice.register_serena", "VOICE_REGISTERED".equals(reg.get("type"))
                    && num(reg, "frames", 0) == 127 && num(reg, "numCodebooks", 0) == 16
                    && Boolean.TRUE.equals(reg.get("becameDefault")), reg);
            if (warmDir.isDirectory()) {
                Map<String, Object> regW = c.registerVoice(warm, readBytes(new File(warmDir, "ref.spk")),
                        readBytes(new File(warmDir, "ref.rvq")), readText(new File(warmDir, "ref.txt")), "Serena warm", null);
                rec("voice.register_serena-warm", "VOICE_REGISTERED".equals(regW.get("type"))
                        && num(regW, "frames", 0) == 91, regW);
            }
            Map<String, Object> list = c.request(Json.map("type", "VOICE_LIST"), "VOICE_LIST_RESULT", 10000L);
            rec("voice.list", "serena".equals(list.get("defaultVoice"))
                    && ((List<?>) list.get("voices")).size() >= 2, Json.map("defaultVoice", list.get("defaultVoice"),
                    "voices", list.get("voices")));

            // Natural synthesis on serena (streaming on GPU, buffered on CPU)
            HostClient.SynthResult r1 = c.synthesize(natural, spk, lang, Long.valueOf(43L), null, 180000L);
            Map<String, Object> d1 = describeSynth(r1);
            MEASUREMENTS.put("synth.natural.serena", d1);
            rec("synth.natural.serena.completed", synthCompletedOk(r1, expectBuffered), d1);
            List<String> types1 = new ArrayList<String>();
            for (Map<String, Object> e : r1.events) {
                types1.add(String.valueOf(e.get("type")));
            }
            boolean order1 = types1.size() >= 4 && "SYNTHESIS_ACCEPTED".equals(types1.get(0))
                    && "SYNTHESIS_STARTED".equals(types1.get(1)) && "AUDIO_STREAM_STARTED".equals(types1.get(2))
                    && "SYNTHESIS_COMPLETED".equals(types1.get(types1.size() - 1));
            rec("synth.natural.serena.event_order", order1, types1);
            String sha1 = (String) ((Map<?, ?>) d1.get("stats")).get("sha256");

            // Voice switch without model reload
            HostClient.SynthResult r2 = c.synthesize(natural, warm, lang, Long.valueOf(43L), null, 180000L);
            Map<String, Object> d2 = describeSynth(r2);
            MEASUREMENTS.put("synth.natural.serena-warm", d2);
            rec("synth.natural.serena-warm.completed", synthCompletedOk(r2, expectBuffered), d2);
            String sha2 = (String) ((Map<?, ?>) d2.get("stats")).get("sha256");
            String voice2 = r2.terminal == null ? null : (String) r2.terminal.get("voiceId");
            rec("voice.switch.no_reload", warm.equals(voice2) && !sha1.equals(sha2) && countEvent(c, "MODEL_READY") == 1,
                    Json.map("voiceId", voice2, "modelsLoaded", Integer.valueOf(countEvent(c, "MODEL_READY")),
                            "sha1", sha1, "sha2", sha2));

            // Request validation error
            HostClient.SynthResult bad = c.synthesize(natural, "no_such_voice", lang, Long.valueOf(43L), null, 15000L);
            rec("request.unknown_voice", bad.accepted != null && "ERROR".equals(bad.accepted.get("type"))
                    && "VOICE_NOT_FOUND".equals(bad.accepted.get("code")), bad.accepted);

            // Cancel queued and active requests + recovery
            long id1 = c.beginSynthesize(natural, spk, lang, Long.valueOf(43L), null);
            Map<String, Object> started1 = waitId(c, id1, "SYNTHESIS_STARTED", 20000L);
            long id2 = c.beginSynthesize(natural, warm, lang, Long.valueOf(43L), null);
            Map<String, Object> accepted2 = waitId(c, id2, "SYNTHESIS_ACCEPTED", 10000L);
            long tCq = System.nanoTime();
            Map<String, Object> evCq = c.cancel(id2);
            long cqMs = (System.nanoTime() - tCq) / 1_000_000L;
            long tCa = System.nanoTime();
            Map<String, Object> evCa = c.cancel(id1);
            long caMs = (System.nanoTime() - tCa) / 1_000_000L;
            boolean eos1 = false;
            for (HostClient.AudioFrame f : c.framesFor(id1)) {
                if (f.eos) {
                    eos1 = true;
                }
            }
            MEASUREMENTS.put("cancel", Json.map("queuedMs", Long.valueOf(cqMs), "activeMs", Long.valueOf(caMs)));
            rec("cancel.queued", started1 != null && accepted2 != null && evCq != null
                    && "SYNTHESIS_CANCELLED".equals(evCq.get("type")), Json.map("latencyMs", Long.valueOf(cqMs), "event", evCq));
            rec("cancel.active", evCa != null && "SYNTHESIS_CANCELLED".equals(evCa.get("type")) && !eos1,
                    Json.map("latencyMs", Long.valueOf(caMs), "event", evCa, "eos", Boolean.valueOf(eos1)));
            HostClient.SynthResult rec1 = c.synthesize(natural, spk, lang, Long.valueOf(43L), null, 180000L);
            rec("synth.after_cancel.completed", synthCompletedOk(rec1, expectBuffered), describeSynth(rec1));

            // Voice extraction + register + synthesize with extracted profile
            File refFile = new File(refWav);
            String extractText = refTxt;
            if (refFile.isFile()) {
                File meta = new File(refWav.replaceAll("\\.wav$", ".json"));
                if (meta.isFile()) {
                    try {
                        Object parsed = Json.parse(readText(meta));
                        if (parsed instanceof Map) {
                            Object t = ((Map<?, ?>) parsed).get("text");
                            if (t instanceof String && !((String) t).isEmpty()) {
                                extractText = (String) t;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // fall back to ref.txt
                    }
                }
            } else {
                rec("extract.reference_present", false, refWav);
            }
            HostClient.SynthResult ex = c.extractVoice("extracted1", refFile.getPath(), extractText, 180000L);
            Map<String, Object> exDetail = new LinkedHashMap<String, Object>();
            exDetail.put("terminal", ex.terminal);
            MEASUREMENTS.put("extract", exDetail);
            rec("extract.completed", ex.terminal != null && "EXTRACT_VOICE_COMPLETE".equals(ex.terminal.get("type")), exDetail);
            if (ex.terminal != null && "EXTRACT_VOICE_COMPLETE".equals(ex.terminal.get("type"))) {
                byte[] exSpk = Base64.getDecoder().decode((String) ex.terminal.get("spkBase64"));
                byte[] exRvq = Base64.getDecoder().decode((String) ex.terminal.get("rvqBase64"));
                int frames = (int) num(ex.terminal, "frames", 0);
                int cb = (int) num(ex.terminal, "numCodebooks", 0);
                boolean sizesOk = exSpk.length == 8192 && cb == 16 && frames > 0
                        && exRvq.length == (16 * frames * 11 + 7) / 8;
                exDetail.put("spkBytes", Integer.valueOf(exSpk.length));
                exDetail.put("rvqBytes", Integer.valueOf(exRvq.length));
                exDetail.put("frames", Integer.valueOf(frames));
                rec("extract.payload_sizes", sizesOk, exDetail);
                Map<String, Object> regEx = c.registerVoice("extracted1", exSpk, exRvq, extractText, "Extracted", Integer.valueOf(frames));
                rec("extract.register", "VOICE_REGISTERED".equals(regEx.get("type")), regEx);
                HostClient.SynthResult rEx = c.synthesize(natural, "extracted1", lang, Long.valueOf(43L), null, 180000L);
                rec("synth.natural.extracted1.completed", synthCompletedOk(rEx, expectBuffered), describeSynth(rEx));
            }
            HostClient.SynthResult badEx = c.extractVoice("badext", refFile.getPath(), "", 15000L);
            rec("extract.empty_transcript_rejected", badEx.terminal != null
                    && "ERROR".equals(badEx.terminal.get("type"))
                    && "INVALID_TRANSCRIPT".equals(badEx.terminal.get("code")), badEx.terminal);

            // Final status
            Map<String, Object> st = c.request(Json.map("type", "GET_ENGINE_STATUS"), "ENGINE_STATUS_RESULT", 10000L);
            MEASUREMENTS.put("status", st);
            rec("status.ready", "READY".equals(st.get("state")) && num(st, "queueSize", -1) == 0
                    && num(st, "activeRequest", -1) == 0 && num(st, "completed", 0) >= 4
                    && num(st, "cancelled", 0) >= 2, st);

            // Crash detection + one controlled restart
            HostClient old = manager.client();
            boolean crashDetected = manager.killAndDetectCrash();
            rec("crash.detected", crashDetected && old.isClosed(),
                    Json.map("closed", Boolean.valueOf(old.isClosed()), "reason", old.closeReason()));
            HostClient c2 = manager.restartAfterCrash();
            Map<String, Object> ready2 = c2.waitReady(300000L);
            rec("restart.ready", "WARMUP_COMPLETE".equals(ready2.get("type"))
                    && manager.generation() == 2 && manager.automaticRestartsUsed() == 1,
                    Json.map("generation", Integer.valueOf(manager.generation()),
                            "automaticRestarts", Integer.valueOf(manager.automaticRestartsUsed())));
            Map<String, Object> reg2 = c2.registerVoice(spk, spkBytes, rvqBytes, refTxt, "Serena", null);
            HostClient.SynthResult r3 = c2.synthesize(natural, spk, lang, Long.valueOf(43L), null, 180000L);
            rec("restart.synthesis", "VOICE_REGISTERED".equals(reg2.get("type")) && synthCompletedOk(r3, expectBuffered),
                    describeSynth(r3));
            boolean limitEnforced = false;
            try {
                manager.restartAfterCrash();
            } catch (IOException expected) {
                limitEnforced = expected.getMessage() != null && expected.getMessage().contains("restart limit");
            }
            rec("restart.limit_enforced", limitEnforced, null);

            // Orderly shutdown after restart
            int rc = manager.stop(5000L);
            rec("shutdown.clean", rc == 0, Json.map("exitCode", Integer.valueOf(rc), "generation", Integer.valueOf(manager.generation())));
            manager = null;
        } catch (Throwable t) {
            rec("exception", false, t.toString());
            MEASUREMENTS.put("exceptionTrace", stackTrace(t));
            System.out.println("EXCEPTION: " + stackTrace(t));
        } finally {
            shutdownQuietly(manager);
        }

        result.put("ok", Boolean.valueOf(FAILURES.isEmpty()));
        result.put("summary", Json.map("total", Integer.valueOf(CHECKS.size()),
                "passed", Integer.valueOf(CHECKS.size() - FAILURES.size()), "failed", Integer.valueOf(FAILURES.size())));
        result.put("finished", Long.valueOf(System.currentTimeMillis()));
        if (!outFile.isEmpty()) {
            File out = new File(outFile);
            if (out.getParentFile() != null) {
                out.getParentFile().mkdirs();
            }
            Files.write(out.toPath(), Json.stringify(result).getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("IPC_HARNESS_OK=" + (FAILURES.isEmpty() ? "1" : "0") + " passed="
                + (CHECKS.size() - FAILURES.size()) + "/" + CHECKS.size()
                + (FAILURES.isEmpty() ? "" : " failures=" + FAILURES));
        System.exit(FAILURES.isEmpty() ? 0 : 1);
    }

    private static String stackTrace(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = t;
        while (cur != null) {
            sb.append(cur.toString()).append(" | ");
            StackTraceElement[] st = cur.getStackTrace();
            int n = Math.min(st.length, 8);
            for (int i = 0; i < n; i++) {
                sb.append(st[i].toString()).append(" < ");
            }
            cur = cur.getCause();
        }
        return sb.toString();
    }
}
