package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.model.ModelManifest;
import dev.chatvoice.fabric.model.ModelManager;
import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.speech.SpeechController;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.FolderPicker;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiConfirm;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiProgressBar;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;

/** Model Manager: verify/adopt existing Qwen files and download/resume optional ASR packages. */
public final class ModelsScreen extends BaseChatVoiceScreen {
    private static final int STORAGE_H = 120;
    private static final int CARD_H = 36;
    private static final int CARD_GAP = 6;

    private final List<ModelManifest.Item> items;
    private int index;
    private boolean verifyRequested;
    private String lastKey = "";
    private final UiConfirm deleteConfirm = new UiConfirm();
    private UiTextBox dataDirBox;
    private UiTextBox modelsDirBox;
    private UiButton applyDataButton;
    private UiButton applyModelsButton;
    private UiButton browseDataButton;
    private UiButton browseModelsButton;
    private int pickerTarget = -1;
    private String dataDirDraft;
    private String modelsDirDraft;
    private String shownDataDir;
    private String shownModelsDir;

    private int storageX;
    private int storageW;
    private int cardsX;
    private int cardsY;
    private int cardsW;
    private int gridX;
    private int gridY;
    private int detailX;
    private int detailY;
    private int detailW;
    private int detailH;
    private int detailProgY = -1;
    private boolean detailProgVerify;
    private int detailMsgY = -1;
    private int detailMsgLines;
    private int detailBtnY;
    private int detailPathLines;
    private UiButton verifyButton;
    private UiButton primaryButton;
    private UiButton secondaryButton;
    private boolean deleteArmedShown;

    private static final class ModelCard extends AbstractWidget {
        private final String stateLabel;
        private final int stateColor;
        private final boolean selected;
        private final Runnable action;

        ModelCard(int x, int y, int w, int h, Component name, String stateLabel, int stateColor, boolean selected,
                  Runnable action) {
            super(x, y, w, h, name == null ? Component.empty() : name);
            this.stateLabel = stateLabel;
            this.stateColor = stateColor;
            this.selected = selected;
            this.action = action;
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            boolean hover = active && isHovered();
            if (selected) {
                g.fill(x, y, x + w, y + h, UiTheme.alpha(UiTheme.ACCENT, 0x22));
                g.fill(x, y, x + 2, y + h, UiTheme.ACCENT);
                UiDraw.border(g, x, y, w, h, UiTheme.ACCENT);
            } else {
                g.fill(x, y, x + w, y + h, hover ? UiTheme.SURFACE2 : UiTheme.CARD);
                UiDraw.border(g, x, y, w, h, isFocused() ? UiTheme.ACCENT : (hover ? UiTheme.BORDER_HI
                        : UiTheme.BORDER_SOFT));
            }
            Minecraft mc = Minecraft.getInstance();
            Font font = mc == null ? null : mc.font;
            if (font != null) {
                UiDraw.text(g, font, getMessage().getString(), x + 8, y + 5,
                        selected ? UiTheme.TEXT : UiTheme.TEXT2, w - 14);
                if (isHovered() && font.width(getMessage().getString()) > w - 14) {
                    g.setTooltipForNextFrame(font, getMessage(), mouseX, mouseY);
                }
                UiStatusPill.draw(g, font, stateLabel, x + 8, y + 19, stateColor, true, w - 14);
            }
        }

        @Override
        public void onClick(MouseButtonEvent event, boolean doubleClick) {
            if (action != null) {
                action.run();
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    public ModelsScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.MODELS, Component.translatable("chatvoice.models.title"));
        this.items = ctx.modelManager.items();
        this.dataDirDraft = ctx.config.storage().dataDir().toString();
        this.modelsDirDraft = ctx.config.storage().modelsDir().toString();
        this.shownDataDir = this.dataDirDraft;
        this.shownModelsDir = this.modelsDirDraft;
    }

    private ModelManager manager() {
        return ctx.modelManager;
    }

    private ModelManifest.Item current() {
        if (items.isEmpty()) {
            return null;
        }
        if (index < 0 || index >= items.size()) {
            index = 0;
        }
        return items.get(index);
    }

    private Component itemName(ModelManifest.Item item) {
        return Component.translatable("chatvoice.model." + item.id + ".name");
    }

    private static String stateLabel(String state) {
        return Component.translatable("chatvoice.models.state." + state).getString();
    }

    private static int stateColor(String state) {
        if ("verified".equals(state) || "installed".equals(state) || "adopted".equals(state)) {
            return UiTheme.ACCENT;
        }
        if ("verifying".equals(state) || "downloading".equals(state)) {
            return UiTheme.INFO;
        }
        if ("paused".equals(state)) {
            return UiTheme.WARN;
        }
        if ("missing".equals(state) || "error".equals(state)) {
            return UiTheme.ERROR;
        }
        return UiTheme.MUTED;
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1048576.0D);
    }

    private static String sizeText(long bytes) {
        if (bytes >= 1073741824L) {
            return Component.translatable("chatvoice.unit.gb",
                    String.format(Locale.ROOT, "%.2f", bytes / 1073741824.0D)).getString();
        }
        return Component.translatable("chatvoice.unit.mb",
                String.format(Locale.ROOT, "%.1f", bytes / 1048576.0D)).getString();
    }

    private void step(int dir) {
        if (items.size() <= 1) {
            return;
        }
        index = (index + dir + items.size()) % items.size();
        deleteConfirm.clear();
        rebuildWidgets();
    }

    private void select(int i) {
        if (i != index) {
            index = i;
            deleteConfirm.clear();
            rebuildWidgets();
        }
    }

    private int detailMessageLines(Font font, ModelManager.ItemStatus st, int innerW) {
        if (font == null || st == null || st.message.isEmpty() || "verifying".equals(st.state)
                || "downloading".equals(st.state)) {
            return 0;
        }
        return Math.min(2, font.split(Component.literal(st.message), Math.max(16, innerW)).size());
    }

    @Override
    protected void buildLayout() {
        ModelManager mm = manager();
        if (!verifyRequested) {
            verifyRequested = true;
            mm.verifyAll(false);
        }
        ModelManifest.Item item = current();
        ModelManager.ItemStatus st = item == null ? null : mm.status(item.id);
        Font font = this.font;
        int cw = contentW();
        boolean wide = layout.twoColumns();
        int colW = (cw - 8) / 2;
        int dW = wide ? colW : cw;
        int innerW = dW - 16;

        // Detail geometry
        int pathLines = 1;
        if (st != null && font != null && !st.path.isEmpty()) {
            pathLines = Math.min(2, font.split(Component.literal(st.path), Math.max(16, innerW)).size());
            if (pathLines < 1) {
                pathLines = 1;
            }
        }
        boolean verifyingThis = mm.isVerifying() && item != null && item.id.equals(mm.verifyingItem());
        boolean progVerify = st != null && (verifyingThis || "verifying".equals(st.state));
        boolean progDownload = st != null && ("downloading".equals(st.state) || "paused".equals(st.state))
                && st.totalBytes > 0L;
        boolean hasProgress = progVerify || progDownload;
        int msgLines = detailMessageLines(font, st, innerW);
        int y = 32 + pathLines * 10;
        detailProgY = -1;
        detailProgVerify = progVerify;
        if (hasProgress) {
            detailProgY = y + 2;
            y = detailProgY + 20;
        }
        detailMsgY = -1;
        detailMsgLines = msgLines;
        if (msgLines > 0) {
            detailMsgY = y + 2;
            y = detailMsgY + msgLines * 10;
        }
        detailBtnY = y + 4;
        detailH = detailBtnY + 44 + 18 + 8;
        detailPathLines = pathLines;

        if (wide) {
            storageX = 0;
            storageW = colW;
            cardsX = 0;
            cardsY = STORAGE_H + 8;
            cardsW = colW;
            gridX = 0;
            gridY = 0;
            detailX = colW + 8;
            detailY = 0;
            detailW = colW;
        } else {
            storageX = 0;
            storageW = cw;
            cardsX = 0;
            cardsY = 0;
            cardsW = cw;
            gridX = 0;
            int rows = (items.size() + 1) / 2;
            gridY = STORAGE_H + 8;
            detailX = 0;
            detailY = gridY + rows * CARD_H + Math.max(0, rows - 1) * CARD_GAP + 8;
            detailW = cw;
        }

        // Model cards
        if (wide) {
            for (int i = 0; i < items.size(); i++) {
                addModelCard(i, cardsX, cardsY + i * (CARD_H + CARD_GAP), cardsW);
            }
        } else {
            int cardW = (cols() - 1) > 0 ? (cardsW - CARD_GAP) / 2 : cardsW;
            for (int i = 0; i < items.size(); i++) {
                int r = i / 2;
                int c = i % 2;
                addModelCard(i, gridX + c * (cardW + CARD_GAP), gridY + r * (CARD_H + CARD_GAP), cardW);
            }
        }

        // Storage folder fields
        int storageInnerX = storageX + 8;
        int storageInnerW = storageW - 16;
        int applyW = Math.min(76, Math.max(60, storageInnerW / 4));
        int browseW = Math.min(58, Math.max(42, storageInnerW / 6));
        int fieldW = Math.max(40, storageInnerW - applyW - browseW - 8);
        dataDirBox = addContent(new UiTextBox(font, 0, 0, fieldW, 18,
                Component.translatable("chatvoice.models.data_folder")), storageInnerX, 31);
        dataDirBox.setMaxLength(512);
        dataDirBox.setValue(dataDirDraft);
        dataDirBox.setResponder(v -> dataDirDraft = v);
        browseDataButton = addContent(new UiButton(0, 0, browseW, 18,
                Component.translatable("chatvoice.common.browse"), null, UiButton.Style.SECONDARY, () -> {
                    if (!manager().busy() && !manager().hasPausedDownload()) {
                        pickerTarget = 1;
                        FolderPicker.open(Component.translatable("chatvoice.models.data_folder").getString(),
                                dataDirBox == null ? dataDirDraft : dataDirBox.getValue());
                    }
                }), storageInnerX + fieldW + 4, 31);
        applyDataButton = addContent(new UiButton(0, 0, applyW, 18,
                Component.translatable("chatvoice.models.apply"), null, UiButton.Style.SECONDARY,
                () -> manager().configureDataFolder(dataDirBox == null ? dataDirDraft : dataDirBox.getValue())),
                storageInnerX + fieldW + browseW + 8, 31);
        modelsDirBox = addContent(new UiTextBox(font, 0, 0, fieldW, 18,
                Component.translatable("chatvoice.models.models_folder")), storageInnerX, 64);
        modelsDirBox.setMaxLength(512);
        modelsDirBox.setValue(modelsDirDraft);
        modelsDirBox.setResponder(v -> modelsDirDraft = v);
        browseModelsButton = addContent(new UiButton(0, 0, browseW, 18,
                Component.translatable("chatvoice.common.browse"), null, UiButton.Style.SECONDARY, () -> {
                    if (!manager().busy() && !manager().hasPausedDownload()) {
                        pickerTarget = 2;
                        FolderPicker.open(Component.translatable("chatvoice.models.models_folder").getString(),
                                modelsDirBox == null ? modelsDirDraft : modelsDirBox.getValue());
                    }
                }), storageInnerX + fieldW + 4, 64);
        applyModelsButton = addContent(new UiButton(0, 0, applyW, 18,
                Component.translatable("chatvoice.models.apply"), null, UiButton.Style.SECONDARY,
                () -> manager().configureModelsFolder(modelsDirBox == null ? modelsDirDraft
                        : modelsDirBox.getValue())), storageInnerX + fieldW + browseW + 8, 64);

        // Detail widgets
        int innerX = detailX + 8;
        int bw = innerW;
        if (item != null && st != null) {
            final ModelManifest.Item it = item;
            primaryButton = addContent(new UiButton(0, 0, bw, 18, Component.empty(), UiIcons.Icon.DOWNLOAD,
                    UiButton.Style.PRIMARY, () -> onPrimary(it)), innerX, detailY + detailBtnY);
            secondaryButton = addContent(new UiButton(0, 0, bw, 18, Component.empty(), UiIcons.Icon.TRASH,
                    UiButton.Style.DESTRUCTIVE, () -> onSecondary(it)), innerX, detailY + detailBtnY + 22);
            verifyButton = addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.models.verify"),
                    UiIcons.Icon.CHECK, UiButton.Style.SECONDARY, () -> manager().verifyOne(it.id)), innerX,
                    detailY + detailBtnY + 44);
        }
        int total;
        if (wide) {
            int leftH = cardsY + Math.max(1, items.size()) * (CARD_H + CARD_GAP);
            total = Math.max(leftH, detailH);
        } else {
            total = detailY + detailH;
        }
        setContentHeight(total + 4);
        deleteArmedShown = deleteConfirm.isArmed(item == null ? "" : item.id);
        lastKey = layoutKey();
        syncButtons();
    }

    private int cols() {
        return items.size() > 1 ? 2 : 1;
    }

    private void addModelCard(final int i, int x, int y, int w) {
        ModelManifest.Item it = items.get(i);
        ModelManager.ItemStatus st = manager().status(it.id);
        String state = st == null ? "unknown" : st.state;
        addContent(new ModelCard(0, 0, w, CARD_H, itemName(it), stateLabel(state), stateColor(state), i == index,
                () -> select(i)), x, y);
    }

    private String layoutKey() {
        ModelManager mm = manager();
        ModelManifest.Item item = current();
        ModelManager.ItemStatus st = item == null ? null : mm.status(item.id);
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.config.storage().dataDir()).append('|').append(ctx.config.storage().modelsDir())
                .append('|').append(index).append('|').append(mm.isVerifying()).append('|').append(mm.verifyingItem()).append('|')
                .append(mm.activeDownload()).append('|').append(mm.busy()).append('|')
                .append(mm.hasPausedDownload()).append('|')
                .append(mm.loadError()).append('|').append(mm.globalMessage()).append('|')
                .append(deleteConfirm.isArmed(item == null ? "" : item.id)).append('|').append(items.size());
        for (ModelManifest.Item it : items) {
            ModelManager.ItemStatus s = mm.status(it.id);
            sb.append('|').append(it.id).append(':').append(s == null ? "-" : s.state + ":" + s.present + ":"
                    + s.managed + ":" + (s.totalBytes > 0L) + ":" + s.message);
        }
        if (st != null) {
            sb.append('|').append(st.path).append(':').append(st.totalBytes > 0L);
        }
        return sb.toString();
    }

    private void onPrimary(ModelManifest.Item item) {
        if (item == null) {
            return;
        }
        ModelManager mm = manager();
        ModelManager.ItemStatus st = mm.status(item.id);
        if (st == null) {
            return;
        }
        if (item.url.isEmpty()) {
            if ("model".equals(item.kind)) {
                mm.adopt(item.id);
            }
            return;
        }
        String active = mm.activeDownload();
        if (item.id.equals(active) && "downloading".equals(st.state)) {
            mm.pauseDownload();
        } else if (active == null || active.isEmpty()) {
            if ("paused".equals(st.state)) {
                resumeItem(item);
            } else if ("ru-accent".equals(item.id)) {
                mm.installAccent();
            } else {
                mm.startDownload(item.id);
            }
        }
    }

    private void resumeItem(ModelManifest.Item item) {
        if ("qwen-talker".equals(item.id) || "qwen-tokenizer".equals(item.id)) {
            manager().installModels();
        } else if ("whisper-binary".equals(item.id) || "whisper-model".equals(item.id)) {
            manager().installAsr();
        } else if ("runtime-cuda".equals(item.id)) {
            manager().installCudaRuntime();
        } else if ("ru-accent".equals(item.id)) {
            manager().installAccent();
        } else {
            manager().startDownload(item.id);
        }
    }

    private void onSecondary(ModelManifest.Item item) {
        if (item == null) {
            return;
        }
        ModelManager mm = manager();
        ModelManager.ItemStatus st = mm.status(item.id);
        if (st == null) {
            return;
        }
        String active = mm.activeDownload();
        if (item.id.equals(active)) {
            mm.cancelDownload(item.id);
            return;
        }
        if ("paused".equals(st.state)) {
            mm.cancelDownload(item.id);
            return;
        }
        if ("model".equals(item.kind)) {
            return;
        }
        if (deleteConfirm.confirm(item.id)) {
            if ("ru-accent".equals(item.id) && ctx.controller != null) {
                final SpeechController.MaintenanceStop stop = ctx.controller.stopEngineForMaintenance();
                mm.deleteManaged(item.id, stop.latch(), new Runnable() {
                    @Override
                    public void run() {
                        ctx.controller.resumeAfterMaintenance(stop.wasRunning());
                    }
                });
            } else {
                mm.deleteManaged(item.id);
            }
        } else if (st.present) {
            // armed; rebuild shows the confirmation label
        }
        rebuildWidgets();
    }

    private void syncButtons() {
        ModelManager mm = manager();
        ModelManifest.Item item = current();
        ModelManager.ItemStatus st = item == null ? null : mm.status(item.id);
        boolean busy = mm.busy();
        boolean paused = mm.hasPausedDownload();
        String active = mm.activeDownload();
        if (verifyButton != null) {
            verifyButton.active = !busy && !paused;
        }
        if (dataDirBox != null) {
            dataDirBox.setEditable(!busy && !paused);
        }
        if (modelsDirBox != null) {
            modelsDirBox.setEditable(!busy && !paused);
        }
        if (applyDataButton != null) {
            applyDataButton.active = !busy && !paused;
        }
        if (applyModelsButton != null) {
            applyModelsButton.active = !busy && !paused;
        }
        if (browseDataButton != null) {
            browseDataButton.active = !busy && !paused;
        }
        if (browseModelsButton != null) {
            browseModelsButton.active = !busy && !paused;
        }
        if (item == null || st == null || primaryButton == null || secondaryButton == null) {
            if (primaryButton != null) {
                primaryButton.active = false;
            }
            if (secondaryButton != null) {
                secondaryButton.active = false;
            }
            return;
        }
        boolean asrLocked = ("whisper-binary".equals(item.id) || "whisper-model".equals(item.id))
                && mm.asrInstalled();
        if (item.url.isEmpty()) {
            if ("adopted".equals(st.state) || "verified".equals(st.state) || "installed".equals(st.state)
                    || asrLocked) {
                primaryButton.setLabel(Component.translatable("chatvoice.models.present"))
                        .setIcon(UiIcons.Icon.CHECK);
                primaryButton.active = false;
            } else if (item.isPackage()) {
                primaryButton.setLabel(Component.translatable(st.present ? "chatvoice.models.present"
                        : "chatvoice.models.state.missing")).setIcon(st.present ? UiIcons.Icon.CHECK : UiIcons.Icon.DOWNLOAD);
                primaryButton.active = false;
            } else {
                primaryButton.setLabel(Component.translatable("chatvoice.models.adopt"))
                        .setIcon(UiIcons.Icon.FOLDER);
                primaryButton.active = !busy && !paused && st.present;
            }
        } else {
            boolean activeMine = item.id.equals(active);
            if ("runtime-cuda".equals(item.id) && !GpuPolicy.cudaAllowed()) {
                String key = st.present ? "chatvoice.models.present" : "chatvoice.models.cuda_unavailable";
                primaryButton.setLabel(Component.translatable(key))
                        .setIcon(st.present ? UiIcons.Icon.CHECK : UiIcons.Icon.CLOSE);
                primaryButton.active = false;
            } else if (activeMine && "downloading".equals(st.state)) {
                primaryButton.setLabel(Component.translatable("chatvoice.models.pause"))
                        .setIcon(UiIcons.Icon.PAUSE);
                primaryButton.active = true;
            } else if (active != null && !active.isEmpty()) {
                primaryButton.setLabel(Component.translatable("chatvoice.models.download"))
                        .setIcon(UiIcons.Icon.DOWNLOAD);
                primaryButton.active = false;
            } else if ("paused".equals(st.state)) {
                primaryButton.setLabel(Component.translatable("chatvoice.models.resume"))
                        .setIcon(UiIcons.Icon.DOWNLOAD);
                primaryButton.active = !mm.isVerifying();
            } else if (asrLocked || (st.present && ("verified".equals(st.state) || "installed".equals(st.state)))) {
                primaryButton.setLabel(Component.translatable("chatvoice.models.present"))
                        .setIcon(UiIcons.Icon.CHECK);
                primaryButton.active = false;
            } else {
                primaryButton.setLabel(Component.translatable("chatvoice.models.download"))
                        .setIcon(UiIcons.Icon.DOWNLOAD);
                primaryButton.active = !busy && !paused;
            }
        }
        if (item.id.equals(active) || "paused".equals(st.state)) {
            secondaryButton.setLabel(Component.translatable("chatvoice.models.cancel"))
                    .setIcon(UiIcons.Icon.CLOSE);
            secondaryButton.active = true;
        } else if ("model".equals(item.kind) || "runtime-cpu".equals(item.id)
                || "runtime-vulkan".equals(item.id)) {
            secondaryButton.setLabel(Component.translatable("chatvoice.models.delete"))
                    .setIcon(UiIcons.Icon.TRASH);
            secondaryButton.active = false;
        } else if (st.present) {
            boolean confirm = deleteConfirm.isArmed(item.id);
            secondaryButton.setLabel(Component.translatable(confirm ? "chatvoice.models.delete_confirm"
                    : "chatvoice.models.delete")).setIcon(UiIcons.Icon.TRASH);
            secondaryButton.active = !busy && !paused;
        } else {
            secondaryButton.setLabel(Component.translatable("chatvoice.models.delete"))
                    .setIcon(UiIcons.Icon.TRASH);
            secondaryButton.active = false;
        }
    }

    @Override
    protected void onTick() {
        String picked = FolderPicker.takeResult();
        if (picked != null) {
            if (pickerTarget == 1) {
                dataDirDraft = picked;
                if (dataDirBox != null) {
                    dataDirBox.setValue(picked);
                }
            } else if (pickerTarget == 2) {
                modelsDirDraft = picked;
                if (modelsDirBox != null) {
                    modelsDirBox.setValue(picked);
                }
            }
            pickerTarget = -1;
        }
        String nowData = ctx.config.storage().dataDir().toString();
        String nowModels = ctx.config.storage().modelsDir().toString();
        if (!nowData.equals(shownDataDir)) {
            shownDataDir = nowData;
            dataDirDraft = nowData;
        }
        if (!nowModels.equals(shownModelsDir)) {
            shownModelsDir = nowModels;
            modelsDirDraft = nowModels;
        }
        ModelManifest.Item item = current();
        String key = layoutKey();
        if (!key.equals(lastKey) || deleteArmedShown != deleteConfirm.isArmed(item == null ? "" : item.id)) {
            rebuildWidgets();
            return;
        }
        syncButtons();
    }

    private void drawStorage(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        int x = cx(storageX);
        int y = cy(0);
        UiCard.draw(g, x, y, storageW, STORAGE_H);
        UiDraw.text(g, font, Component.translatable("chatvoice.models.storage_title").getString(), x + 8, y + 4,
                UiTheme.TEXT, storageW - 16);
        g.fill(x + 8, y + 16, x + storageW - 8, y + 17, UiTheme.BORDER_SOFT);
        int innerX = x + 8;
        int innerW = storageW - 16;
        UiDraw.text(g, font, Component.translatable("chatvoice.models.data_folder").getString(), innerX, y + 20,
                UiTheme.TEXT2, innerW);
        UiDraw.text(g, font, Component.translatable("chatvoice.models.models_folder").getString(), innerX, y + 53,
                UiTheme.TEXT2, innerW);
        ModelManager mm = manager();
        String totalLine = Component.translatable("chatvoice.models.total_weight",
                sizeText(mm.manifestTotalBytes())).getString();
        UiDraw.text(g, font, totalLine, innerX, y + 86, UiTheme.TEXT2, innerW);
        if (mouseX >= innerX && mouseX < innerX + innerW && mouseY >= y + 86 && mouseY < y + 97) {
            String breakdown = Component.translatable("chatvoice.models.total_breakdown",
                    sizeText(mm.itemsTotalBytes("qwen-talker", "qwen-tokenizer")),
                    sizeText(mm.itemsTotalBytes("whisper-binary", "whisper-model")),
                    sizeText(mm.itemsTotalBytes("runtime-cpu", "runtime-vulkan")),
                    sizeText(mm.itemsTotalBytes("runtime-cuda")),
                    sizeText(mm.itemsTotalBytes("ru-accent"))).getString();
            g.setTooltipForNextFrame(font, Component.literal(breakdown), mouseX, mouseY);
        }
        int sy = y + 98;
        if (!mm.loadError().isEmpty()) {
            String txt = Component.translatable("chatvoice.models.manifest_error", mm.loadError()).getString();
            UiDraw.wrapped(g, font, txt, innerX, sy, UiTheme.ERROR, innerW, 1);
            if (mouseX >= innerX && mouseX < innerX + innerW && mouseY >= sy && mouseY < sy + 10) {
                g.setTooltipForNextFrame(font, Component.literal(txt), mouseX, mouseY);
            }
        } else if (mm.isVerifying()) {
            String activeV = mm.verifyingItem();
            ModelManifest.Item vi = activeV == null || activeV.isEmpty() ? null : mm.find(activeV);
            ModelManager.ItemStatus vs = vi == null ? null : mm.status(vi.id);
            double frac = vs != null && vs.totalBytes > 0L
                    ? Math.min(1.0D, (double) vs.verifiedBytes / (double) vs.totalBytes) : 0.0D;
            String name = vi == null ? (activeV == null ? "-" : activeV) : itemName(vi).getString();
            String txt = Component.translatable("chatvoice.models.verifying", name,
                    Long.toString(Math.round(frac * 100.0D))).getString();
            UiDraw.text(g, font, txt, innerX, sy, UiTheme.INFO, innerW);
            UiProgressBar.draw(g, innerX, sy + 12, innerW, 5, frac, UiTheme.INFO);
        } else {
            String msg = mm.globalMessage();
            if (msg == null) {
                msg = "";
            }
            UiDraw.text(g, font, msg, innerX, sy, UiTheme.TEXT2, innerW);
            if (font.width(msg) > innerW && mouseX >= innerX && mouseX < innerX + innerW && mouseY >= sy
                    && mouseY < sy + 11) {
                g.setTooltipForNextFrame(font, Component.literal(msg), mouseX, mouseY);
            }
        }
    }

    private void drawDetail(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        ModelManager mm = manager();
        ModelManifest.Item item = current();
        ModelManager.ItemStatus st = item == null ? null : mm.status(item.id);
        int x = cx(detailX);
        int y = cy(detailY);
        UiCard.draw(g, x, y, detailW, detailH);
        if (item == null || st == null) {
            UiDraw.text(g, font, Component.translatable("chatvoice.models.none").getString(), x + 8, y + 8,
                    UiTheme.TEXT2, detailW - 16);
            return;
        }
        int innerX = x + 8;
        int innerW = detailW - 16;
        String state = st.state;
        String sLabel = stateLabel(state);
        int sColor = stateColor(state);
        int pillW = Math.min(Math.max(40, innerW - 60), UiStatusPill.width(font, sLabel, true));
        UiStatusPill.draw(g, font, sLabel, x + detailW - 8 - pillW, y + 4, sColor, true, pillW);
        UiDraw.text(g, font, itemName(item).getString(), innerX, y + 5, UiTheme.TEXT, innerW - pillW - 6);
        g.fill(x + 8, y + 16, x + detailW - 8, y + 17, UiTheme.BORDER_SOFT);
        String kind = Component.translatable("chatvoice.models.kind." + item.kind).getString();
        String meta = kind + " | " + sizeText(item.size) + " | " + item.license + " | " + item.id;
        UiDraw.text(g, font, meta, innerX, y + 20, UiTheme.MUTED, innerW);
        if (font.width(meta) > innerW && mouseX >= innerX && mouseX < innerX + innerW && mouseY >= y + 20
                && mouseY < y + 30) {
            g.setTooltipForNextFrame(font, Component.literal(meta), mouseX, mouseY);
        }
        String path = st.path.isEmpty() ? "-" : st.path;
        int py = y + 32;
        int ph = UiDraw.wrapped(g, font, Component.translatable("chatvoice.models.path", path).getString(), innerX, py,
                UiTheme.TEXT2, innerW, detailPathLines);
        if (mouseX >= innerX && mouseX < innerX + innerW && mouseY >= py && mouseY < py + Math.max(ph, 10)) {
            g.setTooltipForNextFrame(font, Component.literal(path), mouseX, mouseY);
        }
        if (detailProgY >= 0) {
            boolean verifyingThis = mm.isVerifying() && item.id.equals(mm.verifyingItem());
            double fraction = 0.0D;
            String progressText;
            int color;
            if (detailProgVerify || verifyingThis || "verifying".equals(state)) {
                fraction = st.totalBytes > 0L ? (double) st.verifiedBytes / (double) st.totalBytes : 0.0D;
                fraction = Math.max(0.0D, Math.min(1.0D, fraction));
                progressText = Component.translatable("chatvoice.models.progress.verify",
                        Long.toString(Math.round(fraction * 100.0D)), mb(st.verifiedBytes),
                        mb(st.totalBytes)).getString();
                color = UiTheme.INFO;
            } else {
                fraction = st.totalBytes > 0L ? (double) st.verifiedBytes / (double) st.totalBytes : 0.0D;
                fraction = Math.max(0.0D, Math.min(1.0D, fraction));
                progressText = Component.translatable("chatvoice.models.progress.download",
                        Long.toString(Math.round(fraction * 100.0D)), mb(st.verifiedBytes),
                        mb(st.totalBytes)).getString();
                color = "paused".equals(state) ? UiTheme.WARN : UiTheme.ACCENT;
            }
            int gy = y + detailProgY;
            UiDraw.text(g, font, progressText, innerX, gy, UiTheme.TEXT2, innerW);
            UiProgressBar.draw(g, innerX, gy + 11, innerW, 5, fraction, color);
        }
        if (detailMsgY >= 0) {
            int msgColor = ("error".equals(state) || "missing".equals(state)) ? UiTheme.ERROR : UiTheme.TEXT2;
            int mh = UiDraw.wrapped(g, font, st.message, innerX, y + detailMsgY, msgColor, innerW, detailMsgLines);
            if (font.split(Component.literal(st.message), innerW).size() > detailMsgLines
                    && mouseX >= innerX && mouseX < innerX + innerW && mouseY >= y + detailMsgY
                    && mouseY < y + detailMsgY + Math.max(mh, 10)) {
                g.setTooltipForNextFrame(font, Component.literal(st.message), mouseX, mouseY);
            }
        }
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        drawStorage(g, font, mouseX, mouseY);
        drawDetail(g, font, mouseX, mouseY);
    }
}
