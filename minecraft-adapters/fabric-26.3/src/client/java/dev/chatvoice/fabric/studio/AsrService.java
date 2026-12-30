package dev.chatvoice.fabric.studio;

import dev.chatvoice.fabric.config.ChatVoiceConfig;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional local whisper.cpp transcription. The binary and model are not bundled:
 * they are used only when both files exist at configured/detected paths.
 */
public final class AsrService {
    private static final Pattern TIMESTAMP_PREFIX = Pattern.compile(
            "^\\s*\\[\\d{2}:\\d{2}:\\d{2}[.,]\\d{3}\\s*-->\\s*[^\\]]+\\]\\s*");
    private static final Pattern NON_SPEECH = Pattern.compile("^\\s*\\[[A-Z_]+\\]\\s*$");

    private final ChatVoiceConfig config;

    public AsrService(ChatVoiceConfig config) {
        this.config = config;
    }

    public boolean isAvailable() {
        if (config.asrExe == null || config.asrExe.trim().isEmpty()) {
            return false;
        }
        if (config.asrModel == null || config.asrModel.trim().isEmpty()) {
            return false;
        }
        try {
            return Files.isRegularFile(java.nio.file.Paths.get(config.asrExe))
                    && Files.isRegularFile(java.nio.file.Paths.get(config.asrModel));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public String expectedExePath() {
        return config.storage().whisperExe().toString();
    }

    public String expectedModelPath() {
        return config.storage().whisperModelFile().toString();
    }

    /** Runs whisper-cli synchronously (call from the Studio worker thread). */
    public String transcribe(Path wav) throws IOException {
        if (!isAvailable()) {
            throw new IOException("ASR is not installed (whisper.cpp binary or model not found)");
        }
        Path outDir = config.voiceStagingDir().resolve("asr");
        Files.createDirectories(outDir);
        String prefix = "asr-" + Long.toString(System.currentTimeMillis(), 36);
        Path outPrefix = outDir.resolve(prefix);
        Path logFile = outDir.resolve(prefix + ".log");
        String lang = config.asrLanguage == null || config.asrLanguage.trim().isEmpty() ? "auto" : config.asrLanguage.trim();
        List<String> cmd = new ArrayList<String>();
        cmd.add(config.asrExe);
        cmd.add("-t");
        // whisper.cpp is a CPU-only child process in this distribution; keep it to a
        // polite core budget so transcription does not starve Minecraft/audio.
        int asrThreads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        cmd.add(String.valueOf(asrThreads));
        cmd.add("-m");
        cmd.add(config.asrModel);
        cmd.add("-f");
        cmd.add(wav.toAbsolutePath().toString());
        cmd.add("-l");
        cmd.add(lang);
        cmd.add("-otxt");
        cmd.add("-of");
        cmd.add(outPrefix.toAbsolutePath().toString());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.to(logFile.toFile()));
        File workDir = outDir.toFile();
        pb.directory(workDir);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new IOException("cannot start ASR executable: " + e.getMessage(), e);
        }
        boolean done;
        try {
            done = p.waitFor(180L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("ASR interrupted");
        }
        if (!done) {
            p.destroyForcibly();
            throw new IOException("ASR timed out after 180 s");
        }
        int exit = p.exitValue();
        if (exit != 0) {
            throw new IOException("ASR exited with code " + exit + " (log: " + logFile + ")");
        }
        Path txt = java.nio.file.Paths.get(outPrefix.toAbsolutePath().toString() + ".txt");
        if (!Files.isRegularFile(txt)) {
            throw new IOException("ASR produced no transcript file (" + txt.getFileName() + ")");
        }
        String raw = new String(Files.readAllBytes(txt), StandardCharsets.UTF_8);
        String cleaned = cleanTranscript(raw);
        if (cleaned.isEmpty()) {
            throw new IOException("ASR returned an empty transcript");
        }
        return cleaned;
    }

    static String cleanTranscript(String raw) {
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || NON_SPEECH.matcher(t).matches()) {
                continue;
            }
            Matcher m = TIMESTAMP_PREFIX.matcher(t);
            if (m.find()) {
                t = t.substring(m.end()).trim();
            }
            if (!t.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(t);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    public String languageLabel() {
        String l = config.asrLanguage == null ? "" : config.asrLanguage.toLowerCase(Locale.ROOT).trim();
        return l.isEmpty() ? "auto" : l;
    }
}
