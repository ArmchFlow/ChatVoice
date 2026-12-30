package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.model.ModelManifest;
import dev.chatvoice.fabric.model.HardwareProbe;
import dev.chatvoice.fabric.model.ModelManager;
import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.FolderPicker;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiDropdown;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiInfoMarker;
import dev.chatvoice.fabric.ui.design.UiProgressBar;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiStepItem;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** First-run wizard in the shared dashboard shell: sidebar steps, content cards, footer row. */
public final class SetupWizardScreen extends BaseChatVoiceScreen {
    private static final String[] DEVICES = new String[] {"auto", "cuda", "vulkan", "cpu"};
    private static final String[] QWEN_IDS = new String[] {"qwen-talker", "qwen-tokenizer"};
    private static final String[] ASR_IDS = new String[] {"whisper-binary", "whisper-model"};
    private static final String[] CUDA_IDS = new String[] {"runtime-cuda"};
    private static final String[] DESC_KEYS = new String[] {
            "chatvoice.wizard.desc1", "chatvoice.wizard.desc2", "chatvoice.wizard.desc3", "chatvoice.wizard.desc4"};

    private static final class Para {
        final String text;
        final int color;
        final int maxLines;
        final int y;

        Para(String text, int color, int maxLines, int y) {
            this.text = text;
            this.color = color;
            this.maxLines = maxLines;
            this.y = y;
        }
    }

    private final HardwareProbe probe;
    private final List<Para> paras = new ArrayList<Para>();
    private int step;
    private int cardTop;
    private int cardH;
    private int footerY;
    private boolean modelStepEntered;
    private String lastSig = "";
    private String stepError = "";
    private int pickerTarget = -1;
    private UiButton backButton;
    private UiButton nextButton;
    private UiButton skipButton;
    private UiButton probeButton;
    private UiButton testButton;
    private UiButton browseDataButton;
    private UiButton browseModelButton;
    private UiButton downloadModelButton;
    private UiButton asrButton;
    private UiButton verifyModelButton;
    private UiButton installCudaButton;
    private UiButton modelPauseButton;
    private UiButton modelCancelButton;
    private UiButton cudaPauseButton;
    private UiButton cudaCancelButton;
    private UiInfoMarker deviceInfoMarker;
    private UiTextBox dataDirBox;
    private UiTextBox modelDirBox;
    private String dataDirDraft;
    private String modelsDirDraft;
    private String shownDataDir;
    private String shownModelsDir;
    private int modelProgRel = -1;
    private int modelProgGroup;
    private int cudaProgRel = -1;
    private boolean cudaInstalledSeen;

    public SetupWizardScreen(UiContext ctx, Screen parent) {
        this(ctx, parent, 0);
    }

    public SetupWizardScreen(UiContext ctx, Screen parent, int startStep) {
        super(ctx, parent, UiSection.WIZARD, Component.translatable("chatvoice.wizard.title"));
        this.probe = new HardwareProbe(ctx.config);
        this.step = Math.max(0, Math.min(3, startStep));
        this.dataDirDraft = ctx.config.storage().dataDir().toString();
        this.modelsDirDraft = ctx.config.storage().modelsDir().toString();
        this.shownDataDir = this.dataDirDraft;
        this.shownModelsDir = this.modelsDirDraft;
        this.cudaInstalledSeen = ctx.config.hasRuntimeBundle("cuda");
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private String sizeText(long bytes) {
        if (bytes >= 1073741824L) {
            return tr("chatvoice.unit.gb", String.format(Locale.ROOT, "%.2f", bytes / 1073741824.0D));
        }
        return tr("chatvoice.unit.mb", String.format(Locale.ROOT, "%.1f", bytes / 1048576.0D));
    }

    private static String modelItemName(String id) {
        if (id == null) {
            return "-";
        }
        String key = "chatvoice.model." + id + ".name";
        String name = Component.translatable(key).getString();
        return name.equals(key) ? id : name;
    }

    private static boolean inGroup(String id, String[] ids) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        for (String s : ids) {
            if (s.equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static int groupPct(ModelManager mm, String[] ids) {
        return (int) Math.round(mm.groupFraction(ids) * 100.0D);
    }

    private static int percentOf(ModelManager mm, String id) {
        if (mm == null || id == null || id.isEmpty()) {
            return -1;
        }
        ModelManager.ItemStatus s = mm.status(id);
        if (s == null || s.totalBytes <= 0L) {
            return -1;
        }
        long pct = Math.round(100.0D * (double) s.verifiedBytes / (double) s.totalBytes);
        return (int) Math.max(0L, Math.min(100L, pct));
    }

    private String stepDescription() {
        if (step == 1) {
            ModelManager mm = ctx.modelManager;
            return tr(DESC_KEYS[1], sizeText(mm.itemsTotalBytes(QWEN_IDS)),
                    sizeText(mm.itemsTotalBytes(ASR_IDS)));
        }
        return tr(DESC_KEYS[step]);
    }

    private int linesH(Font font, String text, int maxW, int maxLines) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(maxLines, font.split(Component.literal(text), Math.max(16, maxW)).size()) * 10;
    }

    private static String[] availableDevices() {
        return GpuPolicy.cudaAllowed() ? DEVICES : new String[] {"auto", "vulkan", "cpu"};
    }

    private String currentDevice() {
        String cur = ctx.config.device == null ? "" : ctx.config.device.trim();
        for (String d : availableDevices()) {
            if (d.equalsIgnoreCase(cur)) {
                return d.toLowerCase(Locale.ROOT);
            }
        }
        return "auto";
    }

    private void addPara(int y, String text, int color, int maxLines) {
        paras.add(new Para(text, color, maxLines, y));
    }

    private static Path parseDir(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Paths.get(raw.trim()).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean applyDataDirOnLeave() {
        if (step != 0) {
            return true;
        }
        String raw = dataDirDraft == null ? "" : dataDirDraft.trim();
        Path desired = raw.isEmpty()
                ? ctx.config.storage().storageHome().resolve("data").toAbsolutePath().normalize()
                : parseDir(raw);
        if (desired == null) {
            stepError = tr("chatvoice.wizard.invalid_path");
            return false;
        }
        Path current = ctx.config.storage().dataDir().toAbsolutePath().normalize();
        if (desired.equals(current)) {
            dataDirDraft = current.toString();
            stepError = "";
            return true;
        }
        if (ctx.modelManager.busy() || FolderPicker.isOpen()) {
            stepError = tr("chatvoice.wizard.busy_path");
            return false;
        }
        if (!ctx.modelManager.applyDataFolderNow(raw)) {
            String msg = ctx.modelManager.globalMessage();
            stepError = msg == null || msg.isEmpty() ? tr("chatvoice.wizard.invalid_path") : msg;
            return false;
        }
        dataDirDraft = ctx.config.storage().dataDir().toString();
        stepError = "";
        ctx.modelManager.verifyAll(true);
        return true;
    }

    private boolean applyModelsDirOnLeave() {
        if (step != 1) {
            return true;
        }
        String raw = modelsDirDraft == null ? "" : modelsDirDraft.trim();
        Path desired = raw.isEmpty()
                ? ctx.config.storage().defaultModelsDir()
                : parseDir(raw);
        if (!raw.isEmpty() && desired == null) {
            stepError = tr("chatvoice.wizard.invalid_path");
            return false;
        }
        if (desired != null && desired.equals(ctx.config.storage().modelsDir().toAbsolutePath().normalize())) {
            stepError = "";
            return true;
        }
        if (ctx.modelManager.busy() || FolderPicker.isOpen()) {
            return true;
        }
        stepError = "";
        ctx.modelManager.configureModelsFolder(raw);
        return true;
    }

    private boolean ensureModelsApplied() {
        if (step != 1) {
            return true;
        }
        String raw = modelsDirDraft == null ? "" : modelsDirDraft.trim();
        Path desired = raw.isEmpty()
                ? ctx.config.storage().defaultModelsDir()
                : parseDir(raw);
        if (!raw.isEmpty() && desired == null) {
            stepError = tr("chatvoice.wizard.invalid_path");
            rebuildWidgets();
            return false;
        }
        if (desired != null && desired.equals(ctx.config.storage().modelsDir().toAbsolutePath().normalize())) {
            stepError = "";
            return true;
        }
        if (ctx.modelManager.busy()) {
            stepError = tr("chatvoice.wizard.busy_path");
            rebuildWidgets();
            return false;
        }
        stepError = "";
        ctx.modelManager.configureModelsFolder(raw);
        return false;
    }

    private void goToStep(int target) {
        if (target < 0 || target > 3 || target == step) {
            return;
        }
        if (step == 0 && !applyDataDirOnLeave()) {
            rebuildWidgets();
            return;
        }
        if (step == 1 && !applyModelsDirOnLeave()) {
            rebuildWidgets();
            return;
        }
        stepError = "";
        step = target;
        rebuildWidgets();
    }

    @Override
    protected boolean buildCustomSidebar(int x, int y, int w, int itemH, int gap, int headerH, int padTop) {
        int h = layout.compact ? 28 : 24;
        int sy = y + 4;
        for (int i = 0; i < 4; i++) {
            final int target = i;
            addRenderableWidget(new UiStepItem(x, sy, w, h, i + 1,
                    Component.translatable("chatvoice.wizard.step" + (i + 1)), i == step, i < step,
                    () -> goToStep(target)));
            sy += h + 3;
        }
        return true;
    }

    @Override
    protected void buildLayout() {
        Font font = this.font;
        int cw = contentW();
        int innerW = Math.max(80, cw - 16);
        paras.clear();
        cardH = 0;
        browseDataButton = null;
        browseModelButton = null;
        downloadModelButton = null;
        asrButton = null;
        verifyModelButton = null;
        installCudaButton = null;
        modelPauseButton = null;
        modelCancelButton = null;
        cudaPauseButton = null;
        cudaCancelButton = null;
        deviceInfoMarker = null;
        probeButton = null;
        testButton = null;
        dataDirBox = null;
        modelDirBox = null;
        modelProgRel = -1;
        modelProgGroup = 0;
        cudaProgRel = -1;
        if (step != 1) {
            modelStepEntered = false;
        }
        if (step == 1 && !modelStepEntered) {
            modelStepEntered = true;
            ctx.modelManager.verifyAll(false);
        }
        if (step == 2) {
            boolean cudaNow = ctx.config.hasRuntimeBundle("cuda");
            if (cudaNow && !cudaInstalledSeen) {
                cudaInstalledSeen = true;
                probe.probe(ctx.config.hostDevice());
            } else if (!cudaNow) {
                cudaInstalledSeen = false;
            }
            if ("idle".equals(probe.state)) {
                probe.probe(ctx.config.hostDevice());
            }
        }

        String desc = stepDescription();
        int descH = linesH(font, desc, cw, 3);
        cardTop = 13 + descH + 5;
        footerY = layout.contentH - 18;

        int rel = 12;
        int browseRel = -1;
        int dataFieldRel = -1;
        int modelFieldRel = -1;
        int modelButtonsRel = -1;
        int deviceLabelRel = -1;
        int deviceRowRel = -1;
        int gpuLabelRel = -1;
        int gpuRowRel = -1;
        int cudaActionRel = -1;
        int cudaButtonsRel = -1;
        int testButtonRel = -1;

        if (step == 0) {
            dataFieldRel = rel;
            rel += 18 + 4;
            if (!stepError.isEmpty()) {
                addPara(rel, stepError, UiTheme.ERROR, 2);
                rel += linesH(font, stepError, innerW, 2) + 2;
            }
            cardH = rel + 4;
        } else if (step == 1) {
            ModelManager mm = ctx.modelManager;
            String status;
            int color = UiTheme.TEXT2;
            String active = mm.activeDownload();
            String qwenPaused = mm.pausedId(QWEN_IDS);
            String asrPaused = mm.pausedId(ASR_IDS);
            boolean qwenActive = inGroup(active, QWEN_IDS) || !qwenPaused.isEmpty();
            boolean asrActive = inGroup(active, ASR_IDS) || !asrPaused.isEmpty();
            int progGroup = qwenActive ? 1 : (asrActive ? 2 : 0);
            String[] progIds = progGroup == 1 ? QWEN_IDS : (progGroup == 2 ? ASR_IDS : null);
            if (!mm.loadError().isEmpty()) {
                status = tr("chatvoice.models.manifest_error", mm.loadError());
                color = UiTheme.ERROR;
            } else if (mm.isVerifying()) {
                color = UiTheme.INFO;
                String vid = mm.verifyingItem();
                int pct = percentOf(mm, vid);
                ModelManifest.Item vi = vid == null || vid.isEmpty() ? null : mm.find(vid);
                if (vi == null || pct < 0) {
                    status = tr("chatvoice.wizard.checking");
                } else {
                    status = tr("chatvoice.models.verifying", modelItemName(vi.id), Integer.toString(pct));
                }
            } else if (progGroup != 0) {
                boolean paused = progGroup == 1 ? !qwenPaused.isEmpty() : !asrPaused.isEmpty();
                int pct = groupPct(mm, progIds);
                String done = sizeText(mm.groupDoneBytes(progIds));
                String total = sizeText(mm.itemsTotalBytes(progIds));
                if (progGroup == 1) {
                    status = tr(paused ? "chatvoice.wizard.qwen_paused" : "chatvoice.wizard.qwen_downloading",
                            Integer.toString(pct), done, total);
                } else {
                    status = tr(paused ? "chatvoice.wizard.asr_paused" : "chatvoice.wizard.asr_downloading",
                            Integer.toString(pct), done, total);
                }
                color = paused ? UiTheme.WARN : UiTheme.INFO;
            } else if (mm.qwenModelVerified()) {
                status = tr("chatvoice.wizard.model_installed");
                color = UiTheme.ACCENT;
            } else if (mm.busy()) {
                status = tr("chatvoice.wizard.checking");
                color = UiTheme.INFO;
            } else {
                status = tr("chatvoice.wizard.model_missing");
                color = UiTheme.WARN;
            }
            addPara(rel, status, color, 2);
            rel += linesH(font, status, innerW, 2) + 2;
            if (!stepError.isEmpty()) {
                addPara(rel, stepError, UiTheme.ERROR, 2);
                rel += linesH(font, stepError, innerW, 2) + 2;
            }
            if (progGroup == 0 && !mm.qwenModelVerified() && !mm.modelDownloadConfigured()) {
                String note = tr("chatvoice.wizard.model_no_url");
                addPara(rel, note, UiTheme.MUTED, 2);
                rel += linesH(font, note, innerW, 2) + 2;
            }
            modelFieldRel = rel;
            if (progGroup != 0) {
                modelProgRel = rel;
                modelProgGroup = progGroup;
            }
            rel += 18 + 4;
            modelButtonsRel = rel;
            rel += 18 + 2;
            cardH = rel + 4;
        } else if (step == 2) {
            ModelManager mm = ctx.modelManager;
            boolean cpu = ctx.config.hasRuntimeBundle("cpu");
            boolean vulkan = ctx.config.hasRuntimeBundle("vulkan");
            boolean cuda = ctx.config.hasRuntimeBundle("cuda");
            String active = mm.activeDownload();
            String cudaPaused = mm.pausedId(CUDA_IDS);
            boolean cudaActive = !cuda && (inGroup(active, CUDA_IDS) || !cudaPaused.isEmpty());
            ModelManifest.Item cudaItem = mm.find("runtime-cuda");
            long cudaTotal = cudaItem == null ? 0L : cudaItem.size;
            String runtime;
            int rtColor = UiTheme.TEXT2;
            if (cudaActive) {
                boolean paused = !cudaPaused.isEmpty();
                int pct = groupPct(mm, CUDA_IDS);
                String done = sizeText(mm.groupDoneBytes(CUDA_IDS));
                runtime = tr(paused ? "chatvoice.wizard.cuda_paused" : "chatvoice.wizard.cuda_downloading",
                        Integer.toString(pct), done, sizeText(cudaTotal));
                rtColor = paused ? UiTheme.WARN : UiTheme.INFO;
            } else if (cpu && vulkan) {
                if (cuda && GpuPolicy.cudaAllowed()) {
                    runtime = tr("chatvoice.wizard.runtime_ready_cuda");
                } else if (mm.cudaDownloadConfigured()) {
                    runtime = tr("chatvoice.wizard.runtime_ready_cuda_optional");
                } else {
                    runtime = tr("chatvoice.wizard.runtime_ready");
                }
            } else {
                runtime = tr("chatvoice.wizard.runtime_missing", cpu ? "+" : "-", vulkan ? "+" : "-");
                rtColor = UiTheme.WARN;
            }
            addPara(rel, runtime, rtColor, 2);
            rel += linesH(font, runtime, innerW, 2) + 3;
            if (!GpuPolicy.cudaAllowed()) {
                String gpu = GpuPolicy.primaryGpu().isEmpty() ? "-" : GpuPolicy.primaryGpu();
                String note = tr(GpuPolicy.isRtx50() ? "chatvoice.wizard.rtx50_note"
                        : "chatvoice.wizard.cuda_unsupported_note", gpu);
                addPara(rel, note, UiTheme.TEXT2, 2);
                rel += linesH(font, note, innerW, 2) + 3;
            }
            String devLabel = tr("chatvoice.engine.device_label");
            deviceLabelRel = rel;
            addPara(rel, devLabel, UiTheme.TEXT2, 1);
            rel += linesH(font, devLabel, innerW, 1) + 2;
            deviceRowRel = rel;
            rel += 18 + 4;
            if (!GpuPolicy.gpuDevices().isEmpty()) {
                String gpuLabel = tr("chatvoice.engine.gpu_label");
                gpuLabelRel = rel;
                addPara(rel, gpuLabel, UiTheme.TEXT2, 1);
                rel += linesH(font, gpuLabel, innerW, 1) + 2;
                gpuRowRel = rel;
                rel += 18 + 4;
            }
            if (!cudaActive) {
                if ("running".equals(probe.state)) {
                    String t = tr("chatvoice.wizard.probe_running");
                    addPara(rel, t, UiTheme.INFO, 1);
                    rel += linesH(font, t, innerW, 1) + 2;
                } else if ("error".equals(probe.state)) {
                    String t = tr("chatvoice.wizard.probe_error", probe.error);
                    addPara(rel, t, UiTheme.ERROR, 2);
                    rel += linesH(font, t, innerW, 2) + 2;
                } else if ("done".equals(probe.state)) {
                    String build = probe.buildBackend == null || probe.buildBackend.isEmpty() ? "-" : probe.buildBackend;
                    String selected = probe.selected == null || probe.selected.isEmpty() ? "-" : probe.selected;
                    String t = tr("chatvoice.wizard.probe_build", build, selected);
                    addPara(rel, t, UiTheme.TEXT2, 2);
                    rel += linesH(font, t, innerW, 2) + 2;
                }
            }
            if (cudaActive) {
                cudaProgRel = rel;
                rel += 8 + 2;
                cudaButtonsRel = rel;
                rel += 18 + 2;
            } else if (!cuda && mm.cudaDownloadConfigured()) {
                ModelManager.ItemStatus cs = mm.status("runtime-cuda");
                if (cs != null && "error".equals(cs.state)) {
                    String msg = cs.message == null || cs.message.isEmpty() ? "-" : cs.message;
                    String err = tr("chatvoice.wizard.cuda_error", msg);
                    addPara(rel, err, UiTheme.ERROR, 2);
                    rel += linesH(font, err, innerW, 2) + 2;
                }
                cudaActionRel = rel;
                rel += 18 + 2;
            }
            cardH = rel + 4;
        } else {
            String stateLoc = tr("chatvoice.engine.state." + ctx.controller.engineStateLabel());
            String e = tr("chatvoice.wizard.engine_state", stateLoc, currentDevice());
            addPara(rel, e, UiTheme.TEXT2, 2);
            rel += linesH(font, e, innerW, 2) + 3;
            boolean hasModel = ctx.modelManager.qwenModelVerified();
            String ms;
            if (hasModel) {
                ms = tr("chatvoice.wizard.model_ready");
            } else if (ctx.modelManager.isVerifying()) {
                ms = tr("chatvoice.wizard.checking");
            } else {
                ms = tr("chatvoice.wizard.model_missing_finish");
            }
            addPara(rel, ms, hasModel ? UiTheme.ACCENT : UiTheme.WARN, 2);
            rel += linesH(font, ms, innerW, 2) + 3;
            String th = tr("chatvoice.wizard.test_hint");
            addPara(rel, th, UiTheme.TEXT2, 2);
            rel += linesH(font, th, innerW, 2) + 3;
            String wh = tr("chatvoice.wizard.wait_hint");
            addPara(rel, wh, UiTheme.MUTED, 1);
            rel += linesH(font, wh, innerW, 1) + 2;
            if (!ctx.config.speechEnabled) {
                String m = tr("chatvoice.wizard.muted");
                addPara(rel, m, UiTheme.WARN, 2);
                rel += linesH(font, m, innerW, 2) + 2;
            }
            testButtonRel = rel;
            cardH = rel + 18 + 6;
        }

        int wx = 8;
        if (step == 0) {
            int browseW = Math.min(96, Math.max(72, innerW / 4));
            int fieldW = Math.max(40, innerW - browseW - 4);
            dataDirBox = addContent(new UiTextBox(font, 0, 0, fieldW, 18,
                    Component.translatable("chatvoice.wizard.data_folder")), wx, cardTop + dataFieldRel);
            dataDirBox.setMaxLength(512);
            dataDirBox.setValue(dataDirDraft);
            dataDirBox.setResponder(v -> {
                dataDirDraft = v;
                stepError = "";
            });
            browseDataButton = addContent(new UiButton(0, 0, browseW, 18,
                    Component.translatable("chatvoice.wizard.browse"), UiIcons.Icon.FOLDER,
                    UiButton.Style.SECONDARY, () -> {
                        if (!ctx.modelManager.busy() && !FolderPicker.isOpen()) {
                            pickerTarget = 0;
                            FolderPicker.open(tr("chatvoice.wizard.data_folder"), dataDirDraft);
                        }
                    }), wx + fieldW + 4, cardTop + dataFieldRel);
        } else if (step == 1) {
            ModelManager mm = ctx.modelManager;
            if (modelProgGroup == 0) {
                int browseW = Math.min(96, Math.max(72, innerW / 4));
                int fieldW = Math.max(40, innerW - browseW - 4);
                modelDirBox = addContent(new UiTextBox(font, 0, 0, fieldW, 18,
                        Component.translatable("chatvoice.wizard.model_folder")), wx, cardTop + modelFieldRel);
                modelDirBox.setMaxLength(512);
                modelDirBox.setValue(modelsDirDraft);
                modelDirBox.setResponder(v -> {
                    modelsDirDraft = v;
                    stepError = "";
                });
                browseModelButton = addContent(new UiButton(0, 0, browseW, 18,
                        Component.translatable("chatvoice.wizard.browse"), UiIcons.Icon.FOLDER,
                        UiButton.Style.SECONDARY, () -> {
                            if (!ctx.modelManager.busy() && !FolderPicker.isOpen()) {
                                pickerTarget = 1;
                                FolderPicker.open(tr("chatvoice.wizard.model_folder"), modelsDirDraft);
                            }
                        }), wx + fieldW + 4, cardTop + modelFieldRel);
                int bw = Math.max(60, (innerW - 8) / 3);
                downloadModelButton = addContent(new UiButton(0, 0, bw, 18,
                        Component.translatable("chatvoice.models.download"),
                        UiIcons.Icon.DOWNLOAD, UiButton.Style.PRIMARY, () -> {
                            if (ensureModelsApplied()) {
                                ctx.modelManager.installModels();
                            }
                        }), wx, cardTop + modelButtonsRel);
                asrButton = addContent(new UiButton(0, 0, bw, 18,
                        Component.translatable("chatvoice.wizard.asr_button"), UiIcons.Icon.DOWNLOAD,
                        UiButton.Style.SECONDARY, () -> {
                            if (ensureModelsApplied()) {
                                ctx.modelManager.installAsr();
                            }
                        }), wx + bw + 4, cardTop + modelButtonsRel);
                verifyModelButton = addContent(new UiButton(0, 0, bw, 18,
                        Component.translatable("chatvoice.wizard.recheck"), UiIcons.Icon.REFRESH,
                        UiButton.Style.SECONDARY, () -> {
                            if (ensureModelsApplied()) {
                                ctx.modelManager.verifyAll(true);
                            }
                        }), wx + (bw + 4) * 2, cardTop + modelButtonsRel);
            } else {
                int halfW = Math.max(80, (innerW - 4) / 2);
                modelPauseButton = addContent(new UiButton(0, 0, halfW, 18,
                        Component.translatable("chatvoice.models.pause"), UiIcons.Icon.PAUSE,
                        UiButton.Style.PRIMARY, () -> {
                            ModelManager m = ctx.modelManager;
                            if (!m.pausedId(QWEN_IDS).isEmpty()) {
                                m.installModels();
                            } else if (!m.pausedId(ASR_IDS).isEmpty()) {
                                m.installAsr();
                            } else {
                                m.pauseDownload();
                            }
                        }), wx, cardTop + modelButtonsRel);
                modelCancelButton = addContent(new UiButton(0, 0, halfW, 18,
                        Component.translatable("chatvoice.models.cancel"), UiIcons.Icon.CLOSE,
                        UiButton.Style.DESTRUCTIVE, () -> {
                            ModelManager m = ctx.modelManager;
                            String id = m.activeDownload();
                            if (!inGroup(id, QWEN_IDS) && !inGroup(id, ASR_IDS)) {
                                id = m.pausedId(QWEN_IDS);
                                if (id.isEmpty()) {
                                    id = m.pausedId(ASR_IDS);
                                }
                            }
                            if (id != null && !id.isEmpty()) {
                                m.cancelDownload(id);
                            }
                        }), wx + halfW + 4, cardTop + modelButtonsRel);
            }
        } else if (step == 2) {
            int labelW = font == null ? 70 : font.width(tr("chatvoice.engine.device_label"));
            int hintX = Math.min(wx + labelW + 4, wx + innerW - 10);
            deviceInfoMarker = addContent(new UiInfoMarker(0, 0,
                    Component.translatable("chatvoice.engine.device_hint")), hintX, cardTop + deviceLabelRel - 1);
            int probeW = Math.min(120, Math.max(108, innerW / 3));
            int segW = Math.max(120, innerW - probeW - 4);
            List<UiSegmented.Option<String>> devOpts = new ArrayList<UiSegmented.Option<String>>();
            for (String d : availableDevices()) {
                devOpts.add(new UiSegmented.Option<String>(d, "auto".equals(d)
                        ? Component.translatable("chatvoice.engine.device_auto")
                        : Component.literal(d.toUpperCase(Locale.ROOT))));
            }
            addContent(new UiSegmented<String>(0, 0, segW, 18, devOpts, () -> currentDevice(), v -> {
                ctx.config.device = v;
                ctx.config.gpu = "";
                ctx.config.save();
                ctx.controller.applyDeviceChange();
                probe.probe(ctx.config.hostDevice());
            }), wx, cardTop + deviceRowRel);
            probeButton = addContent(new UiButton(0, 0, probeW, 18,
                    Component.translatable("chatvoice.wizard.probe"), UiIcons.Icon.REFRESH,
                    UiButton.Style.SECONDARY, () -> probe.probe(ctx.config.hostDevice())),
                    wx + segW + 4, cardTop + deviceRowRel);
            if (gpuRowRel >= 0) {
                List<UiDropdown.Option<String>> gpuOpts = new ArrayList<UiDropdown.Option<String>>();
                gpuOpts.add(new UiDropdown.Option<String>("", Component.translatable("chatvoice.engine.gpu_auto")));
                for (GpuPolicy.GpuDevice gd : GpuPolicy.eligibleGpuDevices()) {
                    gpuOpts.add(new UiDropdown.Option<String>(gd.name, Component.literal(gd.label())));
                }
                addContent(new UiDropdown<String>(0, 0, innerW, 18, gpuOpts,
                        () -> ctx.config.gpu == null ? "" : ctx.config.gpu.trim(), v -> {
                            ctx.config.gpu = v == null ? "" : v.trim();
                            if (ctx.config.gpu.isEmpty()) {
                                ctx.config.device = "auto";
                            } else {
                                String l = ctx.config.gpu.toLowerCase(Locale.ROOT);
                                ctx.config.device = l.startsWith("vulkan") ? "vulkan"
                                        : (l.startsWith("cuda") ? "cuda" : "cpu");
                            }
                            ctx.config.save();
                            ctx.controller.applyDeviceChange();
                            probe.probe(ctx.config.hostDevice());
                        }), wx, cardTop + gpuRowRel);
            }
            if (cudaButtonsRel >= 0) {
                int halfW = Math.max(80, (innerW - 4) / 2);
                cudaPauseButton = addContent(new UiButton(0, 0, halfW, 18,
                        Component.translatable("chatvoice.models.pause"), UiIcons.Icon.PAUSE,
                        UiButton.Style.PRIMARY, () -> {
                            ModelManager m = ctx.modelManager;
                            if (!m.pausedId(CUDA_IDS).isEmpty()) {
                                m.installCudaRuntime();
                            } else {
                                m.pauseDownload();
                            }
                        }), wx, cardTop + cudaButtonsRel);
                cudaCancelButton = addContent(new UiButton(0, 0, halfW, 18,
                        Component.translatable("chatvoice.models.cancel"), UiIcons.Icon.CLOSE,
                        UiButton.Style.DESTRUCTIVE, () -> {
                            ModelManager m = ctx.modelManager;
                            String id = m.activeDownload();
                            if (!inGroup(id, CUDA_IDS)) {
                                id = m.pausedId(CUDA_IDS);
                            }
                            if (id != null && !id.isEmpty()) {
                                m.cancelDownload(id);
                            }
                        }), wx + halfW + 4, cardTop + cudaButtonsRel);
            } else if (cudaActionRel >= 0) {
                ModelManifest.Item cudaItem = ctx.modelManager.find("runtime-cuda");
                long cudaTotal = cudaItem == null ? 0L : cudaItem.size;
                installCudaButton = addContent(new UiButton(0, 0, Math.min(innerW, 220), 18,
                        Component.translatable("chatvoice.wizard.cuda_download", sizeText(cudaTotal)),
                        UiIcons.Icon.DOWNLOAD, UiButton.Style.SECONDARY, () -> ctx.modelManager.installCudaRuntime()),
                        wx, cardTop + cudaActionRel);
            }
        } else {
            testButton = addContent(new UiButton(0, 0, innerW, 18,
                    Component.translatable("chatvoice.wizard.start_test"), UiIcons.Icon.PLAY,
                    UiButton.Style.PRIMARY, () -> {
                        ctx.controller.startEngine();
                        ctx.controller.playTestPhrase();
                    }), wx, cardTop + testButtonRel);
        }

        // Footer: quiet Skip on the left, compact Back/Next on the right.
        String skipLabel = tr("chatvoice.wizard.skip");
        int skipW = Math.min(110, Math.max(66, (font == null ? 48 : font.width(skipLabel)) + 18));
        int navW = 88;
        int navGap = 6;
        skipButton = addContent(new UiButton(0, 0, skipW, 18, Component.translatable("chatvoice.wizard.skip"),
                null, UiButton.Style.GHOST, this::skip), 0, footerY);
        backButton = addContent(new UiButton(0, 0, navW, 18, Component.translatable("chatvoice.button.back"),
                UiIcons.Icon.LEFT, UiButton.Style.SECONDARY, () -> goToStep(step - 1)),
                cw - navW * 2 - navGap, footerY);
        backButton.active = step > 0;
        nextButton = addContent(new UiButton(0, 0, navW, 18,
                Component.translatable(step < 3 ? "chatvoice.wizard.next" : "chatvoice.wizard.finish"),
                step < 3 ? UiIcons.Icon.RIGHT : UiIcons.Icon.CHECK, UiButton.Style.PRIMARY, () -> {
                    if (step < 3) {
                        goToStep(step + 1);
                    } else {
                        finish();
                    }
                }), cw - navW, footerY);
        setContentHeight(layout.contentH);
        lastSig = signature();
        sync();
    }

    private void leave() {
        probe.shutdown();
        if (parent != null && minecraft != null) {
            minecraft.setScreenAndShow(parent);
        } else {
            super.onClose();
        }
    }

    /** Explicit Finish: model is installed; never called from ESC. */
    private void finish() {
        if (!ctx.modelManager.qwenModelVerified()) {
            skip();
            return;
        }
        ctx.config.wizardDone = true;
        ctx.config.modelSetupDismissed = false;
        ctx.config.save();
        leave();
    }

    /** Explicit Skip: dismiss the missing-model prompt as well. */
    private void skip() {
        ctx.config.wizardDone = true;
        ctx.config.modelSetupDismissed = !ctx.modelManager.qwenModelVerified();
        ctx.config.save();
        leave();
    }

    @Override
    public void onClose() {
        probe.shutdown();
        super.onClose();
    }

    private String signature() {
        StringBuilder sb = new StringBuilder();
        ModelManager mm = ctx.modelManager;
        String id = mm.isVerifying() ? mm.verifyingItem() : mm.activeDownload();
        sb.append(step).append('|').append(currentDevice()).append('|').append(ctx.config.gpu).append('|')
                .append(ctx.config.speechEnabled).append('|')
                .append(ctx.controller.engineStateLabel()).append('|').append(ctx.config.hasModelPaths()).append('|')
                .append(ctx.config.hasRuntimeBundle("cpu")).append(ctx.config.hasRuntimeBundle("vulkan"))
                .append(ctx.config.hasRuntimeBundle("cuda")).append('|')
                .append(ctx.config.storage().dataDir()).append('|').append(ctx.config.storage().modelsDir()).append('|')
                .append(probe.state).append(':').append(probe.error).append(':').append(probe.buildBackend).append(':')
                .append(probe.selected).append(':').append(probe.devices.size()).append('|')
                .append(mm.isVerifying()).append(':').append(mm.verifyingItem()).append(':')
                .append(mm.globalMessage()).append(':').append(mm.loadError()).append(':').append(mm.busy())
                .append(':').append(mm.activeDownload()).append(':').append(mm.qwenModelInstalled())
                .append(':').append(mm.qwenModelVerified()).append(':').append(mm.asrInstalled())
                .append(':').append(mm.asrVerified()).append(':').append(mm.modelDownloadConfigured())
                .append(':').append(mm.asrDownloadConfigured()).append(':').append(mm.cudaDownloadConfigured())
                .append(':').append(mm.pausedId(QWEN_IDS)).append(':').append(mm.pausedId(ASR_IDS))
                .append(':').append(mm.pausedId(CUDA_IDS)).append(':')
                .append(groupPct(mm, QWEN_IDS)).append(':').append(groupPct(mm, ASR_IDS)).append(':')
                .append(groupPct(mm, CUDA_IDS)).append(':').append(percentOf(mm, id)).append(':')
                .append(stepError).append(':').append(FolderPicker.isOpen());
        return sb.toString();
    }

    private void sync() {
        ModelManager mm = ctx.modelManager;
        boolean busy = mm.busy();
        boolean picking = FolderPicker.isOpen();
        boolean cudaInstalled = ctx.config.hasRuntimeBundle("cuda");
        if (probeButton != null) {
            probeButton.active = !"running".equals(probe.state) && !busy;
        }
        if (dataDirBox != null) {
            dataDirBox.setEditable(!busy && !picking);
        }
        if (browseDataButton != null) {
            browseDataButton.active = !busy && !picking;
        }
        if (modelDirBox != null) {
            modelDirBox.setEditable(!busy && !picking);
        }
        if (browseModelButton != null) {
            browseModelButton.active = !busy && !picking;
        }
        if (modelPauseButton != null) {
            boolean paused = !mm.pausedId(QWEN_IDS).isEmpty() || !mm.pausedId(ASR_IDS).isEmpty();
            modelPauseButton.setLabel(Component.translatable(paused ? "chatvoice.models.resume"
                    : "chatvoice.models.pause")).setIcon(paused ? UiIcons.Icon.PLAY : UiIcons.Icon.PAUSE);
            modelPauseButton.active = true;
        }
        if (modelCancelButton != null) {
            modelCancelButton.setLabel(Component.translatable("chatvoice.models.cancel"))
                    .setIcon(UiIcons.Icon.CLOSE);
            modelCancelButton.active = true;
        }
        if (downloadModelButton != null) {
            if (mm.qwenModelVerified()) {
                downloadModelButton.setLabel(Component.translatable("chatvoice.models.present"))
                        .setIcon(UiIcons.Icon.CHECK);
                downloadModelButton.active = false;
            } else {
                downloadModelButton.setLabel(Component.translatable("chatvoice.models.download"))
                        .setIcon(UiIcons.Icon.DOWNLOAD);
                downloadModelButton.active = !busy && mm.modelDownloadConfigured();
            }
        }
        if (asrButton != null) {
            if (mm.asrInstalled()) {
                asrButton.setLabel(Component.translatable("chatvoice.wizard.asr_installed"))
                        .setIcon(UiIcons.Icon.CHECK);
                asrButton.active = false;
            } else {
                asrButton.setLabel(Component.translatable("chatvoice.wizard.asr_button"))
                        .setIcon(UiIcons.Icon.DOWNLOAD);
                asrButton.active = !busy && mm.asrDownloadConfigured();
            }
        }
        if (verifyModelButton != null) {
            verifyModelButton.active = !busy;
        }
        if (installCudaButton != null) {
            ModelManifest.Item cudaItem = mm.find("runtime-cuda");
            long cudaTotal = cudaItem == null ? 0L : cudaItem.size;
            installCudaButton.setLabel(Component.translatable("chatvoice.wizard.cuda_download",
                    sizeText(cudaTotal))).setIcon(UiIcons.Icon.DOWNLOAD);
            installCudaButton.active = !busy && !cudaInstalled && mm.cudaDownloadConfigured()
                    && GpuPolicy.cudaAllowed();
        }
        if (cudaPauseButton != null) {
            boolean paused = !mm.pausedId(CUDA_IDS).isEmpty();
            cudaPauseButton.setLabel(Component.translatable(paused ? "chatvoice.models.resume"
                    : "chatvoice.models.pause")).setIcon(paused ? UiIcons.Icon.PLAY : UiIcons.Icon.PAUSE);
            cudaPauseButton.active = true;
        }
        if (cudaCancelButton != null) {
            cudaCancelButton.setLabel(Component.translatable("chatvoice.models.cancel"))
                    .setIcon(UiIcons.Icon.CLOSE);
            cudaCancelButton.active = true;
        }
        if (testButton != null) {
            testButton.active = ctx.config.speechEnabled && mm.qwenModelVerified() && !busy;
        }
        if (nextButton != null) {
            nextButton.active = step < 3 || mm.qwenModelVerified();
        }
        if (skipButton != null) {
            skipButton.active = true;
        }
        if (backButton != null) {
            backButton.active = step > 0;
        }
    }

    @Override
    protected void onTick() {
        String picked = FolderPicker.takeResult();
        if (picked != null) {
            if (pickerTarget == 0) {
                dataDirDraft = picked;
                stepError = "";
                if (dataDirBox != null && step == 0) {
                    dataDirBox.setValue(picked);
                }
            } else if (pickerTarget == 1) {
                modelsDirDraft = picked;
                stepError = "";
                if (modelDirBox != null && step == 1) {
                    modelDirBox.setValue(picked);
                }
                if (step == 1 && !ctx.modelManager.busy()) {
                    ctx.modelManager.configureModelsFolder(picked);
                }
            }
            pickerTarget = -1;
        }
        String nowData = ctx.config.storage().dataDir().toString();
        String nowModels = ctx.config.storage().modelsDir().toString();
        boolean changed = false;
        if (!FolderPicker.isOpen()) {
            if (!nowData.equals(shownDataDir)) {
                shownDataDir = nowData;
                dataDirDraft = nowData;
                changed = true;
            }
            if (!nowModels.equals(shownModelsDir)) {
                shownModelsDir = nowModels;
                modelsDirDraft = nowModels;
                changed = true;
            }
        }
        if (changed || !signature().equals(lastSig)) {
            rebuildWidgets();
            return;
        }
        sync();
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        int cw = contentW();
        int x = cx(0);
        UiDraw.text(g, font, tr("chatvoice.wizard.step" + (step + 1)), x, cy(0), UiTheme.TEXT, cw);
        String desc = stepDescription();
        UiDraw.wrapped(g, font, desc, x, cy(13), UiTheme.TEXT2, cw, 3);
        int y = cy(cardTop);
        UiCard.draw(g, x, y, cw, cardH);
        int innerX = x + 8;
        int innerW = cw - 16;
        for (Para p : paras) {
            int py = y + p.y;
            int h = UiDraw.wrapped(g, font, p.text, innerX, py, p.color, innerW, p.maxLines);
            if (UiDraw.clipped(font, p.text, innerW, p.maxLines) && mouseX >= innerX && mouseX < innerX + innerW
                    && mouseY >= py && mouseY < py + Math.max(h, 10)) {
                g.setTooltipForNextFrame(font, Component.literal(p.text), mouseX, mouseY);
            }
        }
        ModelManager mm = ctx.modelManager;
        if (modelProgRel >= 0) {
            String[] ids = modelProgGroup == 2 ? ASR_IDS : QWEN_IDS;
            boolean paused = !mm.pausedId(ids).isEmpty();
            UiProgressBar.draw(g, innerX, y + modelProgRel + 6, innerW, 6, mm.groupFraction(ids),
                    paused ? UiTheme.WARN : UiTheme.INFO);
        }
        if (cudaProgRel >= 0) {
            boolean paused = !mm.pausedId(CUDA_IDS).isEmpty();
            UiProgressBar.draw(g, innerX, y + cudaProgRel + 1, innerW, 6, mm.groupFraction(CUDA_IDS),
                    paused ? UiTheme.WARN : UiTheme.ACCENT);
        }
        int fy = cy(footerY) - 6;
        g.fill(x, fy, x + cw, fy + 1, UiTheme.BORDER_SOFT);
    }
}
