package dev.chatvoice.fabric.studio;

import dev.chatvoice.core.audio.WavValidator;
import dev.chatvoice.core.model.PlayerProfile;
import dev.chatvoice.core.model.ServerProfile;
import dev.chatvoice.core.profile.ProfileBundle;
import dev.chatvoice.core.profile.ProfileStore;
import dev.chatvoice.core.voice.CustomVoiceMeta;
import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.core.voice.VoicePack;
import dev.chatvoice.fabric.audio.AudioTranscoder;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.profile.PlayerProfileService;
import dev.chatvoice.fabric.speech.SpeechController;
import dev.chatvoice.fabric.voice.BuiltinVoiceLibrary;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import dev.chatvoice.ipc.HostClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Voice Studio backend: WAV validation, optional ASR, Host extraction, custom voice
 * lifecycle and ZIP export/import. All slow work runs on one daemon worker; UI reads
 * volatile snapshots and never blocks.
 */
public final class VoiceStudioService {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final long MAX_INPUT_BYTES = 64L * 1024L * 1024L;

    public enum Phase {
        IDLE, CONVERTING, VALIDATING, TRANSCRIBING, EXTRACTING, VALIDATED, CREATED, ERROR
    }

    public static final class StudioSnapshot {
        public volatile Phase phase = Phase.IDLE;
        public volatile String message = "";
        public volatile String errorCode = "";
        public volatile String errorMessage = "";
        public volatile boolean startingEngine;
        public volatile String stagedPath = "";
        public volatile String sourceName = "";
        public volatile boolean validationOk;
        public volatile boolean trimmed;
        public volatile double durationSec;
        public volatile double sampleRate;
        public volatile double peak;
        public volatile double rms;
        public volatile double silenceRatio;
        public volatile double clippingRatio;
        public volatile List<String> issues = Collections.emptyList();
        public volatile String transcriptSuggestion = "";
        public volatile String createdVoiceId = "";
        public volatile String createdDisplayName = "";
        public volatile int createdFrames;
        public volatile double createdDurationSec;
        public volatile double extractMs;
        public volatile String keptPath = "";

        public boolean busy() {
            Phase p = phase;
            return p == Phase.CONVERTING || p == Phase.VALIDATING || p == Phase.TRANSCRIBING
                    || p == Phase.EXTRACTING;
        }
    }

    public static final class BundleSnapshot {
        public volatile boolean busy;
        public volatile String message = "";
        public volatile String error = "";
        public volatile String previewPath = "";
        public volatile boolean previewOk;
        public volatile String serverKey = "";
        public volatile String displayName = "";
        public volatile String kind = "";
        public volatile int playerCount;
        public volatile List<String> voiceIds = Collections.emptyList();
        public volatile boolean includesVoices;
        public volatile boolean serverExists;
        public volatile List<String> voiceConflicts = Collections.emptyList();
        public volatile String lastExportedPath = "";
    }

    public static final class PackSnapshot {
        public volatile boolean busy;
        public volatile String message = "";
        public volatile String error = "";
        public volatile String previewPath = "";
        public volatile boolean previewOk;
        public volatile String voiceId = "";
        public volatile String displayName = "";
        public volatile int frames;
        public volatile boolean exists;
        public volatile String lastExportedPath = "";
    }

    private final ChatVoiceConfig config;
    private final SpeechController controller;
    private final CustomVoiceLibrary library;
    private final PlayerProfileService profiles;
    private final AsrService asr;
    private final ExecutorService io;

    private final StudioSnapshot studio = new StudioSnapshot();
    private final BundleSnapshot bundle = new BundleSnapshot();
    private final PackSnapshot pack = new PackSnapshot();
    private volatile String libraryMessage = "";

    public VoiceStudioService(ChatVoiceConfig config, SpeechController controller, CustomVoiceLibrary library,
                              PlayerProfileService profiles) {
        this.config = config;
        this.controller = controller;
        this.library = library;
        this.profiles = profiles;
        this.asr = new AsrService(config);
        ThreadFactory tf = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ChatVoice-VoiceStudio");
                t.setDaemon(true);
                return t;
            }
        };
        this.io = Executors.newSingleThreadExecutor(tf);
        clearInbox();
        try {
            Files.createDirectories(config.exportsDir());
        } catch (IOException ignored) {
            // created lazily on export
        }
    }

    public StudioSnapshot studio() {
        return studio;
    }

    public BundleSnapshot bundle() {
        return bundle;
    }

    public PackSnapshot pack() {
        return pack;
    }

    public String libraryMessage() {
        return libraryMessage;
    }

    public AsrService asr() {
        return asr;
    }

    public String inboxPath() {
        return config.voiceStagingDir().resolve("inbox").toString();
    }

    public String defaultBundlePath(boolean includeVoices) {
        return config.exportsDir().resolve(includeVoices
                ? "chatvoice-profile-with-voices.zip" : "chatvoice-profile-settings.zip").toString();
    }

    public String defaultPackPath(String voiceId) {
        String safe = sanitizeName(voiceId == null ? "voice" : voiceId);
        return config.exportsDir().resolve("chatvoice-voice-" + safe + ".zip").toString();
    }

    public void shutdown() {
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ studio: validate / transcribe / create

    public void validateSource(final String rawPath) {
        synchronized (studio) {
            if (studio.busy()) {
                return;
            }
            clearStudioStateLocked();
            studio.sourceName = baseName(rawPath);
            studio.phase = Phase.VALIDATING;
        }
        run(new Runnable() {
            @Override
            public void run() {
                doValidate(rawPath);
            }
        });
    }

    public void resetStudio() {
        synchronized (studio) {
            if (studio.busy()) {
                return;
            }
            clearStudioStateLocked();
        }
    }

    private void clearStudioStateLocked() {
        StudioSnapshot s = studio;
        deleteQuietly(s.stagedPath);
        s.phase = Phase.IDLE;
        s.message = "";
        s.errorCode = "";
        s.errorMessage = "";
        s.startingEngine = false;
        s.stagedPath = "";
        s.sourceName = "";
        s.validationOk = false;
        s.trimmed = false;
        s.durationSec = 0.0D;
        s.sampleRate = 0.0D;
        s.peak = 0.0D;
        s.rms = 0.0D;
        s.silenceRatio = 0.0D;
        s.clippingRatio = 0.0D;
        s.issues = Collections.emptyList();
        s.transcriptSuggestion = "";
        s.createdVoiceId = "";
        s.createdDisplayName = "";
        s.createdFrames = 0;
        s.createdDurationSec = 0.0D;
        s.extractMs = 0.0D;
        s.keptPath = "";
    }

    private void failStudio(StudioSnapshot s, String code, String msg, Path staged, boolean removeStaged) {
        s.validationOk = false;
        s.trimmed = false;
        s.errorCode = code == null ? "" : code;
        s.errorMessage = msg == null ? "" : msg;
        s.phase = Phase.ERROR;
        if (removeStaged && staged != null) {
            deleteQuietly(staged.toString());
            s.stagedPath = "";
        }
    }

    private void doValidate(String rawPath) {
        StudioSnapshot s = studio;
        Path staged = null;
        try {
            Path src = resolveInputFile(rawPath);
            String name = src.getFileName().toString();
            if (!AudioTranscoder.isSupportedExtension(name)) {
                failStudio(s, "UNSUPPORTED_FORMAT",
                        "Unsupported audio format. Supported: " + AudioTranscoder.supportedLabel()
                                + " (convert M4A/AAC/WMA manually).", null, false);
                return;
            }
            long size = Files.size(src);
            if (size <= 0L) {
                failStudio(s, "EMPTY_AUDIO", "file is empty", null, false);
                return;
            }
            if (size > MAX_INPUT_BYTES) {
                failStudio(s, "FILE_TOO_LARGE", "file is too large (max 64 MB)", null, false);
                return;
            }
            Path inbox = config.voiceStagingDir().resolve("inbox");
            Files.createDirectories(inbox);
            String baseName = sanitizeName(name);
            s.trimmed = false;
            if (AudioTranscoder.isDirectWav(name)) {
                staged = inbox.resolve(Long.toString(System.currentTimeMillis(), 36) + "-" + baseName);
                Files.copy(src, staged, StandardCopyOption.REPLACE_EXISTING);
                s.stagedPath = staged.toString();
                s.phase = Phase.VALIDATING;
                WavValidator.Result pre = WavValidator.validate(staged);
                if (pre.durationSeconds > AudioTranscoder.TRIM_SECONDS) {
                    s.phase = Phase.CONVERTING;
                    Path trimmed = inbox.resolve(Long.toString(System.currentTimeMillis(), 36) + "-"
                            + baseName + ".trimmed.wav");
                    s.stagedPath = trimmed.toString();
                    try {
                        AudioTranscoder.convert(src, trimmed);
                    } catch (AudioTranscoder.ConvertException e) {
                        deleteQuietly(staged.toString());
                        failStudio(s, e.code, e.getMessage(), trimmed, true);
                        return;
                    }
                    deleteQuietly(staged.toString());
                    staged = trimmed;
                    s.stagedPath = staged.toString();
                    s.trimmed = true;
                    s.phase = Phase.VALIDATING;
                }
            } else {
                s.phase = Phase.CONVERTING;
                Path converted = inbox.resolve(Long.toString(System.currentTimeMillis(), 36) + "-"
                        + baseName + ".converted.wav");
                s.stagedPath = converted.toString();
                AudioTranscoder.ConvertResult result;
                try {
                    result = AudioTranscoder.convert(src, converted);
                } catch (AudioTranscoder.ConvertException e) {
                    failStudio(s, e.code, e.getMessage(), converted, true);
                    return;
                }
                staged = converted;
                s.trimmed = result.trimmed;
                s.phase = Phase.VALIDATING;
            }

            WavValidator.Result vr = WavValidator.validate(staged);
            s.durationSec = vr.durationSeconds;
            s.sampleRate = vr.sourceSampleRate;
            s.peak = vr.peak;
            s.rms = vr.rms;
            s.silenceRatio = vr.silenceRatio;
            s.clippingRatio = vr.clippingRatio;
            List<String> issues = new ArrayList<String>();
            for (WavValidator.Issue issue : vr.issues) {
                issues.add(issue.severity + ": " + issue.message);
            }
            s.issues = issues;
            if (!vr.ok) {
                failStudio(s, vr.code.isEmpty() ? "AUDIO_VALIDATION_FAILED" : vr.code,
                        vr.message.isEmpty() ? "Audio did not pass validation." : vr.message, staged, true);
                return;
            }
            s.validationOk = true;
            s.errorCode = "";
            s.errorMessage = "";
            s.phase = Phase.VALIDATED;
        } catch (Throwable t) {
            failStudio(s, "VALIDATE_ERROR", friendly(t), staged, true);
        }
    }

    public void transcribeStaged() {
        synchronized (studio) {
            if (studio.busy() || !studio.validationOk || studio.stagedPath.isEmpty()) {
                return;
            }
            if (!asr.isAvailable()) {
                studio.errorCode = "ASR_NOT_INSTALLED";
                studio.errorMessage = "ASR is not installed (optional whisper.cpp binary/model not found)";
                return;
            }
            studio.errorCode = "";
            studio.errorMessage = "";
            studio.phase = Phase.TRANSCRIBING;
        }
        run(new Runnable() {
            @Override
            public void run() {
                StudioSnapshot s = studio;
                String path = s.stagedPath;
                try {
                    String text = CustomVoiceStore.normalizeTranscript(asr.transcribe(Paths.get(path)));
                    s.transcriptSuggestion = text;
                    s.errorCode = "";
                    s.errorMessage = "";
                    s.phase = Phase.VALIDATED;
                } catch (Throwable t) {
                    s.errorCode = "ASR_FAILED";
                    s.errorMessage = friendly(t);
                    s.phase = Phase.VALIDATED;
                }
            }
        });
    }

    public void createVoice(final String displayName, final String transcript, final boolean rightsConfirmed,
                            final boolean keepSource) {
        final String name = CustomVoiceStore.normalizeDisplayName(displayName);
        final String text = CustomVoiceStore.normalizeTranscript(transcript);
        final String staged;
        synchronized (studio) {
            if (studio.busy()) {
                return;
            }
            if (!studio.validationOk || studio.stagedPath.isEmpty()) {
                studio.errorCode = "NOT_VALIDATED";
                studio.errorMessage = "Validate a WAV recording first";
                return;
            }
            if (!rightsConfirmed) {
                studio.errorCode = "RIGHTS_NOT_CONFIRMED";
                studio.errorMessage = "Confirm that you have the rights to use this voice recording";
                return;
            }
            if (name == null) {
                studio.errorCode = "INVALID_NAME";
                studio.errorMessage = "Enter a display name (1..128 characters)";
                return;
            }
            if (!CustomVoiceStore.isValidRefText(text)) {
                studio.errorCode = "INVALID_TRANSCRIPT";
                studio.errorMessage = "Enter the exact transcript of the recording (1..8192 UTF-8 bytes)";
                return;
            }
            studio.errorCode = "";
            studio.errorMessage = "";
            studio.message = "";
            studio.phase = Phase.EXTRACTING;
            staged = studio.stagedPath;
        }
        run(new Runnable() {
            @Override
            public void run() {
                doExtract(name, text, staged, keepSource);
            }
        });
    }

    private void doExtract(String displayName, String transcript, String stagedPath, boolean keepSource) {
        StudioSnapshot s = studio;
        String voiceId = null;
        try {
            s.startingEngine = true;
            HostClient host = controller.ensureEngineReady(300000L);
            s.startingEngine = false;
            if (host == null) {
                String err = controller.engineError();
                s.errorCode = "ENGINE_START_FAILED";
                s.errorMessage = err == null || err.isEmpty() ? "speech engine is not ready yet" : err;
                s.phase = Phase.VALIDATED;
                return;
            }
            voiceId = newVoiceId();
            HostClient.SynthResult res = host.extractVoice(voiceId, stagedPath, transcript, 180000L);
            Map<String, Object> term = res.terminal;
            if (term == null) {
                s.errorCode = "EXTRACT_TIMEOUT";
                s.errorMessage = "extraction timed out";
                s.phase = Phase.VALIDATED;
                return;
            }
            if (!"EXTRACT_VOICE_COMPLETE".equals(term.get("type"))) {
                s.errorCode = str(term.get("code"), "EXTRACT_FAILED");
                s.errorMessage = str(term.get("message"), String.valueOf(term.get("type")));
                s.phase = Phase.VALIDATED;
                return;
            }
            byte[] spk = Base64.getDecoder().decode(str(term.get("spkBase64"), ""));
            byte[] rvq = Base64.getDecoder().decode(str(term.get("rvqBase64"), ""));
            int frames = (int) dbl(term.get("frames"), 0.0D);
            int codebooks = (int) dbl(term.get("numCodebooks"), 16.0D);
            double durationSec = dbl(term.get("durationSec"), s.durationSec);
            double extractMs = dbl(term.get("extractMs"), 0.0D);
            double refGainDb = dbl(term.get("referenceGainDb"), 0.0D);
            double refPeak = dbl(term.get("referencePeak"), 0.0D);
            double refRms = dbl(term.get("referenceActiveRms"), 0.0D);
            LOGGER.info("ChatVoice voice reference normalized: gainDb={} peak={} activeRms={}",
                    Double.valueOf(refGainDb), Double.valueOf(refPeak), Double.valueOf(refRms));
            CustomVoiceMeta meta = new CustomVoiceMeta();
            meta.id = voiceId;
            meta.displayName = displayName;
            meta.refText = transcript;
            meta.frames = frames;
            meta.numCodebooks = codebooks;
            meta.durationSec = durationSec;
            meta.extractMs = extractMs;
            CustomVoiceProfile profile = new CustomVoiceProfile(meta, spk, rvq, transcript);
            library.save(profile);
            String warn = registerOnHost(profile);

            String kept = "";
            String cleanupWarn = "";
            try {
                if (keepSource) {
                    Path keptDir = config.voiceStagingDir().resolve("kept");
                    Files.createDirectories(keptDir);
                    Path keptFile = keptDir.resolve(voiceId + ".wav");
                    Files.move(Paths.get(stagedPath), keptFile, StandardCopyOption.REPLACE_EXISTING);
                    kept = keptFile.toString();
                } else {
                    Files.deleteIfExists(Paths.get(stagedPath));
                }
            } catch (Throwable t) {
                cleanupWarn = "source file cleanup failed: " + friendly(t);
            }
            s.stagedPath = "";
            s.validationOk = false;
            s.createdVoiceId = voiceId;
            s.createdDisplayName = displayName;
            s.createdFrames = frames;
            s.createdDurationSec = durationSec;
            s.extractMs = extractMs;
            s.keptPath = kept;
            s.transcriptSuggestion = transcript;
            String note = warn;
            if (!cleanupWarn.isEmpty()) {
                note = note.isEmpty() ? cleanupWarn : note + "; " + cleanupWarn;
            }
            s.message = note;
            s.errorCode = "";
            s.errorMessage = "";
            s.phase = Phase.CREATED;
            LOGGER.info("ChatVoice voice created: {} ({} frames, extract {} ms)", voiceId,
                    Integer.valueOf(frames), Double.valueOf(extractMs));
        } catch (Throwable t) {
            s.startingEngine = false;
            s.errorCode = "EXTRACT_FAILED";
            s.errorMessage = friendly(t);
            s.phase = Phase.VALIDATED;
            LOGGER.warn("ChatVoice voice creation failed: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ custom voice lifecycle

    public void renameVoice(final String voiceId, final String newName) {
        if (!library.contains(voiceId)) {
            libraryMessage = "custom voice not found: " + voiceId;
            return;
        }
        final String name = CustomVoiceStore.normalizeDisplayName(newName);
        if (name == null) {
            libraryMessage = "invalid voice name (1..128 characters)";
            return;
        }
        run(new Runnable() {
            @Override
            public void run() {
                try {
                    library.rename(voiceId, name);
                    libraryMessage = "Renamed voice " + voiceId + " to " + name;
                } catch (Throwable t) {
                    libraryMessage = "Rename failed: " + friendly(t);
                }
            }
        });
    }

    public void deleteVoice(final String voiceId) {
        if (!library.contains(voiceId)) {
            libraryMessage = "custom voice not found: " + voiceId;
            return;
        }
        run(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean deleted = library.delete(voiceId);
                    if (voiceId.equals(config.defaultVoice)) {
                        config.defaultVoice = "serena";
                        config.save();
                    }
                    profiles.clearVoiceReferences(voiceId);
                    String note = deleted ? "Deleted voice " + voiceId : "Voice already removed: " + voiceId;
                    HostClient host = controller.hostClient();
                    if (host != null) {
                        try {
                            Map<String, Object> body = new LinkedHashMap<String, Object>();
                            body.put("type", "VOICE_UNREGISTER");
                            body.put("voice", voiceId);
                            host.request(body, "VOICE_UNREGISTERED", 5000L);
                        } catch (Throwable t) {
                            note = note + "; Host unregister warning: " + friendly(t);
                        }
                    }
                    libraryMessage = note;
                } catch (Throwable t) {
                    libraryMessage = "Delete failed: " + friendly(t);
                }
            }
        });
    }

    private String registerOnHost(CustomVoiceProfile p) {
        HostClient c = controller.hostClient();
        if (c == null) {
            return "";
        }
        try {
            c.registerVoice(p.meta.id, p.spk, p.rvq, CustomVoiceStore.normalizeTranscript(p.refText),
                    p.meta.displayName, Integer.valueOf(p.meta.frames));
            return "";
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice: voice {} saved but Host registration failed: {}", p.meta.id, t.toString());
            return "voice saved but Host registration failed: " + friendly(t);
        }
    }

    // ------------------------------------------------------------------ server profile bundle (ZIP)

    public void exportBundle(final String rawPath, final boolean includeVoices) {
        synchronized (bundle) {
            if (bundle.busy) {
                return;
            }
            bundle.busy = true;
            bundle.error = "";
            bundle.message = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                BundleSnapshot b = bundle;
                try {
                    ServerProfile snap = profiles.snapshot();
                    if (snap == null) {
                        throw new IOException("no active server profile; join a world or server first");
                    }
                    List<CustomVoiceProfile> voices = new ArrayList<CustomVoiceProfile>();
                    if (includeVoices) {
                        Set<String> seen = new HashSet<String>();
                        for (PlayerProfile pp : snap.players.values()) {
                            String vid = pp.voiceId;
                            if (vid != null && !vid.isEmpty() && library.contains(vid) && seen.add(vid)) {
                                CustomVoiceProfile vp = library.get(vid);
                                if (vp != null) {
                                    voices.add(vp);
                                }
                            }
                        }
                    }
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    ProfileBundle.export(target, snap, voices);
                    b.lastExportedPath = target.toString();
                    b.message = "Exported server profile (" + voices.size() + " custom voice(s)) to " + target;
                } catch (Throwable t) {
                    b.error = friendly(t);
                } finally {
                    b.busy = false;
                }
            }
        });
    }

    public void previewBundle(final String rawPath) {
        synchronized (bundle) {
            if (bundle.busy) {
                return;
            }
            bundle.busy = true;
            bundle.error = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                BundleSnapshot b = bundle;
                try {
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    ProfileBundle.Bundle data = ProfileBundle.read(target);
                    fillBundlePreview(b, target, data);
                } catch (Throwable t) {
                    clearBundlePreview(b);
                    b.error = friendly(t);
                } finally {
                    b.busy = false;
                }
            }
        });
    }

    public void importBundle(final String rawPath, final boolean replaceProfile, final boolean overwriteVoices) {
        synchronized (bundle) {
            if (bundle.busy) {
                return;
            }
            bundle.busy = true;
            bundle.error = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                BundleSnapshot b = bundle;
                try {
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    ProfileBundle.Bundle data = ProfileBundle.read(target);
                    fillBundlePreview(b, target, data);
                    ProfileStore profileStore = profiles.store();
                    CustomVoiceStore voiceStore = library.store();
                    if (profileStore == null || voiceStore == null) {
                        throw new IOException("profile or voice store is unavailable");
                    }
                    ProfileBundle.ImportOptions opts = new ProfileBundle.ImportOptions();
                    opts.replaceExistingProfile = replaceProfile;
                    opts.overwriteExistingVoices = overwriteVoices;
                    ProfileBundle.ImportResult res = ProfileBundle.apply(data, profileStore, voiceStore, opts,
                            BuiltinVoiceLibrary.idSet());
                    library.reload();
                    StringBuilder msg = new StringBuilder();
                    msg.append(res.serverWritten ? "server profile written" : "server profile skipped (exists)");
                    msg.append("; voices: ").append(res.voicesImported.size()).append(" imported, ")
                            .append(res.voicesOverwritten.size()).append(" overwritten, ")
                            .append(res.voicesSkipped.size()).append(" skipped");
                    List<String> imported = new ArrayList<String>();
                    imported.addAll(res.voicesImported);
                    imported.addAll(res.voicesOverwritten);
                    for (String id : imported) {
                        CustomVoiceProfile vp = library.get(id);
                        if (vp != null) {
                            String warn = registerOnHost(vp);
                            if (!warn.isEmpty()) {
                                msg.append("; ").append(warn);
                            }
                        }
                    }
                    if (res.serverWritten && data.profile.serverKey.equals(profiles.serverKey())) {
                        profiles.reloadActive();
                    }
                    b.message = msg.toString();
                    b.serverExists = profileStore.exists(data.profile.serverKey);
                    List<String> conflicts = new ArrayList<String>();
                    for (String id : b.voiceIds) {
                        if (library.contains(id)) {
                            conflicts.add(id);
                        }
                    }
                    b.voiceConflicts = conflicts;
                } catch (Throwable t) {
                    b.error = friendly(t);
                } finally {
                    b.busy = false;
                }
            }
        });
    }

    private void fillBundlePreview(BundleSnapshot b, Path path, ProfileBundle.Bundle data) {
        b.previewPath = path.toString();
        b.previewOk = true;
        b.serverKey = data.profile.serverKey;
        b.displayName = data.profile.displayName == null ? "" : data.profile.displayName;
        b.kind = data.profile.kind == null ? "" : data.profile.kind;
        b.playerCount = data.profile.players.size();
        b.includesVoices = data.includesVoices;
        List<String> ids = new ArrayList<String>();
        List<String> conflicts = new ArrayList<String>();
        for (CustomVoiceProfile v : data.voices) {
            ids.add(v.meta.id);
            if (library.contains(v.meta.id)) {
                conflicts.add(v.meta.id);
            }
        }
        b.voiceIds = ids;
        b.voiceConflicts = conflicts;
        ProfileStore ps = profiles.store();
        b.serverExists = ps != null && ps.exists(data.profile.serverKey);
    }

    private void clearBundlePreview(BundleSnapshot b) {
        b.previewOk = false;
        b.previewPath = "";
        b.serverKey = "";
        b.displayName = "";
        b.kind = "";
        b.playerCount = 0;
        b.voiceIds = Collections.emptyList();
        b.includesVoices = false;
        b.serverExists = false;
        b.voiceConflicts = Collections.emptyList();
    }

    // ------------------------------------------------------------------ single voice pack (ZIP)

    public void exportPack(final String voiceId, final String rawPath) {
        synchronized (pack) {
            if (pack.busy) {
                return;
            }
            pack.busy = true;
            pack.error = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                PackSnapshot p = pack;
                try {
                    CustomVoiceProfile vp = library.get(voiceId);
                    if (vp == null) {
                        throw new IOException("custom voice not found: " + voiceId);
                    }
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    VoicePack.export(target, vp);
                    p.lastExportedPath = target.toString();
                    p.message = "Exported voice " + voiceId + " to " + target;
                } catch (Throwable t) {
                    p.error = friendly(t);
                } finally {
                    p.busy = false;
                }
            }
        });
    }

    public void previewPack(final String rawPath) {
        synchronized (pack) {
            if (pack.busy) {
                return;
            }
            pack.busy = true;
            pack.error = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                PackSnapshot p = pack;
                try {
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    VoicePack.Pack data = VoicePack.read(target);
                    fillPackPreview(p, target, data);
                } catch (Throwable t) {
                    clearPackPreview(p);
                    p.error = friendly(t);
                } finally {
                    p.busy = false;
                }
            }
        });
    }

    public void importPack(final String rawPath, final boolean overwrite) {
        synchronized (pack) {
            if (pack.busy) {
                return;
            }
            pack.busy = true;
            pack.error = "";
        }
        run(new Runnable() {
            @Override
            public void run() {
                PackSnapshot p = pack;
                try {
                    Path target = resolveUserPath(rawPath, config.exportsDir(), ".zip");
                    VoicePack.Pack data = VoicePack.read(target);
                    fillPackPreview(p, target, data);
                    CustomVoiceStore voiceStore = library.store();
                    if (voiceStore == null) {
                        throw new IOException("custom voice store is unavailable");
                    }
                    boolean saved = VoicePack.apply(data, voiceStore, overwrite, BuiltinVoiceLibrary.idSet());
                    library.reload();
                    String id = data.profile.meta.id;
                    if (saved) {
                        CustomVoiceProfile vp = library.get(id);
                        String warn = vp != null ? registerOnHost(vp) : "";
                        p.message = "Imported voice " + id + (warn.isEmpty() ? "" : "; " + warn);
                        p.exists = true;
                    } else {
                        p.message = "Voice " + id + " already exists; skipped (enable overwrite to replace)";
                    }
                } catch (Throwable t) {
                    p.error = friendly(t);
                } finally {
                    p.busy = false;
                }
            }
        });
    }

    private void fillPackPreview(PackSnapshot p, Path path, VoicePack.Pack data) {
        p.previewPath = path.toString();
        p.previewOk = true;
        p.voiceId = data.profile.meta.id;
        p.displayName = data.profile.meta.displayName;
        p.frames = data.profile.meta.frames;
        p.exists = library.contains(data.profile.meta.id);
    }

    private void clearPackPreview(PackSnapshot p) {
        p.previewOk = false;
        p.previewPath = "";
        p.voiceId = "";
        p.displayName = "";
        p.frames = 0;
        p.exists = false;
    }

    // ------------------------------------------------------------------ helpers

    private void run(Runnable task) {
        try {
            io.execute(task);
        } catch (RuntimeException e) {
            LOGGER.warn("ChatVoice VoiceStudio executor rejected task: {}", e.toString());
        }
    }

    private String newVoiceId() {
        for (int i = 0; i < 32; i++) {
            String id = "custom_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            if (library.contains(id)) {
                continue;
            }
            CustomVoiceStore store = library.store();
            if (store != null && store.exists(id)) {
                continue;
            }
            return id;
        }
        throw new IllegalStateException("could not allocate a unique voice id");
    }

    private Path resolveInputFile(String raw) throws IOException {
        String s = cleanPath(raw);
        if (s.isEmpty()) {
            throw new IOException("path is empty");
        }
        Path p;
        try {
            p = Paths.get(s);
        } catch (RuntimeException e) {
            throw new IOException("invalid path: " + s);
        }
        if (!p.isAbsolute()) {
            p = config.voiceStagingDir().resolve("inbox").resolve(p);
        }
        p = p.toAbsolutePath().normalize();
        if (!Files.isRegularFile(p)) {
            throw new IOException("file not found: " + p);
        }
        return p;
    }

    private Path resolveUserPath(String raw, Path fallbackDir, String defaultExt) throws IOException {
        String s = cleanPath(raw);
        if (s.isEmpty()) {
            throw new IOException("path is empty");
        }
        Path p;
        try {
            p = Paths.get(s);
        } catch (RuntimeException e) {
            throw new IOException("invalid path: " + s);
        }
        if (!p.isAbsolute()) {
            p = fallbackDir.resolve(p);
        }
        p = p.toAbsolutePath().normalize();
        String name = p.getFileName() == null ? "" : p.getFileName().toString();
        if (defaultExt != null && !name.toLowerCase(Locale.ROOT).endsWith(defaultExt)) {
            p = p.resolveSibling((name.isEmpty() ? "chatvoice" : name) + defaultExt);
        }
        return p;
    }

    private static String cleanPath(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() >= 2) {
            char a = s.charAt(0);
            char z = s.charAt(s.length() - 1);
            if ((a == '"' && z == '"') || (a == '\'' && z == '\'')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    private static String baseName(String raw) {
        String s = cleanPath(raw);
        if (s.isEmpty()) {
            return "";
        }
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    private static String sanitizeName(String name) {
        if (name == null) {
            return "audio.wav";
        }
        String cleaned = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isEmpty()) {
            cleaned = "audio.wav";
        }
        if (cleaned.length() > 48) {
            cleaned = cleaned.substring(0, 48);
        }
        return cleaned;
    }

    private void clearInbox() {
        Path inbox = config.voiceStagingDir().resolve("inbox");
        if (!Files.isDirectory(inbox)) {
            return;
        }
        DirectoryStream<Path> ds = null;
        try {
            ds = Files.newDirectoryStream(inbox);
            for (Path f : ds) {
                if (Files.isRegularFile(f)) {
                    Files.deleteIfExists(f);
                }
            }
        } catch (IOException ignored) {
            // best effort cleanup of temporary staging files
        } finally {
            if (ds != null) {
                try {
                    ds.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
    }

    private static void deleteQuietly(String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        try {
            Files.deleteIfExists(Paths.get(path));
        } catch (Exception ignored) {
            // ignore
        }
    }

    private static String friendly(Throwable t) {
        String m = t.getMessage();
        return m == null || m.trim().isEmpty() ? t.toString() : m;
    }

    private static String str(Object v, String def) {
        return v instanceof String ? (String) v : def;
    }

    private static double dbl(Object v, double def) {
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }
}
