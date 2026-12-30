package dev.chatvoice.ipc;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Launches and supervises chatvoice-tts-host.exe for one Java process.
 * Java 8 compatible. Host stdout/stderr are appended to a log file; the game
 * thread must never call start/stop/restart synchronously.
 */
public final class HostProcessManager {
    private final String exePath;
    private final String ipcDllPath;
    private final String talkerPath;
    private final String tokenizerPath;
    private final String device;
    private final String lang;
    private final String logPrefix;
    private final String accentDir;
    private final int maxAutomaticRestarts;
    private final boolean warmupWaitVoice;
    private final SecureRandom random = new SecureRandom();

    private Process process;
    private HostClient client;
    private String currentLogPath = "";
    private String currentToken = "";
    private String currentCtlPipe = "";
    private String currentAudioPipe = "";
    private int generation;
    private int automaticRestarts;
    private int lastExitCode = Integer.MIN_VALUE;

    public HostProcessManager(String exePath, String ipcDllPath, String talkerPath, String tokenizerPath,
                              String device, String lang, String logPrefix, int maxAutomaticRestarts) {
        this(exePath, ipcDllPath, talkerPath, tokenizerPath, device, lang, logPrefix, maxAutomaticRestarts, "");
    }

    public HostProcessManager(String exePath, String ipcDllPath, String talkerPath, String tokenizerPath,
                              String device, String lang, String logPrefix, int maxAutomaticRestarts,
                              String accentDir) {
        this(exePath, ipcDllPath, talkerPath, tokenizerPath, device, lang, logPrefix, maxAutomaticRestarts,
                accentDir, false);
    }

    public HostProcessManager(String exePath, String ipcDllPath, String talkerPath, String tokenizerPath,
                              String device, String lang, String logPrefix, int maxAutomaticRestarts,
                              String accentDir, boolean warmupWaitVoice) {
        this.exePath = exePath;
        this.ipcDllPath = ipcDllPath;
        this.talkerPath = talkerPath;
        this.tokenizerPath = tokenizerPath;
        this.device = device == null || device.isEmpty() ? "auto" : device;
        this.lang = lang == null || lang.isEmpty() ? "russian" : lang;
        this.logPrefix = logPrefix;
        this.accentDir = accentDir == null ? "" : accentDir;
        this.maxAutomaticRestarts = maxAutomaticRestarts;
        this.warmupWaitVoice = warmupWaitVoice;
        NativePipe.load(ipcDllPath);
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) {
            sb.append(String.format("%02x", Integer.valueOf(x & 0xFF)));
        }
        return sb.toString();
    }

    public HostClient start() throws IOException {
        if (process != null && process.isAlive()) {
            throw new IOException("host is already running");
        }
        closeOldHandle();
        final int gen = generation + 1;
        final String session = "chatvoice-j" + Long.toHexString(System.nanoTime()) + "-" + randomHex(3);
        final String ctlPipe = session + "-ctl";
        final String audioPipe = session + "-audio";
        final String token = randomHex(32);
        final File exe = new File(exePath).getAbsoluteFile();
        final File log = new File(logPrefix + "_gen" + gen + ".log");
        if (log.getParentFile() != null) {
            log.getParentFile().mkdirs();
        }
        List<String> cmd = new ArrayList<String>();
        cmd.add(exe.getPath());
        cmd.add("--serve");
        cmd.add("--pipe-ctl");
        cmd.add(ctlPipe);
        cmd.add("--pipe-audio");
        cmd.add(audioPipe);
        cmd.add("--token");
        cmd.add(token);
        cmd.add("--talker");
        cmd.add(talkerPath);
        cmd.add("--tokenizer");
        cmd.add(tokenizerPath);
        cmd.add("--device");
        cmd.add(device);
        cmd.add("--lang");
        cmd.add(lang);
        if (accentDir != null && !accentDir.isEmpty()) {
            cmd.add("--accent-dir");
            cmd.add(accentDir);
        }
        if (warmupWaitVoice) {
            cmd.add("--warmup-wait-voice-ms");
            cmd.add("8000");
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(exe.getParentFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        Process proc = pb.start();
        HostClient c;
        try {
            c = HostClient.connect(ctlPipe, audioPipe, token, 20000L);
        } catch (IOException e) {
            proc.destroyForcibly();
            try {
                proc.waitFor(3000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            throw e;
        }
        this.process = proc;
        this.client = c;
        this.currentLogPath = log.getPath();
        this.currentToken = token;
        this.currentCtlPipe = ctlPipe;
        this.currentAudioPipe = audioPipe;
        this.generation = gen;
        this.lastExitCode = Integer.MIN_VALUE;
        return c;
    }

    private void closeOldHandle() {
        if (client != null) {
            client.close();
            client = null;
        }
        process = null;
    }

    public HostClient client() {
        return client;
    }

    public boolean isAlive() {
        return process != null && process.isAlive();
    }

    public int generation() {
        return generation;
    }

    public int automaticRestartsUsed() {
        return automaticRestarts;
    }

    public String currentLogPath() {
        return currentLogPath;
    }

    public int waitForExit(long timeoutMs) throws InterruptedException {
        if (process == null) {
            return lastExitCode;
        }
        if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            lastExitCode = process.exitValue();
        }
        return lastExitCode;
    }

    /** Orderly shutdown: SHUTDOWN_COMPLETE, process exit, handles closed. */
    public int stop(long timeoutMs) {
        HostClient c = client;
        Process p = process;
        int rc = lastExitCode;
        if (c != null) {
            c.shutdown(3000L);
        }
        if (p != null) {
            try {
                if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                    p.waitFor(3000L, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
            rc = p.exitValue();
        }
        if (c != null) {
            c.close();
        }
        lastExitCode = rc;
        process = null;
        client = null;
        return rc;
    }

    /**
     * Simulates a host crash for tests: forcibly kills the process, closes
     * client handles after the readers observe the broken pipe and records
     * whether the client detected the crash.
     */
    public boolean killAndDetectCrash() {
        HostClient c = client;
        Process p = process;
        if (p == null) {
            return false;
        }
        p.destroyForcibly();
        boolean observed = false;
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            if (c != null && c.isClosed()) {
                observed = true;
                break;
            }
            if (!p.isAlive()) {
                // Give the reader threads a moment to see pipe closure.
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (c != null && c.isClosed()) {
                    observed = true;
                    break;
                }
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        try {
            p.waitFor(3000L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (c != null) {
            c.close();
        }
        lastExitCode = p.isAlive() ? Integer.MIN_VALUE : p.exitValue();
        process = null;
        client = null;
        return observed;
    }

    /**
     * One controlled restart after a crash; rejects repeated restarts beyond
     * maxAutomaticRestarts to avoid restart loops.
     */
    public HostClient restartAfterCrash() throws IOException {
        if (automaticRestarts >= maxAutomaticRestarts) {
            throw new IOException("automatic restart limit reached (" + maxAutomaticRestarts + ")");
        }
        automaticRestarts++;
        closeOldHandle();
        return start();
    }
}
