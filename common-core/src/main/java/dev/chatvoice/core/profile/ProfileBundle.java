package dev.chatvoice.core.profile;

import dev.chatvoice.core.json.Json;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.util.ZipUtil;
import dev.chatvoice.core.voice.CustomVoiceMeta;
import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server profile ZIP bundle: manifest.json, profile.json and optional custom voices
 * under voices/&lt;id&gt;/. Strict entry allow-list, size limits, conflict-aware import. Java 8.
 */
public final class ProfileBundle {
    public static final String FORMAT = "chatvoice-profile-bundle";
    public static final int FORMAT_VERSION = 1;

    private static final String MANIFEST = "manifest.json";
    private static final String PROFILE = "profile.json";
    private static final String VOICES = "voices/";
    private static final int MAX_VOICES = 100;
    private static final int MAX_ENTRIES = 4 + MAX_VOICES * 4;
    private static final long MAX_ENTRY_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 24L * 1024L * 1024L;

    public static final class Bundle {
        public final int formatVersion;
        public final long exportedAtEpochMs;
        public final ServerProfile profile;
        public final List<CustomVoiceProfile> voices;
        public final boolean includesVoices;

        Bundle(int formatVersion, long exportedAtEpochMs, ServerProfile profile,
               List<CustomVoiceProfile> voices, boolean includesVoices) {
            this.formatVersion = formatVersion;
            this.exportedAtEpochMs = exportedAtEpochMs;
            this.profile = profile;
            this.voices = voices;
            this.includesVoices = includesVoices;
        }
    }

    public static final class ImportOptions {
        public boolean replaceExistingProfile = true;
        public boolean overwriteExistingVoices = false;
    }

    public static final class ImportResult {
        public boolean serverWritten;
        public boolean serverSkipped;
        public final List<String> voicesImported = new ArrayList<String>();
        public final List<String> voicesOverwritten = new ArrayList<String>();
        public final List<String> voicesSkipped = new ArrayList<String>();
    }

    private ProfileBundle() {}

    public static void export(Path zipFile, ServerProfile profile, List<CustomVoiceProfile> voices)
            throws IOException {
        if (profile == null || profile.serverKey == null || profile.serverKey.isEmpty()) {
            throw new IOException("refusing to export a server profile without serverKey");
        }
        List<CustomVoiceProfile> list = voices == null ? new ArrayList<CustomVoiceProfile>() : voices;
        Set<String> seen = new HashSet<String>();
        for (CustomVoiceProfile v : list) {
            CustomVoiceStore.validateProfile(v);
            if (!seen.add(v.meta.id)) {
                throw new IOException("duplicate voice in bundle: " + v.meta.id);
            }
        }
        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("format", FORMAT);
        manifest.put("formatVersion", Integer.valueOf(FORMAT_VERSION));
        manifest.put("exportedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        manifest.put("serverKey", profile.serverKey);
        manifest.put("displayName", profile.displayName == null ? "" : profile.displayName);
        manifest.put("kind", profile.kind == null ? "" : profile.kind);
        manifest.put("playerCount", Integer.valueOf(profile.players.size()));
        manifest.put("includesVoices", Boolean.valueOf(!list.isEmpty()));
        List<Object> voiceIds = new ArrayList<Object>();
        for (CustomVoiceProfile v : list) {
            voiceIds.add(v.meta.id);
        }
        manifest.put("voiceIds", voiceIds);
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(MANIFEST, (Json.stringify(manifest) + "\n").getBytes(StandardCharsets.UTF_8));
        entries.put(PROFILE, (Json.stringify(profile.toMap()) + "\n").getBytes(StandardCharsets.UTF_8));
        for (CustomVoiceProfile v : list) {
            String base = VOICES + v.meta.id + "/";
            entries.put(base + "voice.json",
                    (Json.stringify(v.meta.toMap()) + "\n").getBytes(StandardCharsets.UTF_8));
            entries.put(base + "ref.spk", v.spk);
            entries.put(base + "ref.rvq", v.rvq);
            entries.put(base + "ref.txt", v.refText.getBytes(StandardCharsets.UTF_8));
        }
        ZipUtil.write(zipFile, entries);
    }

    public static Bundle read(Path zipFile) throws IOException {
        final Set<String> voiceIds = new HashSet<String>();
        Map<String, byte[]> entries = ZipUtil.read(zipFile, MAX_ENTRIES, MAX_ENTRY_BYTES, MAX_TOTAL_BYTES,
                new ZipUtil.EntryFilter() {
                    @Override
                    public void check(String name) throws IOException {
                        if (MANIFEST.equals(name) || PROFILE.equals(name)) {
                            return;
                        }
                        if (name.startsWith(VOICES)) {
                            String rest = name.substring(VOICES.length());
                            int slash = rest.indexOf('/');
                            if (slash <= 0 || slash == rest.length() - 1) {
                                throw new IOException("invalid voice entry path: " + name);
                            }
                            String id = rest.substring(0, slash);
                            String file = rest.substring(slash + 1);
                            if (!CustomVoiceStore.isValidVoiceId(id)) {
                                throw new IOException("invalid voice id in bundle: " + id);
                            }
                            if (!("voice.json".equals(file) || "ref.spk".equals(file)
                                    || "ref.rvq".equals(file) || "ref.txt".equals(file))) {
                                throw new IOException("unexpected voice file in bundle: " + name);
                            }
                            voiceIds.add(id);
                            if (voiceIds.size() > MAX_VOICES) {
                                throw new IOException("bundle contains too many voices");
                            }
                            return;
                        }
                        throw new IOException("unexpected bundle entry: " + name);
                    }
                });

        Map<?, ?> manifest = parseObject(entries.get(MANIFEST), MANIFEST);
        if (!FORMAT.equals(manifest.get("format"))) {
            throw new IOException("not a ChatVoice profile bundle");
        }
        Object fv = manifest.get("formatVersion");
        int version = fv instanceof Number ? ((Number) fv).intValue() : 0;
        if (version != FORMAT_VERSION) {
            throw new IOException("unsupported profile bundle format version " + version);
        }
        long exportedAt = manifest.get("exportedAtEpochMs") instanceof Number
                ? ((Number) manifest.get("exportedAtEpochMs")).longValue() : 0L;

        byte[] profileData = entries.get(PROFILE);
        if (profileData == null) {
            throw new IOException("bundle is missing " + PROFILE);
        }
        Map<?, ?> profileMap = parseObject(profileData, PROFILE);
        ServerProfile profile;
        try {
            profile = ServerProfile.fromMap(profileMap);
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid server profile in bundle: " + e.getMessage(), e);
        }
        if (profile.serverKey == null || profile.serverKey.isEmpty()) {
            throw new IOException("bundle server profile has no serverKey");
        }
        Object manifestKey = manifest.get("serverKey");
        if (manifestKey instanceof String && !manifestKey.equals(profile.serverKey)) {
            throw new IOException("bundle manifest serverKey does not match profile");
        }

        List<String> listedIds = new ArrayList<String>();
        Object listed = manifest.get("voiceIds");
        if (listed != null) {
            if (!(listed instanceof List)) {
                throw new IOException("bundle manifest voiceIds must be a list");
            }
            for (Object o : (List<?>) listed) {
                if (!(o instanceof String) || !CustomVoiceStore.isValidVoiceId((String) o)) {
                    throw new IOException("bundle manifest contains an invalid voice id");
                }
                if (!listedIds.add((String) o)) {
                    throw new IOException("bundle manifest lists a voice twice: " + o);
                }
            }
        }
        boolean includesVoices = Boolean.TRUE.equals(manifest.get("includesVoices"));
        if (includesVoices && listedIds.isEmpty() && !voiceIds.isEmpty()) {
            throw new IOException("bundle voice list mismatch");
        }
        if (!voiceIds.isEmpty() && !voiceIds.equals(new HashSet<String>(listedIds))) {
            throw new IOException("bundle voice list does not match archived voices");
        }
        if (!includesVoices && !voiceIds.isEmpty()) {
            throw new IOException("bundle contains voices but manifest says includesVoices=false");
        }

        List<CustomVoiceProfile> voices = new ArrayList<CustomVoiceProfile>();
        for (String id : listedIds) {
            String base = VOICES + id + "/";
            for (String f : new String[] {"voice.json", "ref.spk", "ref.rvq", "ref.txt"}) {
                if (!entries.containsKey(base + f)) {
                    throw new IOException("bundle voice " + id + " is missing " + f);
                }
            }
            Map<?, ?> metaMap = parseObject(entries.get(base + "voice.json"), base + "voice.json");
            CustomVoiceMeta meta;
            try {
                meta = CustomVoiceMeta.fromMap(metaMap);
            } catch (IllegalArgumentException e) {
                throw new IOException("invalid metadata for bundled voice " + id + ": " + e.getMessage(), e);
            }
            if (!id.equals(meta.id)) {
                throw new IOException("bundled voice metadata id mismatch: " + id);
            }
            CustomVoiceProfile vp = new CustomVoiceProfile(meta, entries.get(base + "ref.spk"),
                    entries.get(base + "ref.rvq"),
                    new String(entries.get(base + "ref.txt"), StandardCharsets.UTF_8));
            CustomVoiceStore.validateProfile(vp);
            voices.add(vp);
        }
        return new Bundle(version, exportedAt, profile, voices, includesVoices);
    }

    public static ImportResult apply(Bundle bundle, ProfileStore profiles, CustomVoiceStore voiceStore,
                                     ImportOptions options, Set<String> reservedVoiceIds) throws IOException {
        if (bundle == null || bundle.profile == null) {
            throw new IOException("bundle is missing data");
        }
        ImportOptions opts = options == null ? new ImportOptions() : options;
        for (CustomVoiceProfile v : bundle.voices) {
            if (reservedVoiceIds != null && reservedVoiceIds.contains(v.meta.id)) {
                throw new IOException("voice id is reserved for a built-in voice: " + v.meta.id);
            }
        }
        ImportResult result = new ImportResult();
        String key = bundle.profile.serverKey;
        if (profiles.exists(key)) {
            if (opts.replaceExistingProfile) {
                profiles.save(bundle.profile);
                result.serverWritten = true;
            } else {
                result.serverSkipped = true;
            }
        } else {
            profiles.save(bundle.profile);
            result.serverWritten = true;
        }
        for (CustomVoiceProfile v : bundle.voices) {
            String id = v.meta.id;
            if (voiceStore.exists(id)) {
                if (opts.overwriteExistingVoices) {
                    voiceStore.save(v);
                    result.voicesOverwritten.add(id);
                } else {
                    result.voicesSkipped.add(id);
                }
            } else {
                voiceStore.save(v);
                result.voicesImported.add(id);
            }
        }
        return result;
    }

    private static Map<?, ?> parseObject(byte[] data, String name) throws IOException {
        if (data == null) {
            throw new IOException("bundle is missing " + name);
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
