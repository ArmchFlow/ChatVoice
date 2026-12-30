package dev.chatvoice.phase6;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.model.PlayerProfile;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.profile.ProfileBundle;
import dev.chatvoice.core.profile.ProfileStore;
import dev.chatvoice.core.util.ZipUtil;
import dev.chatvoice.core.voice.CustomVoiceMeta;
import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.core.voice.VoicePack;
import dev.chatvoice.ipc.HostClient;
import dev.chatvoice.ipc.HostProcessManager;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Phase 6 local end-to-end harness (not runtime code): runs the real Host,
 * synthesizes a reference WAV, validates + extracts a custom voice through the
 * production IPC path, stores it with common-core, tests voice packs and
 * server profile bundles (including conflict and traversal cases).
 */
public final class VoiceStudioCycleTest {
    private static final String REF_TEXT = "Привет! Так звучит мой голос в ChatVoice.";
    private static final List<Map<String, Object>> CHECKS = new ArrayList<Map<String, Object>>();
    private static final List<String> FAILURES = new ArrayList<String>();
    private static final Map<String, Object> MEASUREMENTS = new LinkedHashMap<String, Object>();

    private static boolean check(String name, boolean ok) {
        return check(name, ok, null);
    }

    private static boolean check(String name, boolean ok, Object detail) {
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

    private static String arg(String[] args, String key, String def) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(key)) {
                return args[i + 1];
            }
        }
        return def;
    }

    private static String str(Map<String, Object> m, String key, String def) {
        if (m == null) {
            return def;
        }
        Object v = m.get(key);
        return v instanceof String ? (String) v : def;
    }

    private static double dbl(Map<String, Object> m, String key, double def) {
        if (m == null) {
            return def;
        }
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }

    private static int countEos(List<HostClient.AudioFrame> frames) {
        int n = 0;
        for (HostClient.AudioFrame f : frames) {
            if (f.eos) {
                n++;
            }
        }
        return n;
    }

    private static long totalSamples(List<HostClient.AudioFrame> frames) {
        long n = 0L;
        for (HostClient.AudioFrame f : frames) {
            if (!f.eos) {
                n += f.nSamples;
            }
        }
        return n;
    }

    private static Path writeWav(Path target, List<HostClient.AudioFrame> frames) throws IOException {
        long total = totalSamples(frames);
        if (total <= 0 || total > 10_000_000L) {
            throw new IOException("unexpected synthesized sample count: " + total);
        }
        byte[] pcm = new byte[(int) total * 2];
        int pos = 0;
        for (HostClient.AudioFrame f : frames) {
            if (f.eos || f.nSamples <= 0) {
                continue;
            }
            ByteBuffer bb = ByteBuffer.wrap(f.data, 0, f.nSamples * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < f.nSamples; i++) {
                float v = bb.getFloat();
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    v = 0.0f;
                }
                if (v > 1.0f) {
                    v = 1.0f;
                } else if (v < -1.0f) {
                    v = -1.0f;
                }
                int s = Math.round(v * 32767.0f);
                if (s > 32767) {
                    s = 32767;
                } else if (s < -32768) {
                    s = -32768;
                }
                pcm[pos++] = (byte) (s & 0xFF);
                pcm[pos++] = (byte) ((s >> 8) & 0xFF);
            }
        }
        ByteBuffer out = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.putInt(36 + pcm.length);
        out.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        out.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        out.putInt(16);
        out.putShort((short) 1);
        out.putShort((short) 1);
        out.putInt(24000);
        out.putInt(24000 * 2);
        out.putShort((short) 2);
        out.putShort((short) 16);
        out.put("data".getBytes(StandardCharsets.US_ASCII));
        out.putInt(pcm.length);
        out.put(pcm);
        Files.write(target, out.array());
        return target;
    }

    private static void deleteTree(Path p) {
        try {
            if (p != null && Files.exists(p)) {
                CustomVoiceStore.deleteTree(p);
            }
        } catch (Exception ignored) {
            // best effort
        }
    }

    public static void main(String[] args) throws Exception {
        String exe = arg(args, "--exe", "");
        String dll = arg(args, "--ipc-dll", "");
        String talker = arg(args, "--talker", "");
        String tokenizer = arg(args, "--tokenizer", "");
        String device = arg(args, "--device", "cuda");
        String builtinDir = arg(args, "--builtin-dir", "");
        String outDir = arg(args, "--out-dir", "tests/tmp/phase6");
        String report = arg(args, "--report", "");

        Path root = Paths.get(outDir).toAbsolutePath().normalize();
        deleteTree(root);
        Files.createDirectories(root);
        HostProcessManager manager = null;
        HostClient c = null;
        try {
            Path serena = Paths.get(builtinDir, "serena");
            byte[] spk0 = Files.readAllBytes(serena.resolve("ref.spk"));
            byte[] rvq0 = Files.readAllBytes(serena.resolve("ref.rvq"));
            String txt0 = new String(Files.readAllBytes(serena.resolve("ref.txt")), StandardCharsets.UTF_8);
            manager = new HostProcessManager(exe, dll, talker, tokenizer, device, "russian",
                    root.resolve("logs/phase6_host").toString(), 1);
            long t0 = System.nanoTime();
            c = manager.start();
            c.waitReady(300000L);
            MEASUREMENTS.put("readyMs", Long.valueOf((System.nanoTime() - t0) / 1_000_000L));

            Map<String, Object> reg = c.registerVoice("serena", spk0, rvq0, txt0, "Serena", null);
            check("host.register_builtin", "VOICE_REGISTERED".equals(reg.get("type")));

            HostClient.SynthResult refSynth = c.synthesize(REF_TEXT, "serena", "russian", Long.valueOf(43L), null,
                    120000L);
            boolean refOk = refSynth.terminal != null && "SYNTHESIS_COMPLETED".equals(refSynth.terminal.get("type"))
                    && countEos(refSynth.frames) == 1 && totalSamples(refSynth.frames) > 0;
            check("reference.synthesize", refOk, refSynth.terminal);
            Path wav = writeWav(root.resolve("reference.wav"), refSynth.frames);

            Map<String, Object> vbody = new LinkedHashMap<String, Object>();
            vbody.put("type", "VALIDATE_AUDIO");
            vbody.put("audioPath", wav.toString());
            Map<String, Object> vreply = c.request(vbody, "AUDIO_VALIDATION_RESULT", 60000L);
            boolean validateOk = Boolean.TRUE.equals(vreply.get("ok"));
            check("studio.validate_wav", validateOk, vreply.get("metrics"));
            MEASUREMENTS.put("validation", vreply.get("metrics"));

            long tExtract = System.nanoTime();
            HostClient.SynthResult ext = c.extractVoice("custom_testvoice", wav.toString(), REF_TEXT, 180000L);
            long extractWallMs = (System.nanoTime() - tExtract) / 1_000_000L;
            boolean extOk = ext.terminal != null && "EXTRACT_VOICE_COMPLETE".equals(ext.terminal.get("type"));
            check("studio.extract_voice", extOk, ext.terminal == null ? null : ext.terminal.get("code"));
            if (!extOk) {
                throw new IOException("extraction failed: " + ext.terminal);
            }
            byte[] spk = Base64.getDecoder().decode(str(ext.terminal, "spkBase64", ""));
            byte[] rvq = Base64.getDecoder().decode(str(ext.terminal, "rvqBase64", ""));
            int frames = (int) dbl(ext.terminal, "frames", 0.0D);
            int codebooks = (int) dbl(ext.terminal, "numCodebooks", 16.0D);
            CustomVoiceMeta meta = new CustomVoiceMeta();
            meta.id = "custom_testvoice";
            meta.displayName = "Test Voice";
            meta.refText = REF_TEXT;
            meta.frames = frames;
            meta.numCodebooks = codebooks;
            meta.durationSec = dbl(ext.terminal, "durationSec", 0.0D);
            meta.extractMs = dbl(ext.terminal, "extractMs", 0.0D);
            CustomVoiceProfile profile = new CustomVoiceProfile(meta, spk, rvq, REF_TEXT);

            CustomVoiceStore storeA = new CustomVoiceStore(root.resolve("voicesA"));
            storeA.save(profile);
            CustomVoiceProfile reloaded = storeA.load("custom_testvoice");
            check("store.custom_voice_roundtrip", reloaded.spk.length == 8192 && reloaded.rvq.length == rvq.length
                    && reloaded.meta.frames == frames && REF_TEXT.equals(reloaded.refText)
                    && "Test Voice".equals(reloaded.meta.displayName));

            Map<String, Object> regCustom = c.registerVoice("custom_testvoice", spk, rvq, REF_TEXT, "Test Voice",
                    Integer.valueOf(frames));
            check("host.register_custom", "VOICE_REGISTERED".equals(regCustom.get("type")), regCustom);
            HostClient.SynthResult customSynth = c.synthesize("Привет! Это тестовый голос.", "custom_testvoice",
                    "russian", Long.valueOf(43L), null, 120000L);
            check("host.synthesize_custom", customSynth.terminal != null
                    && "SYNTHESIS_COMPLETED".equals(customSynth.terminal.get("type"))
                    && totalSamples(customSynth.frames) > 0, customSynth.terminal);

            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("frames", Integer.valueOf(frames));
            m.put("numCodebooks", Integer.valueOf(codebooks));
            m.put("spkBytes", Integer.valueOf(spk.length));
            m.put("rvqBytes", Integer.valueOf(rvq.length));
            m.put("extractMs", Double.valueOf(dbl(ext.terminal, "extractMs", 0.0D)));
            m.put("extractWallMs", Long.valueOf(extractWallMs));
            m.put("durationSec", Double.valueOf(dbl(ext.terminal, "durationSec", 0.0D)));
            MEASUREMENTS.put("customVoice", m);

            Path voiceZip = root.resolve("voice-pack.zip");
            VoicePack.export(voiceZip, reloaded);
            VoicePack.Pack pack = VoicePack.read(voiceZip);
            check("voicepack.read", "custom_testvoice".equals(pack.profile.meta.id)
                    && pack.profile.spk.length == 8192 && pack.profile.rvq.length == rvq.length);
            Set<String> reserved = new HashSet<String>(Arrays.asList("serena", "vivian", "uncle_fu", "ryan", "aiden",
                    "ono_anna", "sohee", "eric", "dylan"));
            CustomVoiceStore storeB = new CustomVoiceStore(root.resolve("voicesB"));
            boolean reservedRejected = false;
            try {
                VoicePack.apply(pack, storeB, true, Collections.singleton("custom_testvoice"));
            } catch (IOException expected) {
                reservedRejected = true;
            }
            check("voicepack.reserved_builtin_rejected", reservedRejected && !storeB.exists("custom_testvoice"));
            boolean packImported = VoicePack.apply(pack, storeB, false, reserved);
            boolean packSkipped = !VoicePack.apply(pack, storeB, false, reserved);
            check("voicepack.import_skip_conflict", packImported && packSkipped && storeB.exists("custom_testvoice"));
            CustomVoiceProfile imported = storeB.load("custom_testvoice");
            Map<String, Object> regImported = c.registerVoice(imported.meta.id, imported.spk, imported.rvq,
                    imported.refText, imported.meta.displayName, Integer.valueOf(imported.meta.frames));
            HostClient.SynthResult importedSynth = c.synthesize("Привет! Проверка импортированного голоса.",
                    "custom_testvoice", "russian", Long.valueOf(43L), null, 120000L);
            check("voicepack.imported_voice_works", "VOICE_REGISTERED".equals(regImported.get("type"))
                    && importedSynth.terminal != null
                    && "SYNTHESIS_COMPLETED".equals(importedSynth.terminal.get("type")));

            String serverKey = "multiplayer:phase6.example";
            UUID playerId = UUID.fromString("33333333-3333-3333-3333-333333333333");
            ProfileStore serversA = new ProfileStore(root.resolve("serversA"));
            ServerProfile spA = serversA.loadOrCreate(serverKey, "Phase 6 Test Server", "multiplayer");
            PlayerProfile pp = spA.getOrCreate(playerId, "Алиса");
            pp.voiceId = "custom_testvoice";
            pp.volume = 0.8D;
            serversA.save(spA);
            Path bundleZip = root.resolve("profile-bundle.zip");
            ProfileBundle.export(bundleZip, spA, Collections.singletonList(reloaded));
            ProfileBundle.Bundle bundle = ProfileBundle.read(bundleZip);
            check("bundle.read", serverKey.equals(bundle.profile.serverKey) && bundle.voices.size() == 1
                    && "custom_testvoice".equals(bundle.voices.get(0).meta.id) && bundle.includesVoices);

            ProfileStore serversB = new ProfileStore(root.resolve("serversB"));
            CustomVoiceStore voicesB = new CustomVoiceStore(root.resolve("voicesBundleB"));
            ProfileBundle.ImportResult fresh = ProfileBundle.apply(bundle, serversB, voicesB,
                    new ProfileBundle.ImportOptions(), reserved);
            check("bundle.import_fresh", fresh.serverWritten && fresh.voicesImported.contains("custom_testvoice")
                    && "custom_testvoice".equals(serversB.load(serverKey).get(playerId).voiceId)
                    && voicesB.exists("custom_testvoice"));

            ServerProfile modified = serversB.load(serverKey);
            modified.get(playerId).voiceId = "serena";
            modified.get(playerId).volume = 0.5D;
            serversB.save(modified);
            ProfileBundle.ImportOptions keep = new ProfileBundle.ImportOptions();
            keep.replaceExistingProfile = false;
            keep.overwriteExistingVoices = false;
            ProfileBundle.ImportResult skipped = ProfileBundle.apply(bundle, serversB, voicesB, keep, reserved);
            check("bundle.import_keep_conflicts", skipped.serverSkipped && skipped.voicesSkipped.contains("custom_testvoice")
                    && "serena".equals(serversB.load(serverKey).get(playerId).voiceId));

            ProfileBundle.ImportOptions replace = new ProfileBundle.ImportOptions();
            replace.replaceExistingProfile = true;
            replace.overwriteExistingVoices = true;
            ProfileBundle.ImportResult overwritten = ProfileBundle.apply(bundle, serversB, voicesB, replace, reserved);
            check("bundle.import_replace", overwritten.serverWritten && overwritten.voicesOverwritten.contains("custom_testvoice")
                    && "custom_testvoice".equals(serversB.load(serverKey).get(playerId).voiceId)
                    && Math.abs(serversB.load(serverKey).get(playerId).volume - 0.8D) < 1e-9);

            Path settingsZip = root.resolve("profile-settings.zip");
            ProfileBundle.export(settingsZip, spA, Collections.<CustomVoiceProfile>emptyList());
            ProfileBundle.Bundle settings = ProfileBundle.read(settingsZip);
            check("bundle.settings_only", !settings.includesVoices && settings.voices.isEmpty()
                    && serverKey.equals(settings.profile.serverKey));

            Map<String, byte[]> evilEntries = new LinkedHashMap<String, byte[]>();
            evilEntries.put("../evil.txt", "x".getBytes(StandardCharsets.UTF_8));
            Path evilZip = root.resolve("evil.zip");
            ZipUtil.write(evilZip, evilEntries);
            boolean bundleReject = false;
            boolean packReject = false;
            try {
                ProfileBundle.read(evilZip);
            } catch (IOException expected) {
                bundleReject = true;
            }
            try {
                VoicePack.read(evilZip);
            } catch (IOException expected) {
                packReject = true;
            }
            check("zip.traversal_rejected", bundleReject && packReject);

            if (report != null && !report.isEmpty()) {
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("checks", CHECKS);
                out.put("measurements", MEASUREMENTS);
                out.put("ok", Boolean.valueOf(FAILURES.isEmpty()));
                Path rp = Paths.get(report).toAbsolutePath();
                if (rp.getParent() != null) {
                    Files.createDirectories(rp.getParent());
                }
                Files.write(rp, (Json.stringify(out) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            try {
                if (c != null) {
                    c.shutdown(3000L);
                }
            } catch (Exception ignored) {
                // ignore
            }
            try {
                if (manager != null) {
                    manager.stop(4000L);
                }
            } catch (Exception ignored) {
                // ignore
            }
        }
        System.out.println("PHASE6_CYCLE_TEST passed=" + (CHECKS.size() - FAILURES.size()) + " failed=" + FAILURES.size());
        if (!FAILURES.isEmpty()) {
            System.out.println("FAILURES: " + FAILURES);
            System.exit(1);
        }
    }
}
