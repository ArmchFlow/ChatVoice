package dev.chatvoice.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.chatvoice.core.audio.WavValidator;
import dev.chatvoice.core.chat.ServerChatParser;
import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.model.ModelManifest;
import dev.chatvoice.core.model.PlayerProfile;
import dev.chatvoice.core.model.ServerIdentity;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.net.ResumableDownload;
import dev.chatvoice.core.profile.ProfileBundle;
import dev.chatvoice.core.profile.ProfileStore;
import dev.chatvoice.core.speech.ChatTextFilter;
import dev.chatvoice.core.storage.ChatVoiceStorage;
import dev.chatvoice.core.util.ZipUtil;
import dev.chatvoice.core.voice.CustomVoiceMeta;
import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.core.voice.VoicePack;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Dependency-free Java 8 self-test for common-core (run on an actual JDK 8). */
public final class CoreSelfTest {
    private static int passed;
    private static final List<String> failures = new ArrayList<String>();

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failures.add(name);
            System.out.println("FAIL " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        // JSON codec
        Map<String, Object> obj = new LinkedHashMap<String, Object>();
        obj.put("text", "Привет, \"мир\"!\n\t\\ / \u0001");
        obj.put("n", Long.valueOf(9007199254740991L));
        obj.put("neg", Long.valueOf(-42L));
        obj.put("f", Double.valueOf(1.25D));
        obj.put("b", Boolean.TRUE);
        obj.put("nil", null);
        List<Object> arr = new ArrayList<Object>();
        arr.add("x");
        arr.add(Long.valueOf(7L));
        obj.put("arr", arr);
        String json = Json.stringify(obj);
        Object parsed = Json.parse(json);
        Map<?, ?> pm = (Map<?, ?>) parsed;
        check("json.roundtrip_string", "Привет, \"мир\"!\n\t\\ / \u0001".equals(pm.get("text")));
        check("json.int", ((Number) pm.get("n")).longValue() == 9007199254740991L);
        check("json.negative", ((Number) pm.get("neg")).longValue() == -42L);
        check("json.double", Math.abs(((Number) pm.get("f")).doubleValue() - 1.25D) < 1e-12);
        check("json.bool_null", Boolean.TRUE.equals(pm.get("b")) && pm.containsKey("nil") && pm.get("nil") == null);
        check("json.array", ((List<?>) pm.get("arr")).size() == 2 && "x".equals(((List<?>) pm.get("arr")).get(0)));

        // Server identity isolation
        String a = ServerIdentity.multiplayerKey("Play.Example.COM:25565/");
        String b = ServerIdentity.multiplayerKey("play.example.com:25565");
        String c = ServerIdentity.multiplayerKey("play.example.com:25566");
        String sp = ServerIdentity.singleplayerKey(" My World ");
        check("identity.normalize", a.equals(b));
        check("identity.port_isolated", !a.equals(c));
        check("identity.singleplayer", sp.equals("singleplayer:my world") && "singleplayer".equals(ServerIdentity.kindOf(sp)));
        check("identity.filename", ServerIdentity.fileNameFor(a).equals(ServerIdentity.fileNameFor(b))
                && ServerIdentity.fileNameFor(a).length() == 45 && ServerIdentity.fileNameFor(a).endsWith(".json"));

        Path root = Files.createTempDirectory("chatvoice_core_test_");
        try {
            ProfileStore store = new ProfileStore(root.resolve("servers"));
            UUID u1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID u2 = UUID.fromString("22222222-2222-2222-2222-222222222222");

            ServerProfile sa = store.loadOrCreate(a, "Test Server A", "multiplayer");
            PlayerProfile p1 = sa.getOrCreate(u1, "Алиса");
            p1.voiceId = "serena-warm";
            p1.volume = 1.5D;
            p1.enabled = false;
            p1.lastSeenEpochMs = 123456789L;
            PlayerProfile p2 = sa.getOrCreate(u2, "Bob");
            p2.voiceId = "";
            p2.volume = 0.4D;
            store.save(sa);

            ServerProfile sb = store.loadOrCreate(c, "Test Server B", "multiplayer");
            sb.getOrCreate(u1, "Алиса").voiceId = "fonzik";
            store.save(sb);

            ServerProfile ssp = store.loadOrCreate(sp, "My World", "singleplayer");
            ssp.getOrCreate(u1, "Player").voiceId = "vivian";
            store.save(ssp);

            check("store.files", Files.isRegularFile(store.fileFor(a)) && Files.isRegularFile(store.fileFor(c))
                    && Files.isRegularFile(store.fileFor(sp)) && !Files.exists(store.fileFor(a).resolveSibling(
                    store.fileFor(a).getFileName().toString() + ".tmp")));

            ServerProfile ra = store.load(ServerIdentity.multiplayerKey("play.example.com:25565/"));
            PlayerProfile rp1 = ra.get(u1);
            check("store.reload_uuid", rp1 != null && "Алиса".equals(rp1.lastName)
                    && "serena-warm".equals(rp1.voiceId) && rp1.enabled == false
                    && Math.abs(rp1.volume - 1.5D) < 1e-9 && rp1.lastSeenEpochMs == 123456789L);
            PlayerProfile rp2 = ra.get(u2);
            check("profile.default_voice_fallback", rp2 != null && rp2.usesDefaultVoice());
            check("profile.isolation", "fonzik".equals(store.load(c).get(u1).voiceId)
                    && "vivian".equals(store.load(sp).get(u1).voiceId)
                    && "serena-warm".equals(store.load(a).get(u1).voiceId));
            check("profile.search", ra.findByName("боб") == null && ra.findByName("Bob") != null
                    && ra.playersNamed("ал").size() == 1 && ra.playersNamed("").size() == 2);
            check("profile.schema", ra.schemaVersion == ServerProfile.SCHEMA_VERSION);
            check("store.list_all", store.loadAll().size() == 3);

            // Future schema must be rejected, not silently overwritten.
            Path future = store.fileFor("multiplayer:future.example");
            Files.write(future, ("{\"schemaVersion\":99,\"serverKey\":\"multiplayer:future.example\",\"players\":[]}")
                    .getBytes(StandardCharsets.UTF_8));
            boolean rejected = false;
            try {
                store.load("multiplayer:future.example");
            } catch (java.io.IOException expected) {
                rejected = expected.getMessage() != null && expected.getMessage().contains("schema");
            }
            check("store.future_schema_rejected", rejected);

            Path corrupt = store.fileFor("multiplayer:corrupt.example");
            Files.write(corrupt, "not-json".getBytes(StandardCharsets.UTF_8));
            boolean corruptReported = false;
            try {
                store.load("multiplayer:corrupt.example");
            } catch (java.io.IOException expected) {
                corruptReported = true;
            }
            check("store.corrupt_reported", corruptReported);

            // Update preserves other fields and replaces atomically.
            ra.get(u2).voiceId = "serena";
            store.save(ra);
            check("store.update", "serena".equals(store.load(a).get(u2).voiceId)
                    && "serena-warm".equals(store.load(a).get(u1).voiceId));
        } finally {
            deleteTree(root);
        }

        // Phase 6: custom voice store, voice packs and server profile bundles.
        Path workspace = Files.createTempDirectory("chatvoice_core_test6_");
        try {
            CustomVoiceStore voices = new CustomVoiceStore(workspace.resolve("voices/custom"));
            final String refA = "Привет! Это тестовый голос для ChatVoice.";
            CustomVoiceProfile vp = makeVoice("custom_aaaa1111", "Тестовый голос", refA, 10);
            voices.save(vp);
            CustomVoiceProfile loaded = voices.load("custom_aaaa1111");
            check("voice.store_roundtrip", "Тестовый голос".equals(loaded.meta.displayName)
                    && loaded.meta.frames == 10 && loaded.spk.length == 8192 && loaded.rvq.length == 220
                    && refA.equals(loaded.refText) && loaded.meta.spkSha256.length() == 64
                    && loaded.meta.rvqSha256.length() == 64 && loaded.meta.createdAtEpochMs > 0L);
            check("voice.store_list", voices.list().size() == 1 && voices.exists("custom_aaaa1111"));
            check("voice.transcript_normalize",
                    "хвои. Перекликались птицы, а под ногами.".equals(CustomVoiceStore.normalizeTranscript(
                            "хвои.Перекликались   птицы ,а под ногами."))
                            && "Цена 3.14 руб. Ок!".equals(CustomVoiceStore.normalizeTranscript(
                            "  Цена 3.14 руб .  Ок! "))
                            && "".equals(CustomVoiceStore.normalizeTranscript(null)));
            voices.rename("custom_aaaa1111", "  Новое имя  ");
            check("voice.store_rename", "Новое имя".equals(voices.load("custom_aaaa1111").meta.displayName));

            boolean badTraversal = false;
            try {
                voices.load("../evil");
            } catch (IllegalArgumentException expected) {
                badTraversal = true;
            }
            check("voice.id_traversal_rejected", badTraversal);
            check("voice.id_validation", CustomVoiceStore.isValidVoiceId("custom_a-b.c")
                    && !CustomVoiceStore.isValidVoiceId("con") && !CustomVoiceStore.isValidVoiceId("a/b")
                    && !CustomVoiceStore.isValidVoiceId("..") && !CustomVoiceStore.isValidVoiceId("")
                    && !CustomVoiceStore.isValidVoiceId("voice id"));

            Path corruptDir = voices.root().resolve("custom_bad");
            Files.createDirectories(corruptDir);
            Files.write(corruptDir.resolve("voice.json"), "not-json".getBytes(StandardCharsets.UTF_8));
            boolean corruptLoadRejected = false;
            try {
                voices.load("custom_bad");
            } catch (IOException expected) {
                corruptLoadRejected = true;
            }
            List<CustomVoiceMeta> afterCorrupt = voices.list();
            boolean corruptListed = false;
            for (CustomVoiceMeta m : afterCorrupt) {
                if ("custom_bad".equals(m.id)) {
                    corruptListed = true;
                }
            }
            check("voice.corrupt_skipped", afterCorrupt.size() == 1 && !corruptListed && corruptLoadRejected);

            boolean badSpk = false;
            try {
                CustomVoiceProfile bad = makeVoice("custom_badspk", "Bad", "hello", 10);
                bad = new CustomVoiceProfile(bad.meta, new byte[10], bad.rvq, bad.refText);
                voices.save(bad);
            } catch (IOException expected) {
                badSpk = true;
            }
            check("voice.invalid_spk_rejected", badSpk);
            check("voice.delete", voices.delete("custom_aaaa1111") && !voices.exists("custom_aaaa1111")
                    && !voices.delete("custom_aaaa1111"));

            // Single-voice ZIP pack.
            CustomVoiceProfile vp2 = makeVoice("custom_bbbb2222", "Пак", "Привет, это голос из пака.", 12);
            Path packZip = workspace.resolve("voice.zip");
            VoicePack.export(packZip, vp2);
            VoicePack.Pack pack = VoicePack.read(packZip);
            check("voicepack.read", "custom_bbbb2222".equals(pack.profile.meta.id)
                    && "Пак".equals(pack.profile.meta.displayName) && pack.profile.rvq.length == 12 * 22);
            Set<String> noReserved = new HashSet<String>();
            Set<String> reserved = new HashSet<String>();
            reserved.add("custom_bbbb2222");
            boolean reservedRejected = false;
            CustomVoiceStore voices2 = new CustomVoiceStore(workspace.resolve("voices2"));
            try {
                VoicePack.apply(pack, voices2, true, reserved);
            } catch (IOException expected) {
                reservedRejected = true;
            }
            check("voicepack.reserved_rejected", reservedRejected && !voices2.exists("custom_bbbb2222"));
            boolean first = VoicePack.apply(pack, voices2, false, noReserved);
            boolean second = VoicePack.apply(pack, voices2, false, noReserved);
            boolean third = VoicePack.apply(pack, voices2, true, noReserved);
            check("voicepack.apply", first && !second && third && voices2.exists("custom_bbbb2222"));

            Map<String, byte[]> evilEntries = new LinkedHashMap<String, byte[]>();
            evilEntries.put("../evil.txt", "x".getBytes(StandardCharsets.UTF_8));
            Path evilZip = workspace.resolve("evil.zip");
            ZipUtil.write(evilZip, evilEntries);
            boolean evilRejected = false;
            try {
                VoicePack.read(evilZip);
            } catch (IOException expected) {
                evilRejected = true;
            }
            boolean evilRejected2 = false;
            try {
                ProfileBundle.read(evilZip);
            } catch (IOException expected) {
                evilRejected2 = true;
            }
            check("zip.traversal_rejected", evilRejected && evilRejected2);

            // Server profile bundle export/import.
            String serverKey = "multiplayer:test.example";
            UUID u1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
            ProfileStore storeA = new ProfileStore(workspace.resolve("servers_a"));
            ServerProfile spA = storeA.loadOrCreate(serverKey, "Test Server", "multiplayer");
            spA.getOrCreate(u1, "Алиса").voiceId = "custom_bbbb2222";
            storeA.save(spA);
            Path bundleZip = workspace.resolve("bundle.zip");
            ProfileBundle.export(bundleZip, spA, Collections.singletonList(vp2));
            ProfileBundle.Bundle bundle = ProfileBundle.read(bundleZip);
            check("bundle.read", serverKey.equals(bundle.profile.serverKey) && bundle.voices.size() == 1
                    && "custom_bbbb2222".equals(bundle.voices.get(0).meta.id) && bundle.includesVoices
                    && "Алиса".equals(bundle.profile.get(u1).lastName));

            ProfileStore storeB = new ProfileStore(workspace.resolve("servers_b"));
            CustomVoiceStore voicesB = new CustomVoiceStore(workspace.resolve("voices_b"));
            ProfileBundle.ImportResult r1 = ProfileBundle.apply(bundle, storeB, voicesB,
                    new ProfileBundle.ImportOptions(), noReserved);
            check("bundle.import_fresh", r1.serverWritten && !r1.serverSkipped
                    && r1.voicesImported.contains("custom_bbbb2222") && storeB.exists(serverKey)
                    && voicesB.exists("custom_bbbb2222"));

            ServerProfile storedB = storeB.load(serverKey);
            storedB.getOrCreate(u1, "Алиса").voiceId = "serena";
            storeB.save(storedB);
            ProfileBundle.ImportOptions skip = new ProfileBundle.ImportOptions();
            skip.replaceExistingProfile = false;
            skip.overwriteExistingVoices = false;
            Path oldVoiceDir = voicesB.dirFor("custom_bbbb2222");
            byte[] oldSpk = voicesB.load("custom_bbbb2222").spk;
            ProfileBundle.ImportResult r2 = ProfileBundle.apply(bundle, storeB, voicesB, skip, noReserved);
            check("bundle.import_skip_conflicts", r2.serverSkipped && !r2.serverWritten
                    && r2.voicesSkipped.contains("custom_bbbb2222") && "serena".equals(storeB.load(serverKey).get(u1).voiceId)
                    && Files.isDirectory(oldVoiceDir) && oldSpk.length == 8192);

            ProfileBundle.ImportOptions replace = new ProfileBundle.ImportOptions();
            replace.replaceExistingProfile = true;
            replace.overwriteExistingVoices = true;
            ProfileBundle.ImportResult r3 = ProfileBundle.apply(bundle, storeB, voicesB, replace, noReserved);
            check("bundle.import_replace", r3.serverWritten && !r3.serverSkipped
                    && r3.voicesOverwritten.contains("custom_bbbb2222")
                    && "custom_bbbb2222".equals(storeB.load(serverKey).get(u1).voiceId));

            Path settingsZip = workspace.resolve("settings.zip");
            ProfileBundle.export(settingsZip, spA, Collections.<CustomVoiceProfile>emptyList());
            ProfileBundle.Bundle settingsBundle = ProfileBundle.read(settingsZip);
            check("bundle.settings_only", !settingsBundle.includesVoices && settingsBundle.voices.isEmpty());

            boolean bundleReserved = false;
            CustomVoiceStore freshVoices = new CustomVoiceStore(workspace.resolve("voices_reserved"));
            try {
                ProfileBundle.apply(bundle, new ProfileStore(workspace.resolve("servers_reserved")),
                        freshVoices, new ProfileBundle.ImportOptions(), reserved);
            } catch (IOException expected) {
                bundleReserved = true;
            }
            check("bundle.reserved_voice_rejected", bundleReserved && !freshVoices.exists("custom_bbbb2222"));

            Map<String, byte[]> futureManifest = new LinkedHashMap<String, byte[]>();
            futureManifest.put("manifest.json", "{\"format\":\"chatvoice-profile-bundle\",\"formatVersion\":2}"
                    .getBytes(StandardCharsets.UTF_8));
            Path futureZip = workspace.resolve("future.zip");
            ZipUtil.write(futureZip, futureManifest);
            boolean futureRejected = false;
            try {
                ProfileBundle.read(futureZip);
            } catch (IOException expected) {
                futureRejected = expected.getMessage() != null && expected.getMessage().contains("version");
            }
            check("bundle.future_version_rejected", futureRejected);
        } finally {
            deleteTree(workspace);
        }

        // Phase 7 core: chat filter, model manifest, resumable downloader.
        check("filter.lengths", ChatTextFilter.shouldSpeak("Привет", 2, 500, Collections.<String>emptyList())
                && !ChatTextFilter.shouldSpeak("Я", 2, 500, Collections.<String>emptyList())
                && !ChatTextFilter.shouldSpeak("toolong", 2, 4, Collections.<String>emptyList()));
        List<String> blockedIn = new ArrayList<String>();
        blockedIn.add(" Мат ");
        blockedIn.add("мат");
        blockedIn.add("");
        blockedIn.add("спам");
        List<String> blockedNorm = ChatTextFilter.normalizeBlockedWords(blockedIn);
        check("filter.blocked_words", blockedNorm.size() == 2 && "Мат".equals(blockedNorm.get(0))
                && !ChatTextFilter.shouldSpeak("тут МАТ внутри", 2, 500, blockedNorm)
                && ChatTextFilter.shouldSpeak("обычный чат", 2, 500, blockedNorm));

        // Portable storage bootstrap, layout and model folder scan (Java 8).
        String oldHome = System.getProperty("chatvoice.storageHome");
        String oldData = System.getProperty("chatvoice.dataDir");
        String oldModels = System.getProperty("chatvoice.modelsDir");
        Path storageTmp = Files.createTempDirectory("chatvoice_core_storage_");
        try {
            System.setProperty("chatvoice.storageHome", storageTmp.toString());
            System.clearProperty("chatvoice.dataDir");
            System.clearProperty("chatvoice.modelsDir");
            ChatVoiceStorage st = ChatVoiceStorage.load();
            Path defData = storageTmp.resolve("data").toAbsolutePath().normalize();
            check("storage.default_layout", st.dataDir().equals(defData)
                    && st.modelsDir().equals(defData.resolve("models")));
            Path std = st.modelsDir().resolve(ChatVoiceStorage.QWEN_SUBDIR);
            Files.createDirectories(std);
            Files.write(std.resolve(ChatVoiceStorage.TALKER_FILE), new byte[] {1, 2, 3});
            Files.write(std.resolve(ChatVoiceStorage.TOKENIZER_FILE), new byte[] {4, 5});
            check("storage.qwen_layout", st.qwenFile(ChatVoiceStorage.TALKER_FILE).equals(std.resolve(ChatVoiceStorage.TALKER_FILE))
                    && st.qwenDir().equals(std));
            Path customData = storageTmp.resolve("customdata");
            Path customModels = storageTmp.resolve("custommodels");
            Path flat = customModels.resolve("flat");
            Files.createDirectories(flat);
            Files.write(flat.resolve(ChatVoiceStorage.TALKER_FILE), new byte[] {7});
            Files.write(flat.resolve(ChatVoiceStorage.TOKENIZER_FILE), new byte[] {8});
            st.setDataDir(customData.toString());
            st.setModelsDir(flat.toString());
            st.save();
            ChatVoiceStorage st2 = ChatVoiceStorage.load();
            check("storage.persist_bootstrap", st2.dataDir().equals(customData.toAbsolutePath().normalize())
                    && st2.modelsDir().equals(flat.toAbsolutePath().normalize())
                    && st2.qwenDir().equals(flat));
            Path parent = storageTmp.resolve("parent");
            Path child = parent.resolve("some-model");
            Path std2 = parent.resolve(ChatVoiceStorage.QWEN_SUBDIR);
            Files.createDirectories(std2);
            Files.write(std2.resolve(ChatVoiceStorage.TALKER_FILE), new byte[] {1});
            Files.write(std2.resolve(ChatVoiceStorage.TOKENIZER_FILE), new byte[] {2});
            Files.createDirectories(child);
            Files.write(child.resolve(ChatVoiceStorage.TALKER_FILE), new byte[] {1});
            Files.write(child.resolve(ChatVoiceStorage.TOKENIZER_FILE), new byte[] {2});
            Path noModel = storageTmp.resolve("empty");
            Files.createDirectories(noModel);
            check("storage.scan_roots", ChatVoiceStorage.findQwenModelsRoot(parent).equals(parent)
                    && ChatVoiceStorage.findQwenModelsRoot(child).equals(child)
                    && ChatVoiceStorage.findQwenModelsRoot(noModel) == null);
            Path abc = storageTmp.resolve("abc.txt");
            Files.write(abc, "abc".getBytes(StandardCharsets.UTF_8));
            check("storage.sha256", ChatVoiceStorage.sha256(abc)
                    .equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        } finally {
            if (oldHome == null) System.clearProperty("chatvoice.storageHome");
            else System.setProperty("chatvoice.storageHome", oldHome);
            if (oldData == null) System.clearProperty("chatvoice.dataDir");
            else System.setProperty("chatvoice.dataDir", oldData);
            if (oldModels == null) System.clearProperty("chatvoice.modelsDir");
            else System.setProperty("chatvoice.modelsDir", oldModels);
            deleteTree(storageTmp);
        }

        String manifestJson = "{\"schemaVersion\":1,\"items\":["
                + "{\"id\":\"qwen-talker\",\"kind\":\"model\",\"path\":\"engine/installed-models/qwen/talker.gguf\","
                + "\"size\":2079448256,\"sha256\":\"de5ab0b516de7f6f6d04e9375e3a59a7b4e4ff714c5a898f89269588d2223596\","
                + "\"url\":\"\",\"license\":\"Apache-2.0\"},"
                + "{\"id\":\"whisper-binary\",\"kind\":\"asr-package\",\"path\":\"asr/whisper\",\"size\":5410599,"
                + "\"sha256\":\"00c4304b6be363a224a4b69829df49009f74131df8c3ce6a5878b89a11cd26ef\","
                + "\"url\":\"https://github.com/ggml-org/whisper.cpp/releases/download/v1.9.0/whisper-bin-x64.zip\","
                + "\"license\":\"MIT\",\"archivePrefix\":\"Release/\",\"files\":[\"whisper-cli.exe\",\"whisper.dll\"]}]}";
        ModelManifest manifest = ModelManifest.parse(manifestJson);
        check("manifest.parse", manifest.items.size() == 2 && manifest.find("qwen-talker") != null
                && manifest.find("whisper-binary") != null && manifest.find("whisper-binary").isPackage()
                && manifest.find("whisper-binary").files.size() == 2
                && "asr/whisper".equals(manifest.find("whisper-binary").path));
        boolean manifestFuture = false;
        try {
            ModelManifest.parse(manifestJson.replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        } catch (IOException expected) {
            manifestFuture = expected.getMessage() != null && expected.getMessage().contains("version");
        }
        boolean manifestUnsafe = false;
        try {
            ModelManifest.parse(manifestJson.replace("engine/installed-models/qwen/talker.gguf", "../evil.gguf"));
        } catch (IOException expected) {
            manifestUnsafe = true;
        }
        boolean manifestHttp = false;
        try {
            ModelManifest.parse(manifestJson.replace("https://github.com/", "http://github.com/"));
        } catch (IOException expected) {
            manifestHttp = true;
        }
        check("manifest.validation", manifestFuture && manifestUnsafe && manifestHttp);

        final byte[] data = new byte[150000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        final String dataHash = CustomVoiceStore.sha256Hex(data);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/file.bin", exchange -> {
            try {
                serveRange(exchange, data, true);
            } finally {
                exchange.close();
            }
        });
        server.createContext("/norange.bin", exchange -> {
            try {
                serveRange(exchange, data, false);
            } finally {
                exchange.close();
            }
        });
        server.start();
        Path dlRoot = Files.createTempDirectory("chatvoice_core_test7_");
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            Path part = dlRoot.resolve("a.part");
            Path target = dlRoot.resolve("a.bin");
            ResumableDownload.Outcome fresh = ResumableDownload.fetch(baseUrl + "/file.bin", part, target,
                    data.length, dataHash, null, null);
            check("download.fresh", fresh.status == ResumableDownload.Status.COMPLETED && Files.exists(target)
                    && !Files.exists(part) && Arrays.equals(Files.readAllBytes(target), data));

            Path fullPart = dlRoot.resolve("full.part");
            Path fullTarget = dlRoot.resolve("full.bin");
            Files.write(fullPart, data);
            ResumableDownload.Outcome offline = ResumableDownload.fetch("http://127.0.0.1:1/unused", fullPart,
                    fullTarget, data.length, dataHash, null, null);
            check("download.complete_part_no_network", offline.status == ResumableDownload.Status.COMPLETED
                    && Arrays.equals(Files.readAllBytes(fullTarget), data));

            Path resumePart = dlRoot.resolve("r.part");
            Path resumeTarget = dlRoot.resolve("r.bin");
            Files.write(resumePart, Arrays.copyOf(data, 50000));
            final long[] lastProgress = new long[] {-1L, -1L};
            ResumableDownload.Outcome resumed = ResumableDownload.fetch(baseUrl + "/file.bin", resumePart,
                    resumeTarget, data.length, dataHash, null, new ResumableDownload.Progress() {
                        @Override
                        public void onProgress(long downloaded, long total) {
                            lastProgress[0] = downloaded;
                            lastProgress[1] = total;
                        }
                    });
            check("download.resume_range", resumed.status == ResumableDownload.Status.COMPLETED
                    && Arrays.equals(Files.readAllBytes(resumeTarget), data)
                    && lastProgress[0] == data.length && lastProgress[1] == data.length);

            Path noRangePart = dlRoot.resolve("n.part");
            Path noRangeTarget = dlRoot.resolve("n.bin");
            Files.write(noRangePart, Arrays.copyOf(data, 40000));
            ResumableDownload.Outcome fallback = ResumableDownload.fetch(baseUrl + "/norange.bin", noRangePart,
                    noRangeTarget, data.length, dataHash, null, null);
            check("download.range_fallback", fallback.status == ResumableDownload.Status.COMPLETED
                    && Arrays.equals(Files.readAllBytes(noRangeTarget), data));

            Path pausePart = dlRoot.resolve("p.part");
            Path pauseTarget = dlRoot.resolve("p.bin");
            final boolean[] pauseFlag = new boolean[] {false};
            ResumableDownload.Outcome paused = ResumableDownload.fetch(baseUrl + "/file.bin", pausePart,
                    pauseTarget, data.length, dataHash, new ResumableDownload.Control() {
                        @Override
                        public boolean isPaused() {
                            return pauseFlag[0];
                        }

                        @Override
                        public boolean isCancelled() {
                            return false;
                        }
                    }, new ResumableDownload.Progress() {
                        @Override
                        public void onProgress(long downloaded, long total) {
                            if (downloaded >= 4096L) {
                                pauseFlag[0] = true;
                            }
                        }
                    });
            long pauseSize = Files.exists(pausePart) ? Files.size(pausePart) : -1L;
            check("download.pause_keeps_part", paused.status == ResumableDownload.Status.PAUSED
                    && pauseSize > 0L && pauseSize < data.length && !Files.exists(pauseTarget));
            ResumableDownload.Outcome resumedPause = ResumableDownload.fetch(baseUrl + "/file.bin", pausePart,
                    pauseTarget, data.length, dataHash, null, null);
            check("download.resume_after_pause", resumedPause.status == ResumableDownload.Status.COMPLETED
                    && Arrays.equals(Files.readAllBytes(pauseTarget), data));

            Path cancelPart = dlRoot.resolve("c.part");
            Path cancelTarget = dlRoot.resolve("c.bin");
            final boolean[] cancelFlag = new boolean[] {false};
            ResumableDownload.Outcome cancelled = ResumableDownload.fetch(baseUrl + "/file.bin", cancelPart,
                    cancelTarget, data.length, dataHash, new ResumableDownload.Control() {
                        @Override
                        public boolean isPaused() {
                            return false;
                        }

                        @Override
                        public boolean isCancelled() {
                            return cancelFlag[0];
                        }
                    }, new ResumableDownload.Progress() {
                        @Override
                        public void onProgress(long downloaded, long total) {
                            if (downloaded >= 4096L) {
                                cancelFlag[0] = true;
                            }
                        }
                    });
            check("download.cancel_removes_part", cancelled.status == ResumableDownload.Status.CANCELLED
                    && !Files.exists(cancelPart) && !Files.exists(cancelTarget));

            Path hashPart = dlRoot.resolve("h.part");
            Path hashTarget = dlRoot.resolve("h.bin");
            boolean hashFailed = false;
            try {
                ResumableDownload.fetch(baseUrl + "/file.bin", hashPart, hashTarget, data.length,
                        "0000000000000000000000000000000000000000000000000000000000000000", null, null);
            } catch (IOException expected) {
                hashFailed = expected.getMessage() != null && expected.getMessage().contains("SHA-256");
            }
            check("download.hash_mismatch", hashFailed && !Files.exists(hashPart) && !Files.exists(hashTarget));
        } finally {
            server.stop(0);
            deleteTree(dlRoot);
        }

        // Local WAV validation (works without Host) and server chat line parser.
        Path wavDir = Files.createTempDirectory("chatvoice_core_wav_");
        try {
            Path valid = wavDir.resolve("valid5.wav");
            writeTestWav(valid, 5.0D, 24000, 1, 16, 0.2D, false);
            WavValidator.Result vr = WavValidator.validate(valid);
            check("wav.valid_5s", vr.ok && "WAV PCM16".equals(vr.sourceFormat)
                    && vr.sourceSampleRate == 24000 && vr.sourceChannels == 1
                    && Math.abs(vr.durationSeconds - 5.0D) < 0.05D
                    && Math.abs(vr.peak - 0.2D) < 0.02D && vr.rms > 0.05D && vr.rms < 0.2D);
            Path shortWav = wavDir.resolve("short.wav");
            writeTestWav(shortWav, 1.0D, 24000, 1, 16, 0.2D, false);
            Path silent = wavDir.resolve("silent.wav");
            writeTestWav(silent, 5.0D, 24000, 1, 16, 0.0D, false);
            Path clipped = wavDir.resolve("clipped.wav");
            writeTestWav(clipped, 5.0D, 24000, 1, 16, 2.0D, false);
            WavValidator.Result srt = WavValidator.validate(shortWav);
            WavValidator.Result sil = WavValidator.validate(silent);
            WavValidator.Result clp = WavValidator.validate(clipped);
            check("wav.reject_cases", !srt.ok && "TOO_SHORT".equals(srt.code)
                    && !sil.ok && "SILENT".equals(sil.code)
                    && !clp.ok && "HEAVY_CLIPPING".equals(clp.code));
            Path stereo16 = wavDir.resolve("stereo16k.wav");
            writeTestWav(stereo16, 5.0D, 16000, 2, 16, 0.2D, false);
            WavValidator.Result st = WavValidator.validate(stereo16);
            check("wav.stereo_16k", st.ok && st.sourceSampleRate == 16000 && st.sourceChannels == 2
                    && Math.abs(st.durationSeconds - 5.0D) < 0.05D);
            Path pcm8 = wavDir.resolve("pcm8.wav");
            writeTestWav(pcm8, 5.0D, 24000, 1, 8, 0.2D, true);
            WavValidator.Result w8 = WavValidator.validate(pcm8);
            check("wav.unsupported_8bit", !w8.ok && "UNSUPPORTED_AUDIO_FORMAT".equals(w8.code));
            Path long31 = wavDir.resolve("long31.wav");
            writeTestWav(long31, 31.0D, 8000, 1, 16, 0.2D, false);
            WavValidator.Result w31 = WavValidator.validate(long31);
            Path long61 = wavDir.resolve("long61.wav");
            writeTestWav(long61, 61.0D, 8000, 1, 16, 0.2D, false);
            WavValidator.Result w61 = WavValidator.validate(long61);
            check("wav.long_trim_warning", w31.ok && w61.ok && hasWarning(w31, "LONG")
                    && hasWarning(w61, "TOO_LONG") && !hasError(w61));
        } finally {
            deleteTree(wavDir);
        }
        List<String> known = new ArrayList<String>();
        known.add("Armch_Flow");
        known.add("Friend");
        ServerChatParser.Parsed p1 = ServerChatParser.parse("<Armch_Flow> test", known);
        ServerChatParser.Parsed p2 = ServerChatParser.parse("[MVP+] armch_flow: hello", known);
        ServerChatParser.Parsed p3 = ServerChatParser.parse("[VIP] Friend \u00bb hi there", known);
        ServerChatParser.Parsed p4 = ServerChatParser.parse("[System] [CHAT] <Armch_Flow> hello", known);
        check("chat.parse_formats", p1 != null && "Armch_Flow".equals(p1.name) && "test".equals(p1.text)
                && p2 != null && "hello".equals(p2.text) && p3 != null && "Friend".equals(p3.name)
                && "hi there".equals(p3.text) && p4 != null && "hello".equals(p4.text));
        check("chat.reject_system", ServerChatParser.parse("Armch_Flow \u0437\u0430\u0448\u0435\u043b \u043d\u0430 \u0441\u0435\u0440\u0432\u0435\u0440", known) == null
                && ServerChatParser.parse("Hey! Sorry: you can't break that block here.", known) == null
                && ServerChatParser.parse("<Unknown> test", known) == null);
        ServerChatParser.Parsed guild = ServerChatParser.parse("Guild > [MVP+] Friend: guild hello", known);
        ServerChatParser.Parsed party = ServerChatParser.parse("Party > [VIP] Armch_Flow \u00bb party hi", known);
        ServerChatParser.Parsed officer = ServerChatParser.parse("Officer > [MVP+] armch_flow: officer msg", known);
        ServerChatParser.Parsed pepeland = ServerChatParser.parse("Friend: \u043f\u0440\u0438\u0432\u0435\u0442", known);
        ServerChatParser.Parsed formatted = ServerChatParser.parse(
                "\u00a7a[MVP\u00a76+\u00a7a] \u00a7bArmch_Flow\u00a7f: \u00a77hi", known);
        check("chat.universal_formats", guild != null && "Friend".equals(guild.name)
                && "guild hello".equals(guild.text) && party != null && "party hi".equals(party.text)
                && officer != null && "Armch_Flow".equals(officer.name)
                && "officer msg".equals(officer.text) && pepeland != null
                && "\u043f\u0440\u0438\u0432\u0435\u0442".equals(pepeland.text) && formatted != null
                && "Armch_Flow".equals(formatted.name) && "hi".equals(formatted.text));
        check("chat.reject_system_extra", ServerChatParser.parse("Guild > Friend joined the game", known) == null
                && ServerChatParser.parse("Party > [VIP] Armch_Flow left the game", known) == null
                && ServerChatParser.parse("Friend \u0437\u0430\u0448\u0451\u043b \u043d\u0430 \u0441\u0435\u0440\u0432\u0435\u0440", known) == null);
        ServerChatParser.Parsed unknownStrict = ServerChatParser.parse("<Unknown> test", known);
        ServerChatParser.Parsed unknownLenient = ServerChatParser.parse("<Unknown> test", known, true);
        ServerChatParser.Parsed unknownTagged = ServerChatParser.parse("Guild > [MVP+] NewPlayer: hi", known, true);
        check("chat.fallback_unknown", unknownStrict == null && unknownLenient != null
                && !unknownLenient.known && "Unknown".equals(unknownLenient.name)
                && unknownTagged != null && !unknownTagged.known && "NewPlayer".equals(unknownTagged.name)
                && ServerChatParser.parse("Sorry: you can't do that", known, true) == null);

        System.out.println("CORE_SELF_TEST passed=" + passed + " failed=" + failures.size());
        if (!failures.isEmpty()) {
            System.out.println("FAILURES: " + failures);
            System.exit(1);
            return;
        }
    }

    private static void serveRange(HttpExchange exchange, byte[] data, boolean supportsRange) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        int start = 0;
        if (supportsRange && range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    start = Integer.parseInt(spec.substring(0, dash).trim());
                } catch (NumberFormatException ignored) {
                    start = 0;
                }
            }
            if (start < 0 || start > data.length) {
                start = data.length;
            }
        }
        int length = data.length - start;
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        if (supportsRange && range != null) {
            exchange.getResponseHeaders().set("Content-Range",
                    "bytes " + start + "-" + (data.length - 1) + "/" + data.length);
            exchange.sendResponseHeaders(start > 0 ? 206 : 200, length);
        } else {
            exchange.sendResponseHeaders(200, length);
        }
        OutputStream out = exchange.getResponseBody();
        int off = start;
        while (off < data.length) {
            int n = Math.min(8192, data.length - off);
            out.write(data, off, n);
            out.flush();
            off += n;
        }
        out.close();
    }

    private static CustomVoiceProfile makeVoice(String id, String displayName, String refText, int frames) {
        byte[] spk = new byte[CustomVoiceStore.SPK_BYTES];
        for (int i = 0; i < spk.length; i++) {
            spk[i] = (byte) (i * 31 + id.length());
        }
        byte[] rvq = new byte[frames * 16 * 11 / 8];
        for (int i = 0; i < rvq.length; i++) {
            rvq[i] = (byte) (i * 17 + frames);
        }
        CustomVoiceMeta meta = new CustomVoiceMeta();
        meta.id = id;
        meta.displayName = displayName;
        meta.refText = refText;
        meta.frames = frames;
        meta.numCodebooks = 16;
        meta.durationSec = 3.0D;
        meta.extractMs = 650.0D;
        return new CustomVoiceProfile(meta, spk, rvq, refText);
    }

    private static boolean hasWarning(WavValidator.Result r, String code) {
        for (WavValidator.Issue issue : r.issues) {
            if (code.equals(issue.code) && "warning".equals(issue.severity)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasError(WavValidator.Result r) {
        for (WavValidator.Issue issue : r.issues) {
            if ("error".equals(issue.severity)) {
                return true;
            }
        }
        return false;
    }

    private static void writeTestWav(Path path, double seconds, int sampleRate, int channels, int bits,
                                     double amplitude, boolean dummyEightBit) throws IOException {
        int frames = (int) Math.round(seconds * sampleRate);
        int bytesPerSample = bits / 8;
        int dataBytes = frames * channels * bytesPerSample;
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(44 + dataBytes)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.putInt(36 + dataBytes);
        out.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        out.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        out.putInt(16);
        out.putShort((short) 1);
        out.putShort((short) channels);
        out.putInt(sampleRate);
        out.putInt(sampleRate * channels * bytesPerSample);
        out.putShort((short) (channels * bytesPerSample));
        out.putShort((short) bits);
        out.put("data".getBytes(StandardCharsets.US_ASCII));
        out.putInt(dataBytes);
        for (int i = 0; i < frames; i++) {
            double t = (double) i / (double) sampleRate;
            double v = Math.sin(2.0D * Math.PI * 440.0D * t) * amplitude;
            for (int c = 0; c < channels; c++) {
                if (bits == 8) {
                    int s = (int) Math.round(Math.max(-1.0D, Math.min(1.0D, v)) * 127.0D);
                    out.put((byte) (s & 0xFF));
                } else {
                    int s = (int) Math.round(Math.max(-1.0D, Math.min(1.0D, v)) * 32767.0D);
                    out.putShort((short) Math.max(-32768, Math.min(32767, s)));
                }
            }
        }
        Files.write(path, out.array());
    }

    private static void deleteTree(Path p) throws Exception {
        if (p == null || !Files.exists(p)) {
            return;
        }
        if (Files.isDirectory(p)) {
            java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(p);
            try {
                for (Path c : ds) {
                    deleteTree(c);
                }
            } finally {
                ds.close();
            }
        }
        Files.deleteIfExists(p);
    }
}
