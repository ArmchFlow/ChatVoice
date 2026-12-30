package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.fabric.studio.VoiceStudioService;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.FolderPicker;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiConfirm;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiEmptyState;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiKeyValueRow;
import dev.chatvoice.fabric.ui.design.UiListWidget;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Manage custom voices: details, inline rename, delete confirm, default, voice pack export/import. */
public final class VoiceManagerScreen extends BaseChatVoiceScreen {
    private static final int ROW_H = 18;
    private static final int HEADER_H = 26;
    private static final int ZIP_H = 119;
    private static final int LIST_H_COMPACT = 74;
    private static final int RENAME_BTN_W = 94;
    private static final int TRANSCRIPT_Y = 69;
    private static final int MAX_TRANSCRIPT_LINES = 4;

    private final List<CustomVoiceProfile> voices = new ArrayList<CustomVoiceProfile>();
    private final UiConfirm deleteConfirm = new UiConfirm();
    private String selectedId = "";
    private String listSignature = "";
    private String lastSig = "";
    private String renameText = "";
    private String packPath = "";
    private String lastAutoPath = "";
    private boolean overwriteImport;
    private boolean deleteArmedShown;
    private String localMessage = "";
    private String lastLibMessage = "";
    private String lastHandledPackMessage = "";
    private int selectedIndex = -1;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int detailX;
    private int detailY;
    private int detailW;
    private int detailH;
    private int detailRenameY = 93;
    private int detailBtn1Y = 117;
    private int detailDeleteY = 139;
    private int detailWarnY = 161;
    private int detailTranscriptLines = 2;
    private int zipX;
    private int zipY;
    private int zipW;
    private boolean empty;
    private UiButton prevButton;
    private UiButton nextButton;
    private UiButton renameButton;
    private UiButton defaultButton;
    private UiButton deleteButton;
    private UiButton exportButton;
    private UiButton importButton;
    private UiButton packBrowseButton;
    private UiTextBox renameBox;
    private UiTextBox pathBox;
    private UiToggle overwriteToggle;

    public VoiceManagerScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.MY_VOICES, Component.translatable("chatvoice.mine.title"));
        refreshVoices();
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private void refreshVoices() {
        List<CustomVoiceProfile> now = ctx.customVoices.profiles();
        StringBuilder sig = new StringBuilder();
        for (CustomVoiceProfile p : now) {
            sig.append(p.meta.id).append(';').append(p.meta.displayName).append(';');
        }
        String s = sig.toString();
        if (!s.equals(listSignature)) {
            listSignature = s;
            voices.clear();
            voices.addAll(now);
        }
        selectedIndex = -1;
        for (int i = 0; i < voices.size(); i++) {
            if (voices.get(i).meta.id.equals(selectedId)) {
                selectedIndex = i;
                break;
            }
        }
        if (selectedIndex < 0) {
            selectedId = voices.isEmpty() ? "" : voices.get(0).meta.id;
            selectedIndex = voices.isEmpty() ? -1 : 0;
            onSelectionChanged();
        }
    }

    private void onSelectionChanged() {
        deleteConfirm.clear();
        deleteArmedShown = false;
        renameText = "";
        String nextDefault = selectedId.isEmpty() ? "" : ctx.voiceStudio.defaultPackPath(selectedId);
        if (packPath.isEmpty() || packPath.equals(lastAutoPath)) {
            packPath = nextDefault;
            lastAutoPath = nextDefault;
        }
    }

    private void select(String id) {
        if (!id.equals(selectedId)) {
            selectedId = id;
            onSelectionChanged();
            rebuildWidgets();
        }
    }

    private void step(int dir) {
        if (voices.size() <= 1) {
            return;
        }
        int idx = selectedIndex < 0 ? 0 : selectedIndex;
        idx = (idx + dir + voices.size()) % voices.size();
        select(voices.get(idx).meta.id);
    }

    private String warningText() {
        String base = tr("chatvoice.mine.delete_warning");
        if (selectedId.equals(ctx.config.defaultVoice)) {
            base = base + "\n" + tr("chatvoice.mine.delete_serena_note");
        }
        return base;
    }

    private int warningLines(Font font, int maxW) {
        if (font == null) {
            return 2;
        }
        return Math.max(1, font.split(Component.literal(warningText()), Math.max(16, maxW)).size());
    }

    private String transcriptLabel(CustomVoiceProfile p) {
        String transcript = p.refText == null ? "" : p.refText.replace('\n', ' ').replace('\r', ' ');
        return tr("chatvoice.mine.info2", transcript);
    }

    private int transcriptLineCount(Font font, CustomVoiceProfile p, int innerW) {
        if (font == null || p == null) {
            return 2;
        }
        int n = font.split(Component.literal(transcriptLabel(p)), Math.max(16, innerW)).size();
        return Math.max(1, Math.min(MAX_TRANSCRIPT_LINES, n));
    }

    private String signature() {
        VoiceStudioService.PackSnapshot pack = ctx.voiceStudio.pack();
        String libMsg = ctx.voiceStudio.libraryMessage();
        return listSignature + "|" + selectedId + "|" + ctx.config.defaultVoice + "|" + pack.busy + "|"
                + pack.previewOk + "|" + pack.voiceId + "|" + pack.message + "|" + pack.error + "|"
                + (libMsg == null ? "" : libMsg) + "|" + localMessage;
    }

    @Override
    protected void buildLayout() {
        refreshVoices();
        empty = voices.isEmpty();
        int cw = contentW();
        boolean wide = layout.twoColumns();
        int colW = (cw - 8) / 2;
        int dW = wide ? colW : cw;
        Font font = this.font;
        boolean armed = !empty && !selectedId.isEmpty() && deleteConfirm.isArmed(selectedId);
        int innerDW = dW - 16;
        int tLines = 2;
        if (!empty && selectedIndex >= 0 && selectedIndex < voices.size()) {
            tLines = transcriptLineCount(font, voices.get(selectedIndex), innerDW);
        }
        detailTranscriptLines = tLines;
        detailRenameY = TRANSCRIPT_Y + tLines * 10 + 4;
        detailBtn1Y = detailRenameY + 18 + 6;
        detailDeleteY = detailBtn1Y + 18 + 4;
        detailWarnY = detailDeleteY + 18 + 4;
        int dH = armed ? detailWarnY + warningLines(font, innerDW) * 10 + 6 : detailDeleteY + 18 + 6;
        if (empty) {
            detailX = 0;
            detailY = HEADER_H;
            detailW = cw;
            detailH = 0;
            int bw = Math.min(200, cw);
            addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.mine.open_studio"),
                    UiIcons.Icon.STUDIO, UiButton.Style.PRIMARY, () -> navigate(UiSection.STUDIO)), (cw - bw) / 2,
                    HEADER_H + 62);
            zipX = 0;
            zipY = HEADER_H + 62 + 18 + 12;
            zipW = cw;
        } else if (wide) {
            listX = 0;
            listY = HEADER_H;
            listW = colW;
            listH = Math.max(120, dH);
            detailX = colW + 8;
            detailY = HEADER_H;
            detailW = colW;
            detailH = dH;
            zipX = 0;
            zipY = HEADER_H + Math.max(listH, dH) + 8;
            zipW = cw;
        } else {
            listX = 0;
            listY = HEADER_H;
            listW = cw;
            listH = LIST_H_COMPACT;
            detailX = 0;
            detailY = HEADER_H + listH + 8;
            detailW = cw;
            detailH = dH;
            zipX = 0;
            zipY = detailY + dH + 8;
            zipW = cw;
        }
        prevButton = addContent(new UiButton(0, 0, 20, 14, Component.empty(), UiIcons.Icon.LEFT,
                UiButton.Style.GHOST, () -> step(-1)), cw - 44, 0);
        prevButton.active = voices.size() > 1;
        nextButton = addContent(new UiButton(0, 0, 20, 14, Component.empty(), UiIcons.Icon.RIGHT,
                UiButton.Style.GHOST, () -> step(1)), cw - 22, 0);
        nextButton.active = voices.size() > 1;
        if (!empty) {
            UiListWidget<CustomVoiceProfile> list = new UiListWidget<CustomVoiceProfile>(0, 0, listW, listH, ROW_H,
                    () -> voices, p -> p.meta.id.equals(selectedId), p -> select(p.meta.id), this::renderRow,
                    Component.translatable("chatvoice.mine.empty"));
            addContent(list, listX, listY);
            if (selectedIndex >= 0) {
                list.ensureVisible(selectedIndex);
            }
            buildDetail();
        }
        addZipCard();
        setContentHeight(zipY + ZIP_H + 4);
        deleteArmedShown = armed;
        lastSig = signature();
        syncButtons();
    }

    private void buildDetail() {
        int innerX = detailX + 8;
        int innerW = detailW - 16;
        int renameBoxW = innerW - RENAME_BTN_W - 6;
        renameBox = new UiTextBox(this.font, 0, 0, renameBoxW, 18, Component.translatable("chatvoice.mine.rename"));
        renameBox.setMaxLength(128);
        renameBox.setHint(Component.translatable("chatvoice.mine.rename_hint"));
        renameBox.setValue(renameText);
        renameBox.setResponder(v -> renameText = v);
        addContent(renameBox, innerX, detailY + detailRenameY);
        renameButton = addContent(new UiButton(0, 0, RENAME_BTN_W, 18,
                Component.translatable("chatvoice.mine.rename_button"), null, UiButton.Style.SECONDARY, () -> {
                    if (!selectedId.isEmpty()) {
                        ctx.voiceStudio.renameVoice(selectedId, renameBox == null ? renameText : renameBox.getValue());
                        renameText = "";
                        rebuildWidgets();
                    }
                }), innerX + renameBoxW + 6, detailY + detailRenameY);
        int bw = (innerW - 6) / 2;
        addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.players.test"), UiIcons.Icon.PLAY,
                UiButton.Style.PRIMARY, () -> {
                    if (!selectedId.isEmpty()) {
                        ctx.controller.playTestPhrase(selectedId);
                    }
                }), innerX, detailY + detailBtn1Y);
        defaultButton = addContent(new UiButton(0, 0, innerW - bw - 6, 18,
                Component.translatable("chatvoice.mine.set_default"), null, UiButton.Style.SECONDARY, () -> {
                    if (!selectedId.isEmpty()) {
                        ctx.config.defaultVoice = selectedId;
                        ctx.config.save();
                        localMessage = tr("chatvoice.mine.default_set", selectedId);
                        rebuildWidgets();
                    }
                }), innerX + bw + 6, detailY + detailBtn1Y);
        defaultButton.active = !selectedId.equals(ctx.config.defaultVoice);
        boolean armedShown = deleteConfirm.isArmed(selectedId);
        deleteButton = addContent(new UiButton(0, 0, innerW, 18,
                Component.translatable(armedShown ? "chatvoice.mine.delete_confirm" : "chatvoice.mine.delete"),
                UiIcons.Icon.TRASH, UiButton.Style.DESTRUCTIVE, () -> {
                    if (selectedId.isEmpty()) {
                        return;
                    }
                    if (deleteConfirm.confirm(selectedId)) {
                        ctx.voiceStudio.deleteVoice(selectedId);
                    }
                    rebuildWidgets();
                }), innerX, detailY + detailDeleteY);
    }

    private void addZipCard() {
        int zx = zipX + 8;
        int zw = zipW - 16;
        boolean busy = ctx.voiceStudio.pack().busy;
        int browseW = Math.min(64, Math.max(42, zw / 4));
        int fieldW = Math.max(40, zw - browseW - 4);
        pathBox = new UiTextBox(this.font, 0, 0, fieldW, 18, Component.translatable("chatvoice.mine.path"));
        pathBox.setMaxLength(512);
        pathBox.setHint(Component.translatable("chatvoice.mine.path_hint"));
        pathBox.setValue(packPath);
        pathBox.setResponder(v -> packPath = v);
        addContent(pathBox, zx, zipY + 21);
        packBrowseButton = addContent(new UiButton(0, 0, browseW, 18,
                Component.translatable("chatvoice.common.browse"), UiIcons.Icon.FOLDER, UiButton.Style.SECONDARY, () -> {
                    if (!ctx.voiceStudio.pack().busy) {
                        FolderPicker.openFile(tr("chatvoice.mine.path"),
                                pathBox == null ? packPath : pathBox.getValue(), "zip");
                    }
                }), zx + fieldW + 4, zipY + 21);
        int bw = (zw - 6) / 2;
        exportButton = addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.mine.export"),
                UiIcons.Icon.EXPORT, UiButton.Style.PRIMARY, () -> {
                    if (!selectedId.isEmpty()) {
                        ctx.voiceStudio.exportPack(selectedId, packPath);
                    }
                }), zx, zipY + 43);
        importButton = addContent(new UiButton(0, 0, zw - bw - 6, 18, Component.translatable("chatvoice.mine.import"),
                UiIcons.Icon.IMPORT, UiButton.Style.SECONDARY, () -> {
                    ctx.voiceStudio.importPack(pathBox == null ? packPath : pathBox.getValue(), overwriteImport);
                }), zx + bw + 6, zipY + 43);
        overwriteToggle = addContent(new UiToggle(0, 0, zw, 26,
                Component.translatable(overwriteImport ? "chatvoice.pack.overwrite_on" : "chatvoice.pack.overwrite_off"),
                Component.translatable("chatvoice.pack.overwrite_desc"), () -> overwriteImport, () -> {
                    overwriteImport = !overwriteImport;
                    rebuildWidgets();
                }), zx, zipY + 64);
        exportButton.active = !selectedId.isEmpty() && !busy;
        importButton.active = !busy && !(pathBox == null ? packPath : pathBox.getValue()).trim().isEmpty();
        overwriteToggle.active = !busy;
        pathBox.setEditable(!busy);
    }

    private void syncButtons() {
        VoiceStudioService.PackSnapshot pack = ctx.voiceStudio.pack();
        boolean busy = pack.busy;
        boolean has = !selectedId.isEmpty();
        if (prevButton != null) {
            prevButton.active = voices.size() > 1;
        }
        if (nextButton != null) {
            nextButton.active = voices.size() > 1;
        }
        if (renameButton != null) {
            String v = renameBox == null ? renameText : renameBox.getValue();
            renameButton.active = has && !busy && CustomVoiceStore.normalizeDisplayName(v) != null;
        }
        if (defaultButton != null) {
            defaultButton.active = has && !selectedId.equals(ctx.config.defaultVoice);
        }
        if (deleteButton != null) {
            deleteButton.active = has && !busy;
        }
        if (exportButton != null) {
            exportButton.active = has && !busy;
        }
        if (importButton != null) {
            importButton.active = !busy && !(pathBox == null ? packPath : pathBox.getValue()).trim().isEmpty();
        }
        if (overwriteToggle != null) {
            overwriteToggle.active = !busy;
        }
        if (packBrowseButton != null) {
            packBrowseButton.active = !busy;
        }
        if (renameBox != null) {
            renameBox.setEditable(!busy && has);
        }
        if (pathBox != null) {
            pathBox.setEditable(!busy);
        }
    }

    @Override
    protected void onTick() {
        refreshVoices();
        String picked = FolderPicker.takeResult();
        if (picked != null) {
            packPath = picked;
            if (pathBox != null) {
                pathBox.setValue(picked);
            }
        }
        VoiceStudioService.PackSnapshot pack = ctx.voiceStudio.pack();
        String msg = ctx.voiceStudio.libraryMessage();
        boolean changed = false;
        if (msg != null && !msg.equals(lastLibMessage)) {
            lastLibMessage = msg;
            if (!localMessage.isEmpty()) {
                localMessage = "";
                changed = true;
            }
        }
        if (pack.previewOk && !pack.voiceId.isEmpty() && !pack.message.isEmpty()
                && !pack.message.equals(lastHandledPackMessage) && ctx.customVoices.contains(pack.voiceId)
                && !pack.voiceId.equals(selectedId) && pack.message.startsWith("Imported voice")) {
            lastHandledPackMessage = pack.message;
            selectedId = pack.voiceId;
            onSelectionChanged();
            changed = true;
        }
        if (deleteArmedShown != deleteConfirm.isArmed(selectedId)) {
            changed = true;
        }
        if (changed || !signature().equals(lastSig)) {
            rebuildWidgets();
            return;
        }
        syncButtons();
    }

    private void renderRow(GuiGraphicsExtractor g, Font font, CustomVoiceProfile p, int x, int y, int w, int rowH,
                           boolean selected, boolean hovered) {
        int dotY = y + (rowH - 4) / 2;
        g.fill(x, dotY, x + 4, dotY + 4, UiTheme.ACCENT);
        int chipW = 0;
        if (p.meta.id.equals(ctx.config.defaultVoice)) {
            String label = tr("chatvoice.voices.default_short");
            int maxChip = Math.min(Math.max(30, w - 40), 92);
            chipW = Math.min(maxChip, font.width(label) + 6);
            UiDraw.chip(g, font, label, x + w - chipW, y + (rowH - 11) / 2, UiTheme.ACCENT,
                    UiTheme.alpha(UiTheme.ACCENT, 0x1E), UiTheme.alpha(UiTheme.ACCENT, 0x66), maxChip);
        }
        UiDraw.text(g, font, p.meta.displayName, x + 8, y + (rowH - font.lineHeight) / 2 + 1,
                selected ? UiTheme.TEXT : UiTheme.TEXT2, w - 8 - chipW - 4);
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        String counter = tr("chatvoice.voices.counter",
                String.valueOf(voices.isEmpty() ? 0 : selectedIndex + 1), String.valueOf(voices.size()));
        UiDraw.text(g, font, counter, cx(0), cy(0), UiTheme.TEXT2, contentW() - 50);
        String libMsg = ctx.voiceStudio.libraryMessage();
        String status = !localMessage.isEmpty() ? localMessage : (libMsg == null ? "" : libMsg);
        if (!status.isEmpty()) {
            UiDraw.text(g, font, status, cx(0), cy(12), UiTheme.TEXT2, contentW());
            if (font.width(status) > contentW() && mouseX >= cx(0) && mouseX < cx(contentW())
                    && mouseY >= cy(12) && mouseY < cy(12) + 11) {
                g.setTooltipForNextFrame(font, Component.literal(status), mouseX, mouseY);
            }
        }
        if (empty) {
            UiEmptyState.draw(g, font, UiIcons.Icon.MY_VOICES, Component.translatable("chatvoice.mine.empty_title"),
                    Component.translatable("chatvoice.mine.empty_hint"), cx(0), cy(HEADER_H), contentW(), 58);
        } else {
            CustomVoiceProfile p = selectedIndex >= 0 && selectedIndex < voices.size() ? voices.get(selectedIndex)
                    : null;
            if (p != null) {
                int x = cx(detailX);
                int y = cy(detailY);
                UiCard.draw(g, x, y, detailW, detailH);
                int innerX = x + 8;
                int innerW = detailW - 16;
                boolean isDefault = p.meta.id.equals(ctx.config.defaultVoice);
                int titleMax = innerW;
                if (isDefault) {
                    String badge = tr("chatvoice.voices.default_badge");
                    int maxBadge = Math.max(40, innerW - font.width(p.meta.displayName) - 10);
                    int bw = UiDraw.chip(g, font, badge, x + detailW - 8 - Math.min(maxBadge, font.width(badge) + 6),
                            y + 6, UiTheme.ACCENT, UiTheme.alpha(UiTheme.ACCENT, 0x1E),
                            UiTheme.alpha(UiTheme.ACCENT, 0x55), maxBadge);
                    titleMax = innerW - bw - 8;
                }
                UiDraw.text(g, font, p.meta.displayName, innerX, y + 8, UiTheme.TEXT, titleMax);
                UiDraw.text(g, font, p.meta.id, innerX, y + 19, UiTheme.MUTED, innerW);
                UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.frames"),
                        String.valueOf(p.meta.frames), innerX, y + 33, innerW, mouseX, mouseY);
                UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.duration"),
                        String.format(Locale.ROOT, "%.2f", p.meta.durationSec), innerX, y + 44, innerW, mouseX,
                        mouseY);
                UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.extract"),
                        String.format(Locale.ROOT, "%.0f", p.meta.extractMs), innerX, y + 55, innerW, mouseX, mouseY);
                String tLabel = transcriptLabel(p);
                UiDraw.wrapped(g, font, tLabel, innerX, y + TRANSCRIPT_Y, UiTheme.TEXT2, innerW,
                        detailTranscriptLines, true);
                if (UiDraw.clipped(font, tLabel, innerW, detailTranscriptLines) && mouseX >= innerX
                        && mouseX < innerX + innerW && mouseY >= y + TRANSCRIPT_Y
                        && mouseY < y + TRANSCRIPT_Y + detailTranscriptLines * 10) {
                    g.setTooltipForNextFrame(font, Component.literal(tLabel), mouseX, mouseY);
                }
                if (deleteConfirm.isArmed(selectedId)) {
                    UiDraw.wrapped(g, font, warningText(), innerX, y + detailWarnY, UiTheme.WARN, innerW, 4);
                }
            }
        }
        // Voice pack (ZIP) card
        int zx = cx(zipX);
        int zy = cy(zipY);
        UiCard.draw(g, zx, zy, zipW, ZIP_H);
        UiDraw.text(g, font, tr("chatvoice.mine.zip_title"), zx + 8, zy + 4, UiTheme.TEXT, zipW - 16);
        g.fill(zx + 8, zy + 16, zx + zipW - 8, zy + 17, UiTheme.BORDER_SOFT);
        VoiceStudioService.PackSnapshot pack = ctx.voiceStudio.pack();
        String z1;
        int color;
        if (pack.busy) {
            z1 = tr("chatvoice.profiles.busy");
            color = UiTheme.INFO;
        } else if (!pack.error.isEmpty()) {
            z1 = pack.error;
            color = UiTheme.ERROR;
        } else if (!pack.message.isEmpty()) {
            z1 = pack.message;
            color = UiTheme.ACCENT;
        } else {
            z1 = "";
            color = UiTheme.TEXT2;
        }
        if (!z1.isEmpty()) {
            int linesTotal = font.split(Component.literal(z1), Math.max(16, zipW - 16)).size();
            int zh = UiDraw.wrapped(g, font, z1, zx + 8, zy + 93, color, zipW - 16, 2);
            if (linesTotal > 2 && mouseX >= zx + 8 && mouseX < zx + zipW - 8 && mouseY >= zy + 92
                    && mouseY < zy + 92 + Math.max(zh, 10)) {
                g.setTooltipForNextFrame(font, Component.literal(z1), mouseX, mouseY);
            }
        }
    }
}
