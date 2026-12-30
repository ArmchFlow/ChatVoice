package dev.chatvoice.core.voice;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.util.ZipUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Single-voice ZIP pack: manifest.json + voice/{voice.json,ref.spk,ref.rvq,ref.txt}. Java 8. */
public final class VoicePack {
    public static final String FORMAT = "chatvoice-voice-pack";
    public static final int FORMAT_VERSION = 1;

    private static final String MANIFEST = "manifest.json";
    private static final String VOICE_PREFIX = "voice/";

    public static final class Pack {
        public final CustomVoiceProfile profile;
        public final int formatVersion;
        public final long exportedAtEpochMs;

        Pack(CustomVoiceProfile profile, int formatVersion, long exportedAtEpochMs) {
            this.profile = profile;
            this.formatVersion = formatVersion;
            this.exportedAtEpochMs = exportedAtEpochMs;
        }
    }

    private VoicePack() {}

    public static void export(Path zipFile, CustomVoiceProfile profile) throws IOException {
        CustomVoiceStore.validateProfile(profile);
        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("format", FORMAT);
        manifest.put("formatVersion", Integer.valueOf(FORMAT_VERSION));
        manifest.put("exportedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        manifest.put("voiceId", profile.meta.id);
        manifest.put("displayName", profile.meta.displayName);
        manifest.put("frames", Integer.valueOf(profile.meta.frames));
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(MANIFEST, (Json.stringify(manifest) + "\n").getBytes(StandardCharsets.UTF_8));
        entries.put(VOICE_PREFIX + "voice.json",
                (Json.stringify(profile.meta.toMap()) + "\n").getBytes(StandardCharsets.UTF_8));
        entries.put(VOICE_PREFIX + "ref.spk", profile.spk);
        entries.put(VOICE_PREFIX + "ref.rvq", profile.rvq);
        entries.put(VOICE_PREFIX + "ref.txt", profile.refText.getBytes(StandardCharsets.UTF_8));
        ZipUtil.write(zipFile, entries);
    }

    public static Pack read(Path zipFile) throws IOException {
        Map<String, byte[]> entries = ZipUtil.read(zipFile, 16, 2L * 1024L * 1024L, 4L * 1024L * 1024L,
                new ZipUtil.EntryFilter() {
                    @Override
                    public void check(String name) throws IOException {
                        if (MANIFEST.equals(name)) {
                            return;
                        }
                        if (name.startsWith(VOICE_PREFIX)) {
                            String f = name.substring(VOICE_PREFIX.length());
                            if ("voice.json".equals(f) || "ref.spk".equals(f) || "ref.rvq".equals(f)
                                    || "ref.txt".equals(f)) {
                                return;
                            }
                        }
                        throw new IOException("unexpected voice pack entry: " + name);
                    }
                });
        Map<?, ?> manifest = parseObject(entries.get(MANIFEST), MANIFEST);
        if (!FORMAT.equals(manifest.get("format"))) {
            throw new IOException("not a ChatVoice voice pack");
        }
        Object fv = manifest.get("formatVersion");
        int version = fv instanceof Number ? ((Number) fv).intValue() : 0;
        if (version != FORMAT_VERSION) {
            throw new IOException("unsupported voice pack format version " + version);
        }
        long exportedAt = manifest.get("exportedAtEpochMs") instanceof Number
                ? ((Number) manifest.get("exportedAtEpochMs")).longValue() : 0L;
        requireEntry(entries, VOICE_PREFIX + "voice.json");
        requireEntry(entries, VOICE_PREFIX + "ref.spk");
        requireEntry(entries, VOICE_PREFIX + "ref.rvq");
        requireEntry(entries, VOICE_PREFIX + "ref.txt");
        Map<?, ?> metaMap = parseObject(entries.get(VOICE_PREFIX + "voice.json"), "voice/voice.json");
        CustomVoiceMeta meta;
        try {
            meta = CustomVoiceMeta.fromMap(metaMap);
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid voice pack metadata: " + e.getMessage(), e);
        }
        Object declared = manifest.get("voiceId");
        if (!(declared instanceof String) || !meta.id.equals(declared)) {
            throw new IOException("voice pack manifest id does not match voice metadata");
        }
        CustomVoiceProfile profile = new CustomVoiceProfile(meta,
                entries.get(VOICE_PREFIX + "ref.spk"),
                entries.get(VOICE_PREFIX + "ref.rvq"),
                new String(entries.get(VOICE_PREFIX + "ref.txt"), StandardCharsets.UTF_8));
        CustomVoiceStore.validateProfile(profile);
        return new Pack(profile, version, exportedAt);
    }

    /** @return true if saved, false if skipped because a voice with this id already exists. */
    public static boolean apply(Pack pack, CustomVoiceStore store, boolean overwrite, Set<String> reservedIds)
            throws IOException {
        if (pack == null || pack.profile == null) {
            throw new IOException("voice pack is missing data");
        }
        String id = pack.profile.meta.id;
        if (reservedIds != null && reservedIds.contains(id)) {
            throw new IOException("voice id is reserved for a built-in voice: " + id);
        }
        if (store.exists(id) && !overwrite) {
            return false;
        }
        store.save(pack.profile);
        return true;
    }

    private static void requireEntry(Map<String, byte[]> entries, String name) throws IOException {
        if (!entries.containsKey(name)) {
            throw new IOException("voice pack is missing " + name);
        }
    }

    private static Map<?, ?> parseObject(byte[] data, String name) throws IOException {
        if (data == null) {
            throw new IOException("voice pack is missing " + name);
        }
        Object parsed;
        try {
            parsed = Json.parse(new String(data, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("invalid JSON in " + name + ": " + e.getMessage(), e);
        }
        if (!(parsed instanceof Map)) {
            throw new IOException(name + " must contain a JSON object");
        }
        return (Map<?, ?>) parsed;
    }
}
