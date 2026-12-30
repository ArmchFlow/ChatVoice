package dev.chatvoice.fabric.ui.design;

import dev.chatvoice.core.model.ModelManifest;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.speech.SpeechController;
import dev.chatvoice.fabric.ui.ChatVoiceScreen;
import dev.chatvoice.fabric.ui.EngineScreen;
import dev.chatvoice.fabric.ui.FiltersScreen;
import dev.chatvoice.fabric.ui.PlayersScreen;
import dev.chatvoice.fabric.ui.SettingsScreen;
import dev.chatvoice.fabric.ui.UiPreviewScreen;
import dev.chatvoice.fabric.ui.VoiceLibraryScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Dev-only automated UI tour for visual and interaction verification:
 * {@code -Dchatvoice.uiTour=<ids|all|selftest|devicetest|deletetest>}. Ids open each screen on the title
 * screen, wait for a few frames, save a PNG and close the game. {@code selftest} runs synthetic
 * clicks (navigation, back, toggle, dropdown, filters segments, audio gain) at 427x240 and logs
 * PASS/FAIL. {@code devicetest} starts the engine and checks that switching the device restarts
 * it with the new backend. {@code deletetest} deletes the installed ru-accent package while the
 * Host is running and checks that the engine stops, deletion succeeds and the engine restarts.
 */
public final class UiTour {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private static final int WARMUP_TICKS = 24;
    private static final int AFTER_SHOT_TICKS = 14;

    private static final class Step {
        final String id;
        final Supplier<Screen> screen;

        Step(String id, Supplier<Screen> screen) {
            this.id = id;
            this.screen = screen;
        }
    }

    private final List<Step> steps = new ArrayList<Step>();
    private final File dir;
    private final String tag;
    private final boolean selfTestMode;
    private final boolean deviceTestMode;
    private final boolean installTestMode;
    private final boolean deleteTestMode;
    private final boolean pauseTestMode;
    private int ptStage;
    private int ptTicks;
    private boolean ptFound;
    private int itStage;
    private int itTicks;
    private long itStageStart;
    private boolean itAsrOk;
    private boolean itAsrLock;
    private boolean itCudaOk;
    private int stage;
    private int ticks;
    private int index;
    private int shots;
    private int warmup = WARMUP_TICKS;

    // selftest state
    private int selfStage;
    private int selfTicks;
    private int selfPass;
    private int selfFail;
    private UiContext selfCtx;
    private ChatVoiceScreen selfOverview;
    private SettingsScreen selfSettings;
    private boolean selfSpeechBefore;
    private String selfLangBefore = "";
    private String selfLangExpected = "";
    private int selfLangRow;
    private int selfMinBefore;
    private int selfMaxBefore;
    private int selfExpMin;
    private int selfExpMax;
    private double selfMinClickX;
    private double selfMaxClickX;

    // device test state
    private int dtStage;
    private int dtTicks;
    private UiContext dtCtx;
    private String dtOriginalDevice = "";
    private String dtTargetDevice = "cpu";
    private boolean dtOriginalSpeech;
    private int dtReadyCount;
    private long dtStageStart;

    // delete test state
    private int dlStage;
    private int dlTicks;
    private UiContext dlCtx;
    private boolean dlWasRunning;
    private long dlStageStart;

    private UiTour() {
        String mode = System.getProperty("chatvoice.uiTour", "").trim().toLowerCase();
        this.dir = new File(System.getProperty("chatvoice.uiTour.dir", "ui-tour"));
        this.tag = System.getProperty("chatvoice.uiTour.tag", "compact");
        Set<String> ids = new HashSet<String>();
        for (String part : mode.split("[+,]")) {
            if (!part.trim().isEmpty()) {
                ids.add(part.trim());
            }
        }
        boolean all = ids.contains("all");
        this.selfTestMode = ids.contains("selftest");
        this.deviceTestMode = ids.contains("devicetest");
        this.installTestMode = ids.contains("installtest");
        this.deleteTestMode = ids.contains("deletetest");
        this.pauseTestMode = ids.contains("pausetest");
        if (selfTestMode || deviceTestMode || installTestMode || deleteTestMode || pauseTestMode) {
            return;
        }
        boolean anyExplicit = all || ids.contains("preview") || ids.contains("overview")
                || ids.contains("players") || ids.contains("voices") || ids.contains("studio")
                || ids.contains("myvoices") || ids.contains("models") || ids.contains("filters")
                || ids.contains("engine") || ids.contains("options") || ids.contains("picker") || ids.contains("settings") || ids.contains("profiles")
                || ids.contains("title")
                || ids.contains("wizard") || ids.contains("wizard0") || ids.contains("wizard1")
                || ids.contains("wizard2") || ids.contains("wizard3");
        if (all || anyExplicit) {
            addScreens(ids, all);
        }
    }

    private void addScreens(Set<String> ids, boolean all) {
        if (all || ids.contains("preview")) {
            steps.add(new Step("preview", () -> new UiPreviewScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("overview")) {
            steps.add(new Step("overview", () -> new ChatVoiceScreen(UiContext.fromClient(null))));
        }
        if (all || ids.contains("players")) {
            steps.add(new Step("players", () -> new PlayersScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("voices")) {
            steps.add(new Step("voices", () -> new VoiceLibraryScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("studio")) {
            steps.add(new Step("studio", () -> new dev.chatvoice.fabric.ui.VoiceCreateScreen(
                    UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("myvoices")) {
            steps.add(new Step("myvoices", () -> new dev.chatvoice.fabric.ui.VoiceManagerScreen(
                    UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("models")) {
            steps.add(new Step("models", () -> new dev.chatvoice.fabric.ui.ModelsScreen(
                    UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("filters")) {
            steps.add(new Step("filters", () -> new FiltersScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("engine")) {
            steps.add(new Step("engine", () -> new EngineScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("options")) {
            steps.add(new Step("options", () -> new net.minecraft.client.gui.screens.options.OptionsScreen(
                    null, Minecraft.getInstance().options)));
        }
        if (ids.contains("title")) {
            steps.add(new Step("title", () -> new net.minecraft.client.gui.screens.TitleScreen()));
        }
        if (all || ids.contains("picker")) {
            steps.add(new Step("picker", () -> new PathPickerScreen(null, "Audio",
                    System.getProperty("user.home", ""), new String[] {"wav", "mp3", "ogg", "flac", "opus"})));
        }
        if (all || ids.contains("settings")) {
            steps.add(new Step("settings", () -> new SettingsScreen(UiContext.fromClient(null), null)));
        }
        if (all || ids.contains("profiles")) {
            steps.add(new Step("profiles", () -> new dev.chatvoice.fabric.ui.ProfileBundleScreen(
                    UiContext.fromClient(null), null)));
        }
        for (int w = 0; w < 4; w++) {
            final int start = w;
            if (all || ids.contains("wizard") || ids.contains("wizard" + w)) {
                steps.add(new Step("wizard" + w, () -> new dev.chatvoice.fabric.ui.SetupWizardScreen(
                        UiContext.fromClient(null), null, start)));
            }
        }
    }

    public static boolean enabled() {
        String p = System.getProperty("chatvoice.uiTour");
        return p != null && !p.trim().isEmpty();
    }

    public static UiTour start() {
        return enabled() ? new UiTour() : null;
    }

    public void tick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        if (selfTestMode) {
            tickSelfTest(mc);
            return;
        }
        if (deviceTestMode) {
            tickDeviceTest(mc);
            return;
        }
        if (installTestMode) {
            tickInstallTest(mc);
            return;
        }
        if (deleteTestMode) {
            tickDeleteTest(mc);
            return;
        }
        if (pauseTestMode) {
            tickPauseTest(mc);
            return;
        }
        switch (stage) {
            case 0:
                if (mc.gui.screen() != null && mc.gui.overlay() == null) {
                    ticks++;
                    if (ticks >= 20) {
                        openNext(mc);
                    }
                }
                break;
            case 1:
                ticks++;
                if (ticks == 5) {
                    applyTourScroll(mc);
                }
                if (ticks >= warmup) {
                    takeShot(mc);
                    ticks = 0;
                    stage = 2;
                }
                break;
            case 2:
                ticks++;
                if (ticks >= AFTER_SHOT_TICKS) {
                    index++;
                    openNext(mc);
                }
                break;
            case 3:
                ticks++;
                if (ticks >= 8) {
                    LOGGER.info("ChatVoice tour: done, shots={}", Integer.valueOf(shots));
                    stage = 4;
                    try {
                        mc.stop();
                    } catch (Throwable t) {
                        LOGGER.warn("ChatVoice tour: stop failed: {}", t.toString());
                    }
                }
                break;
            default:
                break;
        }
    }

    private void tickPauseTest(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (ptStage == 0) {
            ptTicks++;
            if (ptTicks >= 40 && mc.gui.screen() == null) {
                mc.setScreenAndShow(new net.minecraft.client.gui.screens.PauseScreen(true));
                ptStage = 1;
                ptTicks = 0;
                LOGGER.info("ChatVoice pause test: opened pause screen");
            }
        } else if (ptStage == 1) {
            ptTicks++;
            if (ptTicks >= 5 && !ptFound) {
                ChatVoiceMenuButton b = findPauseButton(mc);
                ptFound = b != null;
                LOGGER.info("ChatVoice pause test: button found={} bounds={}",
                        Boolean.valueOf(ptFound), b == null ? "-" :
                                b.getX() + "," + b.getY() + "," + b.getWidth() + "x" + b.getHeight());
            }
            if (ptTicks >= 20) {
                shotNamed(mc, "pause_" + tag + ".png");
                ptStage = 2;
                ptTicks = 0;
            }
        } else if (ptStage == 2) {
            ptTicks++;
            if (ptTicks >= 10) {
                ChatVoiceMenuButton b = findPauseButton(mc);
                if (b != null) {
                    b.onClick(new MouseButtonEvent(b.getX() + 5, b.getY() + 5, new MouseButtonInfo(0, 0)), false);
                    LOGGER.info("ChatVoice pause test: clicked button");
                } else {
                    LOGGER.warn("ChatVoice pause test: button missing before click");
                }
                ptStage = 3;
                ptTicks = 0;
            }
        } else if (ptStage == 3) {
            ptTicks++;
            if (ptTicks >= 10) {
                Screen screen = mc.gui.screen();
                boolean opened = screen instanceof ChatVoiceScreen;
                boolean pause = screen != null && screen.isPauseScreen();
                LOGGER.info("ChatVoice pause test: opened_chatvoice={} preserves_pause={}",
                        Boolean.valueOf(opened), Boolean.valueOf(pause));
                shotNamed(mc, "pause_open_" + tag + ".png");
                ptStage = 4;
                ptTicks = 0;
            }
        } else if (ptStage == 4) {
            ptTicks++;
            if (ptTicks >= 10) {
                LOGGER.info("ChatVoice pause test: done");
                ptStage = 5;
                try {
                    mc.stop();
                } catch (Throwable t) {
                    LOGGER.warn("ChatVoice pause test: stop failed: {}", t.toString());
                }
            }
        }
    }

    private static ChatVoiceMenuButton findPauseButton(Minecraft mc) {
        Screen screen = mc.gui.screen();
        if (screen == null) {
            return null;
        }
        List<? extends net.minecraft.client.gui.components.events.GuiEventListener> kids = screen.children();
        for (int i = 0; i < kids.size(); i++) {
            if (kids.get(i) instanceof ChatVoiceMenuButton) {
                return (ChatVoiceMenuButton) kids.get(i);
            }
        }
        return null;
    }

    private void shotNamed(Minecraft mc, String name) {
        try {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            Screenshot.grab(dir, name, mc.gameRenderer.mainRenderTarget(), 1, message -> LOGGER.info(
                    "ChatVoice pause test: saved {} ({})", name, message == null ? "" : message.getString()));
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice pause test: screenshot failed for {}: {}", name, t.toString());
        }
    }

    private void applyTourScroll(Minecraft mc) {        String prop = System.getProperty("chatvoice.uiTour.scroll", "").trim();
        if (prop.isEmpty() || mc.gui.screen() == null) {
            return;
        }
        try {
            int notches = Integer.parseInt(prop);
            int mx = mc.getWindow().getGuiScaledWidth() - 16;
            int my = 60;
            for (int i = 0; i < notches; i++) {
                mc.gui.screen().mouseScrolled(mx, my, 0.0D, -1.0D);
            }
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice tour: scroll failed: {}", t.toString());
        }
    }

    private void takeShot(Minecraft mc) {
        if (index >= steps.size()) {
            return;
        }
        Step step = steps.get(index);
        final String name = step.id + "_" + tag + ".png";
        try {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            Screenshot.grab(dir, name, mc.gameRenderer.mainRenderTarget(), 1, message -> LOGGER.info(
                    "ChatVoice tour: saved {} ({})", name, message == null ? "" : message.getString()));
            shots++;
            LOGGER.info("ChatVoice tour: shot {} requested ({}x{})", name,
                    Integer.valueOf(mc.getWindow().getGuiScaledWidth()),
                    Integer.valueOf(mc.getWindow().getGuiScaledHeight()));
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice tour: screenshot failed for {}: {}", name, t.toString());
        }
    }

    private void openNext(Minecraft mc) {
        ticks = 0;
        if (index >= steps.size()) {
            stage = 3;
            return;
        }
        Step step = steps.get(index);
        LOGGER.info("ChatVoice tour: opening {}", step.id);
        try {
            mc.setScreenAndShow(step.screen.get());
            warmup = step.id.startsWith("wizard1") ? 60 : WARMUP_TICKS;
            stage = 1;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice tour: cannot open {}: {}", step.id, t.toString());
            index++;
            openNext(mc);
        }
    }

    // ------------------------------------------------------------------ helpers

    private void click(Minecraft mc, double x, double y) {
        Screen s = mc.gui.screen();
        if (s == null) {
            return;
        }
        MouseButtonEvent ev = new MouseButtonEvent(x, y, new MouseButtonInfo(1, 0));
        s.mouseClicked(ev, false);
        s.mouseReleased(ev);
    }

    private void check(Minecraft mc, String name, boolean ok) {
        if (ok) {
            selfPass++;
        } else {
            selfFail++;
        }
        LOGGER.info("ChatVoice selftest: {} {}", ok ? "PASS" : "FAIL", name);
    }

    /** Verifies digital gain/limiter math of ChatVoiceAudioStream (0..200% volume support). */
    private boolean checkStreamGain() {
        try {
            dev.chatvoice.fabric.audio.ChatVoiceAudioStream s =
                    new dev.chatvoice.fabric.audio.ChatVoiceAudioStream();
            s.setGain(2.0f);
            float[] in = new float[] {0.25f, 0.5f, 0.8f, -0.25f};
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(in.length * 4)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (float f : in) {
                bb.putFloat(f);
            }
            if (!s.offerFloat32Le(bb.array(), in.length)) {
                return false;
            }
            java.nio.ByteBuffer out = s.read(64);
            if (out == null || out.remaining() < in.length * 2) {
                return false;
            }
            out.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            short a0 = out.getShort(0);
            short a1 = out.getShort(2);
            short a2 = out.getShort(4);
            short a3 = out.getShort(6);
            s.close();
            dev.chatvoice.fabric.audio.ChatVoiceAudioStream h =
                    new dev.chatvoice.fabric.audio.ChatVoiceAudioStream();
            h.setGain(0.5f);
            java.nio.ByteBuffer hb = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            hb.putFloat(0.5f);
            if (!h.offerFloat32Le(hb.array(), 1)) {
                return false;
            }
            java.nio.ByteBuffer ho = h.read(16);
            short h0 = ho == null ? 0 : ho.order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(0);
            h.close();
            // Production path: buffered frames are offered before playback start, so
            // the volume gain must be present on the stream from construction.
            dev.chatvoice.fabric.audio.ChatVoiceAudioStream c =
                    new dev.chatvoice.fabric.audio.ChatVoiceAudioStream(0.5f);
            java.nio.ByteBuffer cb = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            cb.putFloat(0.5f);
            if (!c.offerFloat32Le(cb.array(), 1)) {
                return false;
            }
            java.nio.ByteBuffer co = c.read(16);
            short c0 = co == null ? 0 : co.order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(0);
            c.close();
            LOGGER.info("ChatVoice selftest: stream gain samples {} {} {} {} half={} ctor={}", Short.valueOf(a0),
                    Short.valueOf(a1), Short.valueOf(a2), Short.valueOf(a3), Short.valueOf(h0), Short.valueOf(c0));
            return Math.abs(a0 - 16384) <= 2 && Math.abs(a1 - 32767) <= 1 && Math.abs(a2 - 32767) <= 1
                    && Math.abs(a3 + 16384) <= 2 && Math.abs(h0 - 8192) <= 2 && Math.abs(c0 - 8192) <= 2;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: stream gain check failed: {}", t.toString());
            return false;
        }
    }

    /** Legacy fixed_* built-in ids from before the padded profiles became default must map to base ids. */
    private boolean checkLegacyVoiceAlias() {
        try {
            boolean ok = "serena".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("fixed_serena"))
                    && "eric".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("fixed_eric"))
                    && "aiden".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("  fixed_aiden  "))
                    && "custom_testvoice".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("custom_testvoice"))
                    && "fixed_custom".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("fixed_custom"))
                    && "auto".equals(ChatVoiceConfig.mapLegacyBuiltinVoice("auto"))
                    && ChatVoiceConfig.mapLegacyBuiltinVoice(null) == null;
            LOGGER.info("ChatVoice selftest: legacy voice alias ok={}", Boolean.valueOf(ok));
            return ok;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: legacy voice alias failed: {}", t.toString());
            return false;
        }
    }

    /** Embedded manifest must parse and carry the three local runtime-package entries. */
    private boolean checkRuntimeManifest() {
        try {
            java.io.InputStream in = UiTour.class.getResourceAsStream("/assets/chatvoice/model_manifest.json");
            if (in == null) {
                return false;
            }
            String json;
            try {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
            ModelManifest m = ModelManifest.parse(json);
            String[] ids = new String[] {"runtime-cpu", "runtime-vulkan", "runtime-cuda"};
            boolean vcOk = true;
            for (String id : ids) {
                ModelManifest.Item it = m.find(id);
                if (it == null || !"runtime-package".equals(it.kind) || !it.isPackage() || it.size <= 0L
                        || it.url == null || !it.url.startsWith("https://huggingface.co/") || it.files.isEmpty()
                        || it.sha256 == null || it.sha256.length() != 64) {
                    return false;
                }
                if (!it.files.contains("msvcp140.dll") || !it.files.contains("msvcp140_1.dll")
                        || !it.files.contains("vcruntime140.dll") || !it.files.contains("vcruntime140_1.dll")
                        || !it.files.contains("vcomp140.dll")) {
                    vcOk = false;
                }
            }
            ModelManifest.Item talker = m.find("qwen-talker");
            ModelManifest.Item whisper = m.find("whisper-model");
            boolean pathsOk = talker != null
                    && "qwen3-tts-1.7b-ru-stress/talker-q8_0.gguf".equals(talker.path)
                    && talker.url.startsWith("https://huggingface.co/ArmchFlow/ChatVoice/resolve/main/")
                    && whisper != null && "whisper/ggml-small-q8_0.bin".equals(whisper.path)
                    && whisper.url.startsWith("https://huggingface.co/ArmchFlow/ChatVoice/resolve/main/");
            ModelManifest.Item accent = m.find("ru-accent");
            boolean accentOk = accent != null && "accent-package".equals(accent.kind) && accent.isPackage()
                    && "accent/ruaccent".equals(accent.path)
                    && accent.url != null && accent.url.startsWith("https://huggingface.co/ArmchFlow/ChatVoice/resolve/main/accent/")
                    && accent.sha256 != null && accent.sha256.length() == 64
                    && accent.files.contains("onnxruntime.dll") && accent.files.contains("dict/accents.bin")
                    && accent.files.contains("nn/omograph/model.onnx");
            boolean ok = pathsOk && talker != null && m.find("whisper-binary") != null
                    && m.items.size() == 8 && accentOk && vcOk;
            LOGGER.info("ChatVoice selftest: runtime manifest items={} ok={}", Integer.valueOf(m.items.size()),
                    Boolean.valueOf(ok));
            return ok;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: runtime manifest check failed: {}", t.toString());
            return false;
        }
    }

    /** Explicit device must pick that runtime bundle's Host, not a previously discovered one. */
    private boolean checkRuntimeBundleResolution() {
        ChatVoiceConfig cfg = selfCtx.config;
        String deviceBefore = cfg.device;
        String hostBefore = cfg.hostExe;
        try {
            boolean tested = false;
            boolean ok = true;
            for (String bundle : new String[] {"cuda", "vulkan", "cpu"}) {
                Path exe = cfg.storage().runtimeDir(bundle).resolve("chatvoice-tts-host.exe");
                if (!Files.isRegularFile(exe)) {
                    continue;
                }
                tested = true;
                cfg.device = bundle;
                cfg.refreshDerivedPaths();
                String norm = cfg.hostExe == null ? "" : cfg.hostExe.replace('\\', '/');
                String expected = bundle;
                if ("cuda".equals(bundle) && !GpuPolicy.cudaAllowed()) {
                    expected = GpuPolicy.hasSystemDll("vulkan-1.dll") ? "vulkan" : "cpu";
                }
                if (!norm.endsWith("/engine/runtime/" + expected + "/chatvoice-tts-host.exe")) {
                    ok = false;
                }
            }
            LOGGER.info("ChatVoice selftest: runtime bundle resolution tested={} ok={}",
                    Boolean.valueOf(tested), Boolean.valueOf(ok));
            return !tested || ok;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: runtime bundle check failed: {}", t.toString());
            return false;
        } finally {
            cfg.device = deviceBefore;
            cfg.refreshDerivedPaths();
            if (hostBefore != null && !hostBefore.isEmpty() && cfg.hostExe.isEmpty()) {
                cfg.hostExe = hostBefore;
            }
        }
    }

    /** Portable shared storage layout and embedded CPU/Vulkan runtime bootstrap. */
    private boolean checkPortableStorage() {
        try {
            ChatVoiceConfig cfg = selfCtx.config;
            dev.chatvoice.core.storage.ChatVoiceStorage st = cfg.storage();
            boolean layout = st != null && st.storageFile().equals(st.storageHome().resolve("storage.json"))
                    && st.dataDir().startsWith(st.storageHome().normalize())
                    && st.runtimeDir("cpu").startsWith(st.dataDir())
                    && st.whisperModelFile().getFileName().toString().equals("ggml-small-q8_0.bin")
                    && st.whisperModelFile().getParent().getFileName().toString().equals("whisper");
            String local = System.getenv("LOCALAPPDATA");
            String homeProp = System.getProperty("chatvoice.storageHome", "").trim();
            boolean defaultHome = !homeProp.isEmpty() || local == null || local.trim().isEmpty()
                    || st.storageHome().equals(new File(local, "ChatVoice").toPath().toAbsolutePath().normalize());
            boolean portable = st != null && defaultHome
                    && st.defaultModelsDir().equals(st.dataDir().resolve("models"));
            boolean runtime = cfg.hasRuntimeBundle("cpu") && cfg.hasRuntimeBundle("vulkan")
                    && Files.isRegularFile(st.ipcDll());
            LOGGER.info("ChatVoice selftest: portable storage layout={} portable={} runtime={}",
                    Boolean.valueOf(layout), Boolean.valueOf(portable), Boolean.valueOf(runtime));
            return layout && portable && runtime;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: portable storage check failed: {}", t.toString());
            return false;
        }
    }

    /** Manifest size totals shown on Models tab and used for install weights. */
    private boolean checkInstallTotals() {
        try {
            dev.chatvoice.fabric.model.ModelManager mm = selfCtx.modelManager;
            long all = mm.manifestTotalBytes();
            long qwen = mm.itemsTotalBytes("qwen-talker", "qwen-tokenizer");
            long asr = mm.itemsTotalBytes("whisper-binary", "whisper-model");
            long rt = mm.itemsTotalBytes("runtime-cpu", "runtime-vulkan", "runtime-cuda");
            long accent = mm.itemsTotalBytes("ru-accent");
            boolean ok = all == 3771577771L && qwen == 2370598880L && asr == 269875206L
                    && rt == 640142670L && accent == 490961015L && qwen + asr + rt + accent == all;
            LOGGER.info("ChatVoice selftest: install totals all={} qwen={} asr={} runtime={} accent={} ok={}",
                    Long.valueOf(all), Long.valueOf(qwen), Long.valueOf(asr), Long.valueOf(rt),
                    Long.valueOf(accent), Boolean.valueOf(ok));
            return ok;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: install totals check failed: {}", t.toString());
            return false;
        }
    }

    private boolean checkGpuPolicy() {
        java.util.List<GpuPolicy.GpuDevice> hybrid = new java.util.ArrayList<GpuPolicy.GpuDevice>();
        hybrid.add(new GpuPolicy.GpuDevice("Vulkan0", "Intel UHD Graphics", "IGPU", 8000.0D, 16000.0D));
        hybrid.add(new GpuPolicy.GpuDevice("Vulkan1", "NVIDIA GeForce RTX 3060 Laptop GPU", "GPU", 6000.0D, 6144.0D));
        java.util.List<GpuPolicy.GpuDevice> tight = new java.util.ArrayList<GpuPolicy.GpuDevice>();
        tight.add(new GpuPolicy.GpuDevice("Vulkan0", "Intel UHD Graphics", "IGPU", 8000.0D, 16000.0D));
        tight.add(new GpuPolicy.GpuDevice("Vulkan1", "NVIDIA GeForce RTX 3060 Laptop GPU", "GPU", 3000.0D, 6144.0D));
        java.util.List<GpuPolicy.GpuDevice> igpuOnly = new java.util.ArrayList<GpuPolicy.GpuDevice>();
        igpuOnly.add(new GpuPolicy.GpuDevice("Vulkan0", "AMD Radeon 680M", "IGPU", 6000.0D, 16000.0D));
        GpuPolicy.GpuDevice rx570 = new GpuPolicy.GpuDevice("Vulkan0", "Radeon RX 570", "GPU", 3000.0D, 4096.0D);
        GpuPolicy.GpuDevice sixLow = new GpuPolicy.GpuDevice("Vulkan0", "NVIDIA GeForce GTX 1660", "GPU", 3000.0D,
                6144.0D);
        GpuPolicy.GpuDevice igpu = new GpuPolicy.GpuDevice("Vulkan0", "AMD Radeon 680M", "IGPU", 6000.0D, 16000.0D);
        boolean ok = GpuPolicy.isRtx50Name("NVIDIA GeForce RTX 5090 Laptop GPU")
                && GpuPolicy.isRtx50Name("NVIDIA GeForce RTX 5060 Ti")
                && !GpuPolicy.isRtx50Name("NVIDIA GeForce RTX 3060 Ti")
                && !GpuPolicy.isRtx50Name("NVIDIA RTX 5000 Ada Generation")
                && GpuPolicy.isLegacyNvidiaName("NVIDIA GeForce GTX 970")
                && !GpuPolicy.isLegacyNvidiaName("NVIDIA GeForce GTX 1660 Super")
                && GpuPolicy.isNvidiaName("NVIDIA GeForce RTX 3060 Ti")
                && !GpuPolicy.isNvidiaName("AMD Radeon 680M")
                && "Vulkan1".equals(GpuPolicy.choosePreferredVulkanDevice(hybrid))
                && "cpu".equals(GpuPolicy.choosePreferredVulkanDevice(tight))
                && "Vulkan0".equals(GpuPolicy.choosePreferredVulkanDevice(igpuOnly))
                && !rx570.supportedForGpu() && rx570.lowTotalVram() && !rx570.lowFreeVram() && !rx570.integrated()
                && sixLow.supportedForGpu() && sixLow.lowFreeVram()
                && igpu.supportedForGpu() && igpu.integrated() && igpu.label().contains("6000/16000 MB");
        LOGGER.info("ChatVoice selftest: gpu policy ok={}", Boolean.valueOf(ok));
        return ok;
    }

    /** Embedded bootstrap resources exist inside the mod JAR (CPU/Vulkan runtime + IPC DLL). */
    private boolean checkEmbeddedBootstrap() {
        try {
            String[] names = new String[] {"chatvoice-ipc.dll", "runtime-cpu.zip", "runtime-vulkan.zip"};
            boolean ok = true;
            for (String n : names) {
                java.io.InputStream in = UiTour.class.getResourceAsStream("/assets/chatvoice/bootstrap/" + n);
                if (in == null) {
                    ok = false;
                } else {
                    in.close();
                }
            }
            boolean noCudaZip = UiTour.class.getResourceAsStream(
                    "/assets/chatvoice/bootstrap/runtime-cuda.zip") == null;
            boolean vcBundled = zipContains("/assets/chatvoice/bootstrap/runtime-cpu.zip", "msvcp140.dll")
                    && zipContains("/assets/chatvoice/bootstrap/runtime-cpu.zip", "vcruntime140.dll")
                    && zipContains("/assets/chatvoice/bootstrap/runtime-cpu.zip", "vcomp140.dll")
                    && zipContains("/assets/chatvoice/bootstrap/runtime-vulkan.zip", "msvcp140.dll")
                    && zipContains("/assets/chatvoice/bootstrap/runtime-vulkan.zip", "vcruntime140.dll")
                    && zipContains("/assets/chatvoice/bootstrap/runtime-vulkan.zip", "vcomp140.dll");
            LOGGER.info("ChatVoice selftest: embedded bootstrap ok={} cudaZipAbsent={} vcBundled={}",
                    Boolean.valueOf(ok), Boolean.valueOf(noCudaZip), Boolean.valueOf(vcBundled));
            return ok && noCudaZip && vcBundled;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: embedded bootstrap check failed: {}", t.toString());
            return false;
        }
    }

    /** Bundled lightweight audio decoders are on the runtime classpath and conversion outputs 24 kHz mono WAV. */
    private boolean checkAudioLibs() {
        Path tmp = null;
        try {
            Class.forName("javazoom.spi.mpeg.sampled.file.MpegAudioFileReader");
            Class.forName("javazoom.spi.mpeg.sampled.convert.MpegFormatConversionProvider");
            Class.forName("com.jcraft.jorbis.VorbisFile");
            Class.forName("com.jcraft.jorbis.DspState");
            Class.forName("org.jflac.sound.spi.FlacAudioFileReader");
            Class.forName("org.jflac.sound.spi.FlacFormatConversionProvider");
            Class.forName("io.github.jaredmdobson.concentus.OpusDecoder");
            tmp = Files.createTempDirectory("chatvoice_selftest_audio_");
            Path src = tmp.resolve("in.wav");
            Path dst = tmp.resolve("out.wav");
            writePcm16Wav(src, 16000, 0.25D, 2);
            dev.chatvoice.fabric.audio.AudioTranscoder.ConvertResult shortRes =
                    dev.chatvoice.fabric.audio.AudioTranscoder.convert(src, dst);
            byte[] head = Files.readAllBytes(dst);
            boolean header = head.length > 44 && head[0] == 'R' && head[1] == 'I'
                    && (head[24] & 0xFF) == 0xC0 && (head[25] & 0xFF) == 0x5D
                    && (head[22] & 0xFF) == 1 && (head[34] & 0xFF) == 16;
            Path longSrc = tmp.resolve("long.wav");
            Path longDst = tmp.resolve("long.wav.out.wav");
            writePcm16Wav(longSrc, 8000, 31.0D, 1);
            dev.chatvoice.fabric.audio.AudioTranscoder.ConvertResult longRes =
                    dev.chatvoice.fabric.audio.AudioTranscoder.convert(longSrc, longDst);
            boolean outOk = header && head.length > 44 && !shortRes.trimmed
                    && longRes.trimmed && longRes.frames == 720000L;
            LOGGER.info("ChatVoice selftest: audio libs/convert ok={}", Boolean.valueOf(outOk));
            return outOk;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: audio libs/convert failed: {}", t.toString());
            return false;
        } finally {
            if (tmp != null) {
                try (java.util.stream.Stream<Path> s = Files.list(tmp)) {
                    s.forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Throwable ignored) {
                            // ignore
                        }
                    });
                } catch (Throwable ignored) {
                    // ignore
                }
                try {
                    Files.deleteIfExists(tmp);
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }
    }

    private static void writePcm16Wav(Path path, int rate, double seconds, int channels) throws java.io.IOException {
        int frames = (int) Math.round(rate * seconds);
        int frameBytes = channels * 2;
        int dataBytes = frames * frameBytes;
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44 + dataBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + dataBytes)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) channels).putInt(rate).putInt(rate * frameBytes).putShort((short) frameBytes)
                .putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(dataBytes);
        for (int i = 0; i < frames; i++) {
            short s = (short) (Math.sin(2.0D * Math.PI * 440.0D * i / rate) * 8000.0D);
            for (int c = 0; c < channels; c++) {
                b.putShort(s);
            }
        }
        Files.write(path, b.array());
    }

    /** Diagnostics ZIP is created locally with report/probe/settings and no network access. */
    private boolean checkDiagnosticsExport() {
        Path zip = null;
        try {
            zip = dev.chatvoice.fabric.runtime.DiagnosticsExporter.export(selfCtx.config, selfCtx.hardwareProbe,
                    selfCtx.controller);
            boolean ok = Files.isRegularFile(zip);
            try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zip.toFile())) {
                ok = ok && zf.getEntry("report.txt") != null && zf.getEntry("probe.json") != null
                        && zf.getEntry("settings.sanitized.json") != null;
                java.util.zip.ZipEntry rep = zf.getEntry("report.txt");
                if (rep != null) {
                    try (java.io.InputStream in = zf.getInputStream(rep)) {
                        String txt = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        ok = ok && txt.contains("modVersion=") && txt.contains("gpuDevices:")
                                && txt.contains("configDevice=");
                    }
                }
            }
            LOGGER.info("ChatVoice selftest: diagnostics export ok={} file={}", Boolean.valueOf(ok),
                    zip.getFileName().toString());
            return ok;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice selftest: diagnostics export failed: {}", t.toString());
            return false;
        } finally {
            if (zip != null) {
                try {
                    Files.deleteIfExists(zip);
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }
    }

    private static boolean zipContains(String resource, String entryName) {
        java.io.InputStream in = UiTour.class.getResourceAsStream(resource);
        if (in == null) {
            return false;
        }
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
            java.util.zip.ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (entryName.equals(e.getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private void stopWithTourDone(Minecraft mc) {
        LOGGER.info("ChatVoice tour: done, shots=0");
        try {
            mc.stop();
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice tour: stop failed: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ selftest

    private void tickSelfTest(Minecraft mc) {
        if (mc.gui.screen() == null || mc.gui.overlay() != null) {
            return;
        }
        if (selfStage == 0) {
            selfTicks++;
            if (selfTicks < 20) {
                return;
            }
            int gw = mc.getWindow().getGuiScaledWidth();
            int gh = mc.getWindow().getGuiScaledHeight();
            if (gw != 427 || gh != 240) {
                LOGGER.warn("ChatVoice selftest: expected 427x240 GUI, got {}x{}", Integer.valueOf(gw),
                        Integer.valueOf(gh));
                selfStage = 90;
                selfTicks = 0;
                return;
            }
            selfCtx = UiContext.fromClient(null);
            selfOverview = new ChatVoiceScreen(selfCtx);
            mc.setScreenAndShow(selfOverview);
            selfTicks = 0;
            selfStage = 1;
            return;
        }
        if (selfStage == 90) {
            selfTicks++;
            if (selfTicks >= 8) {
                stopWithTourDone(mc);
                selfStage = 91;
            }
            return;
        }
        if (selfStage == 91) {
            return;
        }
        selfTicks++;
        if (selfTicks < 6) {
            return;
        }
        selfTicks = 0;
        switch (selfStage) {
            case 1:
                click(mc, 52, 69);
                selfStage = 2;
                break;
            case 2:
                check(mc, "nav_players", mc.gui.screen() instanceof PlayersScreen);
                selfStage = 3;
                break;
            case 3:
                click(mc, 410, 15);
                selfStage = 4;
                break;
            case 4:
                check(mc, "back_to_overview", mc.gui.screen() instanceof ChatVoiceScreen);
                selfStage = 5;
                break;
            case 5:
                selfSettings = new SettingsScreen(selfCtx, null);
                mc.setScreenAndShow(selfSettings);
                selfSpeechBefore = selfCtx.config.speechEnabled;
                selfStage = 6;
                break;
            case 6:
                click(mc, 256, 83);
                selfStage = 7;
                break;
            case 7:
                check(mc, "toggle_speech", selfCtx.config.speechEnabled != selfSpeechBefore);
                click(mc, 256, 83);
                selfStage = 8;
                break;
            case 8:
                check(mc, "toggle_speech_restore", selfCtx.config.speechEnabled == selfSpeechBefore);
                selfLangBefore = selfCtx.config.language == null ? "auto" : selfCtx.config.language;
                if ("english".equals(selfLangBefore)) {
                    selfLangRow = 0;
                    selfLangExpected = "russian";
                } else {
                    selfLangRow = 1;
                    selfLangExpected = "english";
                }
                selfSettings.mouseScrolled(200.0D, 100.0D, 0.0D, -1.0D);
                click(mc, 200, 205);
                selfStage = 9;
                break;
            case 9:
                click(mc, 200, 95 + selfLangRow * 11 + 5);
                selfStage = 10;
                break;
            case 10:
                check(mc, "dropdown_language", selfLangExpected.equals(selfCtx.config.language));
                selfCtx.config.language = selfLangBefore;
                selfCtx.config.save();
                selfMinBefore = selfCtx.config.minChars;
                selfMaxBefore = selfCtx.config.maxChars;
                if (selfMinBefore == 5) {
                    selfExpMin = 8;
                    selfMinClickX = 334.0D;
                } else {
                    selfExpMin = 5;
                    selfMinClickX = 285.0D;
                }
                if (selfMaxBefore == 300) {
                    selfExpMax = 200;
                    selfMaxClickX = 188.0D;
                } else {
                    selfExpMax = 300;
                    selfMaxClickX = 237.0D;
                }
                mc.setScreenAndShow(new FiltersScreen(selfCtx, null));
                selfStage = 11;
                break;
            case 11:
                click(mc, selfMinClickX, 73.0D);
                selfStage = 12;
                break;
            case 12:
                check(mc, "filters_min_segment", selfCtx.config.minChars == selfExpMin);
                click(mc, selfMaxClickX, 105.0D);
                selfStage = 13;
                break;
            case 13:
                check(mc, "filters_max_segment", selfCtx.config.maxChars == selfExpMax);
                check(mc, "stream_gain", checkStreamGain());
                check(mc, "legacy_voice_alias", checkLegacyVoiceAlias());
                check(mc, "runtime_manifest", checkRuntimeManifest());
                check(mc, "runtime_bundle_resolution", checkRuntimeBundleResolution());
                check(mc, "portable_storage", checkPortableStorage());
                check(mc, "install_totals", checkInstallTotals());
                check(mc, "gpu_policy", checkGpuPolicy());
                check(mc, "embedded_bootstrap", checkEmbeddedBootstrap());
                check(mc, "audio_libs", checkAudioLibs());
                check(mc, "diagnostics_export", checkDiagnosticsExport());
                selfCtx.config.minChars = selfMinBefore;
                selfCtx.config.maxChars = selfMaxBefore;
                selfCtx.config.save();
                selfStage = 14;
                break;
            case 14:
                LOGGER.info("ChatVoice selftest: done {}/{}", Integer.valueOf(selfPass), Integer.valueOf(selfFail));
                stopWithTourDone(mc);
                selfStage = 16;
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ optional package install test

    private void tickInstallTest(Minecraft mc) {
        if (mc.gui.screen() == null || mc.gui.overlay() != null) {
            return;
        }
        itTicks++;
        if (itStage == 0) {
            if (itTicks < 20) {
                return;
            }
            itTicks = 0;
            selfCtx = UiContext.fromClient(null);
            if (selfCtx.config.hasModelPaths() && selfCtx.modelManager.asrInstalled()) {
                LOGGER.info("ChatVoice installtest: ASR already installed, starting CUDA step");
            }
            LOGGER.info("ChatVoice installtest: starting ASR install");
            selfCtx.modelManager.installAsr();
            itStage = 1;
            itStageStart = System.currentTimeMillis();
            return;
        }
        dev.chatvoice.fabric.model.ModelManager mm = selfCtx.modelManager;
        long waited = System.currentTimeMillis() - itStageStart;
        if (itStage == 1) {
            if (mm.busy()) {
                if (waited > 180000L) {
                    itAsrOk = false;
                    LOGGER.warn("ChatVoice installtest: ASR timeout msg={}", mm.globalMessage());
                    finishInstallTest(mc, false);
                }
                return;
            }
            itAsrOk = mm.asrInstalled() && mm.asrVerified();
            mm.installAsr();
            itAsrLock = !mm.busy() && mm.asrInstalled() && mm.asrVerified();
            LOGGER.info("ChatVoice installtest: ASR ok={} lock={} msg={}", Boolean.valueOf(itAsrOk),
                    Boolean.valueOf(itAsrLock), mm.globalMessage());
            itCudaOk = itAsrOk && itAsrLock;
            if (selfCtx.config.hasRuntimeBundle("cuda")) {
                mm.installCudaRuntime();
                boolean cudaLock = !mm.busy();
                itCudaOk = itCudaOk && cudaLock;
                startAccentInstallTest(mc, mm);
                return;
            }
            LOGGER.info("ChatVoice installtest: starting CUDA install");
            mm.installCudaRuntime();
            itStage = 2;
            itStageStart = System.currentTimeMillis();
            return;
        }
        if (itStage == 2) {
            if (mm.busy()) {
                if (waited > 240000L) {
                    LOGGER.warn("ChatVoice installtest: CUDA timeout msg={}", mm.globalMessage());
                    finishInstallTest(mc, false);
                }
                return;
            }
            boolean cuda = selfCtx.config.hasRuntimeBundle("cuda");
            boolean files = Files.isRegularFile(selfCtx.config.storage().runtimeDir("cuda")
                    .resolve("chatvoice-tts-host.exe"))
                    && Files.isRegularFile(selfCtx.config.storage().runtimeDir("cuda").resolve("ggml-cuda.dll"));
            mm.installCudaRuntime();
            boolean lock = !mm.busy();
            itCudaOk = cuda && files && lock && itAsrOk && itAsrLock;
            LOGGER.info("ChatVoice installtest: CUDA ready={} files={} lock={} msg={}", Boolean.valueOf(cuda),
                    Boolean.valueOf(files), Boolean.valueOf(lock), mm.globalMessage());
            startAccentInstallTest(mc, mm);
            return;
        }
        if (itStage == 3) {
            if (mm.busy()) {
                if (waited > 360000L) {
                    LOGGER.warn("ChatVoice installtest: accent timeout msg={}", mm.globalMessage());
                    finishInstallTest(mc, false);
                }
                return;
            }
            Path accentDir = selfCtx.config.storage().accentDir();
            boolean accent = mm.accentInstalled();
            boolean files = Files.isRegularFile(accentDir.resolve("onnxruntime.dll"))
                    && Files.isRegularFile(accentDir.resolve("dict").resolve("accents.bin"))
                    && Files.isRegularFile(accentDir.resolve("nn").resolve("omograph").resolve("model.onnx"))
                    && Files.isRegularFile(accentDir.resolve("accent_manifest.json"))
                    && Files.isRegularFile(accentDir.resolve(".package-sha256"));
            mm.installAccent();
            boolean lock = !mm.busy();
            boolean ok = itCudaOk && accent && files && lock;
            LOGGER.info("ChatVoice installtest: accent ready={} files={} lock={} msg={}", Boolean.valueOf(accent),
                    Boolean.valueOf(files), Boolean.valueOf(lock), mm.globalMessage());
            finishInstallTest(mc, ok);
        }
    }

    private void startAccentInstallTest(Minecraft mc, dev.chatvoice.fabric.model.ModelManager mm) {
        if (mm.accentInstalled()) {
            mm.installAccent();
            boolean lock = !mm.busy();
            boolean ok = itCudaOk && lock;
            LOGGER.info("ChatVoice installtest: accent already installed lock={} msg={}", Boolean.valueOf(lock),
                    mm.globalMessage());
            finishInstallTest(mc, ok);
            return;
        }
        LOGGER.info("ChatVoice installtest: starting accent install");
        mm.installAccent();
        itStage = 3;
        itStageStart = System.currentTimeMillis();
    }

    private void finishInstallTest(Minecraft mc, boolean ok) {
        LOGGER.info("ChatVoice installtest: {}", ok ? "PASS" : "FAIL");
        stopWithTourDone(mc);
        itStage = 90;
    }

    // ------------------------------------------------------------------ device switch test

    private static String readLogs(Minecraft mc) {
        try {
            Path p = mc.gameDirectory != null ? mc.gameDirectory.toPath().resolve("logs").resolve("latest.log")
                    : new File("logs/latest.log").toPath();
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return "";
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while (needle != null && !needle.isEmpty()) {
            int at = text.indexOf(needle, idx);
            if (at < 0) {
                break;
            }
            count++;
            idx = at + needle.length();
        }
        return count;
    }

    private static String lastReadyLine(String log) {
        String last = "";
        for (String line : log.split("\r?\n")) {
            if (line.contains("ChatVoice engine ready (device=")) {
                last = line;
            }
        }
        return last;
    }

    private void finishDeviceTest(Minecraft mc) {
        if (dtCtx != null) {
            dtCtx.config.device = dtOriginalDevice;
            dtCtx.config.speechEnabled = dtOriginalSpeech;
            dtCtx.config.save();
        }
        LOGGER.info("ChatVoice selftest: device test done {}/{}", Integer.valueOf(selfPass), Integer.valueOf(selfFail));
        stopWithTourDone(mc);
        dtStage = 90;
    }

    private void tickDeviceTest(Minecraft mc) {
        if (mc.gui.screen() == null || mc.gui.overlay() != null) {
            return;
        }
        dtTicks++;
        if (dtStage == 0) {
            if (dtTicks < 20) {
                return;
            }
            dtTicks = 0;
            dtCtx = UiContext.fromClient(null);
            if (!dtCtx.config.hasHostPaths() || !dtCtx.config.hasModelPaths()) {
                LOGGER.warn("ChatVoice devicetest: SKIP (host or model not found)");
                dtOriginalDevice = dtCtx.config.device;
                dtOriginalSpeech = dtCtx.config.speechEnabled;
                finishDeviceTest(mc);
                return;
            }
            dtOriginalDevice = dtCtx.config.device == null ? "auto" : dtCtx.config.device;
            dtOriginalSpeech = dtCtx.config.speechEnabled;
            dtCtx.config.speechEnabled = true;
            dtCtx.config.device = "auto";
            mc.setScreenAndShow(new EngineScreen(dtCtx, null));
            dtStageStart = System.currentTimeMillis();
            LOGGER.info("ChatVoice devicetest: starting engine (device=auto)");
            dtCtx.controller.startEngine();
            dtStage = 1;
            return;
        }
        if (dtStage == 90) {
            return;
        }
        if (dtTicks < 5) {
            return;
        }
        dtTicks = 0;
        String state = dtCtx.controller.engineStateLabel();
        long waited = System.currentTimeMillis() - dtStageStart;
        if (dtStage == 1) {
            if ("ready".equals(state)) {
                check(mc, "device_auto_ready", true);
                String log = readLogs(mc);
                dtReadyCount = countOccurrences(log, "ChatVoice engine ready (device=");
                dtTargetDevice = dtCtx.config.hasRuntimeBundle("cuda") ? "cuda" : "cpu";
                int targetX = "cuda".equals(dtTargetDevice) ? 260 : 370;
                LOGGER.info("ChatVoice devicetest: clicking {} segment (current device=auto)",
                        dtTargetDevice.toUpperCase(java.util.Locale.ROOT));
                dtStageStart = System.currentTimeMillis();
                click(mc, targetX, 73);
                dtStage = 2;
            } else if ("error".equals(state) || waited > 300000L) {
                check(mc, "device_auto_ready", false);
                finishDeviceTest(mc);
            }
        } else if (dtStage == 2) {
            if ("ready".equals(state)) {
                String log = readLogs(mc);
                String last = lastReadyLine(log);
                int readyCount = countOccurrences(log, "ChatVoice engine ready (device=");
                boolean restartLogged = log.contains("ChatVoice engine restarting (device=" + dtTargetDevice + ")");
                boolean ok = dtTargetDevice.equals(dtCtx.config.device) && readyCount > dtReadyCount
                        && last.contains("engine ready (device=" + dtTargetDevice + ",") && restartLogged;
                check(mc, "device_switch_" + dtTargetDevice, ok);
                finishDeviceTest(mc);
            } else if ((("error".equals(state) && waited > 3000L) || waited > 240000L)) {
                check(mc, "device_switch_" + dtTargetDevice, false);
                finishDeviceTest(mc);
            }
        }
    }

    // ------------------------------------------------------------------ accent package delete test

    private void tickDeleteTest(Minecraft mc) {
        if (mc.gui.screen() == null || mc.gui.overlay() != null || dlStage == 90) {
            return;
        }
        dlTicks++;
        if (dlStage == 0) {
            if (dlTicks < 20) {
                return;
            }
            dlTicks = 0;
            dlCtx = UiContext.fromClient(null);
            if (!dlCtx.modelManager.accentInstalled()) {
                LOGGER.info("ChatVoice deletetest: SKIP (accent package not installed)");
                finishDeleteTest(mc, true, "skipped");
                return;
            }
            if (!dlCtx.config.hasHostPaths() || !dlCtx.config.hasModelPaths()) {
                LOGGER.warn("ChatVoice deletetest: SKIP (host or model not found)");
                finishDeleteTest(mc, true, "skipped");
                return;
            }
            dlCtx.config.speechEnabled = true;
            dlCtx.config.save();
            LOGGER.info("ChatVoice deletetest: starting engine before delete");
            dlCtx.controller.startEngine();
            dlStageStart = System.currentTimeMillis();
            dlStage = 1;
            return;
        }
        if (dlTicks < 5) {
            return;
        }
        dlTicks = 0;
        long waited = System.currentTimeMillis() - dlStageStart;
        String state = dlCtx.controller.engineStateLabel();
        if (dlStage == 1) {
            if ("ready".equals(state)) {
                final SpeechController.MaintenanceStop stop = dlCtx.controller.stopEngineForMaintenance();
                dlWasRunning = stop.wasRunning();
                dlStageStart = System.currentTimeMillis();
                dlCtx.modelManager.deleteManaged("ru-accent", stop.latch(), new Runnable() {
                    @Override
                    public void run() {
                        dlCtx.controller.resumeAfterMaintenance(stop.wasRunning());
                    }
                });
                LOGGER.info("ChatVoice deletetest: delete requested while engine ready wasRunning={}",
                        Boolean.valueOf(dlWasRunning));
                dlStage = 2;
            } else if ("error".equals(state) || waited > 180000L) {
                LOGGER.warn("ChatVoice deletetest: engine not ready state={} msg={}", state,
                        dlCtx.controller.engineError());
                finishDeleteTest(mc, false, "engine_not_ready");
            }
            return;
        }
        if (dlStage != 2) {
            return;
        }
        dev.chatvoice.fabric.model.ModelManager mm = dlCtx.modelManager;
        if (mm.busy()) {
            if (waited > 30000L) {
                LOGGER.warn("ChatVoice deletetest: timeout while deleting msg={}", mm.globalMessage());
                finishDeleteTest(mc, false, "timeout");
            }
            return;
        }
        Path accentDir = dlCtx.config.storage().accentDir();
        boolean installed = mm.accentInstalled();
        boolean gone = !Files.exists(accentDir);
        String msg = mm.globalMessage();
        boolean deletedMsg = msg != null && msg.startsWith("Deleted managed item: ru-accent");
        if (gone && !installed && deletedMsg) {
            if (!dlWasRunning || "ready".equals(state)) {
                LOGGER.info("ChatVoice deletetest: deleted gone={} installed={} wasRunning={} state={} msg={}",
                        Boolean.valueOf(gone), Boolean.valueOf(installed), Boolean.valueOf(dlWasRunning), state, msg);
                finishDeleteTest(mc, !dlWasRunning || "ready".equals(state), "deleted");
            } else if ("error".equals(state) || waited > 60000L) {
                LOGGER.warn("ChatVoice deletetest: restart failed state={} err={}", state,
                        dlCtx.controller.engineError());
                finishDeleteTest(mc, false, "restart_failed");
            }
        } else if (waited > 5000L) {
            LOGGER.warn("ChatVoice deletetest: delete not completed gone={} installed={} msg={}", Boolean.valueOf(gone),
                    Boolean.valueOf(installed), msg);
            finishDeleteTest(mc, false, "delete_failed");
        }
    }

    private void finishDeleteTest(Minecraft mc, boolean ok, String detail) {
        check(mc, "delete_accent_while_host_running", ok);
        LOGGER.info("ChatVoice deletetest: {} ({})", ok ? "PASS" : "FAIL", detail);
        stopWithTourDone(mc);
        dlStage = 90;
    }
}
