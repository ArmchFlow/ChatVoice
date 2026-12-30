package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiEmptyState;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiKeyValueRow;
import dev.chatvoice.fabric.ui.design.UiListWidget;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Built-in and custom voice library: browse, choose server default, test. */
public final class VoiceLibraryScreen extends BaseChatVoiceScreen {
    private static final int ROW_H = 18;
    private static final int HEADER_H = 14;
    private static final int DETAIL_Y0 = 36;
    private static final int MAX_TRANSCRIPT_LINES = 4;

    private final List<CustomVoiceLibrary.VoiceEntry> entries = new ArrayList<CustomVoiceLibrary.VoiceEntry>();
    private String selectedId = "";
    private String lastSig = "";
    private int selectedIndex = -1;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int detailX;
    private int detailY;
    private int detailW;
    private int detailH = 112;
    private int descY = DETAIL_Y0;
    private int kvY = -1;
    private int btnY = 90;
    private int transcriptLines;
    private CustomVoiceLibrary.VoiceEntry current;

    public VoiceLibraryScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.VOICES, Component.translatable("chatvoice.voices.title"));
        this.selectedId = ctx.config.defaultVoice == null ? "" : ctx.config.defaultVoice;
    }

    private void refresh() {
        entries.clear();
        entries.addAll(ctx.customVoices.allVoices());
        selectedIndex = -1;
        if (entries.isEmpty()) {
            selectedId = "";
            current = null;
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id.equals(selectedId)) {
                selectedIndex = i;
                break;
            }
        }
        if (selectedIndex < 0) {
            selectedIndex = 0;
            selectedId = entries.get(0).id;
        }
        current = entries.get(selectedIndex);
    }

    private String signature() {
        StringBuilder sb = new StringBuilder();
        sb.append(selectedId).append('|').append(ctx.config.defaultVoice).append('|');
        for (CustomVoiceLibrary.VoiceEntry e : entries) {
            sb.append(e.id).append(':').append(e.displayName).append(':').append(e.builtin).append(';');
        }
        return sb.toString();
    }

    private void step(int dir) {
        if (entries.size() <= 1) {
            return;
        }
        int idx = selectedIndex < 0 ? 0 : selectedIndex;
        idx = (idx + dir + entries.size()) % entries.size();
        selectedId = entries.get(idx).id;
        rebuildWidgets();
    }

    private static String transcriptLabel(CustomVoiceProfile p) {
        String transcript = p.refText == null ? "" : p.refText.replace('\n', ' ').replace('\r', ' ');
        return Component.translatable("chatvoice.mine.info2", transcript).getString();
    }

    private int linesH(Font font, String text, int maxW, int maxLines) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(maxLines, font.split(Component.literal(text), Math.max(16, maxW)).size()) * 10;
    }

    private void computeDetailLayout() {
        Font font = this.font;
        int innerW = detailW - 16;
        descY = DETAIL_Y0;
        if (current == null) {
            detailH = 56;
            btnY = 0;
            kvY = -1;
            transcriptLines = 0;
            return;
        }
        if (current.builtin) {
            int h1 = linesH(font, Component.translatable("chatvoice.voices.builtin_hint").getString(), innerW, 2);
            int h2 = linesH(font, Component.translatable("chatvoice.voices.hint2").getString(), innerW, 2);
            kvY = -1;
            transcriptLines = 0;
            btnY = descY + Math.max(h1, 10) + 2 + Math.max(h2, 10) + 6;
        } else {
            String tLabel = transcriptLabel(current.profile);
            transcriptLines = Math.max(1, linesH(font, tLabel, innerW, MAX_TRANSCRIPT_LINES) / 10);
            kvY = descY + transcriptLines * 10 + 6;
            btnY = kvY + 33 + 6;
        }
        detailH = btnY + 18 + 8;
    }

    @Override
    protected void buildLayout() {
        refresh();
        int cw = contentW();
        if (layout.twoColumns()) {
            int colW = (cw - 8) / 2;
            listX = 0;
            listY = HEADER_H;
            listW = colW;
            listH = Math.max(110, contentH() - HEADER_H);
            detailX = colW + 8;
            detailY = HEADER_H;
            detailW = colW;
        } else {
            listX = 0;
            listY = HEADER_H;
            listW = cw;
            listH = 74;
            detailX = 0;
            detailY = HEADER_H + listH + 8;
            detailW = cw;
        }
        UiButton prev = addContent(new UiButton(0, 0, 20, 14, Component.empty(), UiIcons.Icon.LEFT,
                UiButton.Style.GHOST, () -> step(-1)), cw - 44, 0);
        prev.active = entries.size() > 1;
        UiButton next = addContent(new UiButton(0, 0, 20, 14, Component.empty(), UiIcons.Icon.RIGHT,
                UiButton.Style.GHOST, () -> step(1)), cw - 22, 0);
        next.active = entries.size() > 1;
        computeDetailLayout();
        if (current == null) {
            setContentHeight(detailY + detailH + 4);
            lastSig = signature();
            return;
        }
        UiListWidget<CustomVoiceLibrary.VoiceEntry> list = new UiListWidget<CustomVoiceLibrary.VoiceEntry>(
                0, 0, listW, listH, ROW_H, () -> entries, e -> e.id.equals(selectedId),
                e -> {
                    selectedId = e.id;
                    rebuildWidgets();
                }, this::renderRow, Component.translatable("chatvoice.voices.empty"));
        addContent(list, listX, listY);
        if (selectedIndex >= 0) {
            list.ensureVisible(selectedIndex);
        }
        int innerX = detailX + 8;
        int innerW = detailW - 16;
        int bw = (innerW - 6) / 2;
        boolean isDefault = selectedId.equals(ctx.config.defaultVoice);
        UiButton def = addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.voices.set_default"),
                UiIcons.Icon.STAR, UiButton.Style.PRIMARY, () -> {
                    if (selectedId.isEmpty()) {
                        return;
                    }
                    ctx.config.defaultVoice = selectedId;
                    ctx.config.save();
                    rebuildWidgets();
                }), innerX, detailY + btnY);
        def.active = !isDefault;
        addContent(new UiButton(0, 0, innerW - bw - 6, 18, Component.translatable("chatvoice.button.test"),
                UiIcons.Icon.PLAY, UiButton.Style.SECONDARY, () -> {
                    if (!selectedId.isEmpty()) {
                        ctx.controller.playTestPhrase(selectedId);
                    }
                }), innerX + bw + 6, detailY + btnY);
        setContentHeight(detailY + detailH + 4);
        lastSig = signature();
    }

    @Override
    protected void onTick() {
        if (!signature().equals(lastSig)) {
            rebuildWidgets();
        }
    }

    private void renderRow(GuiGraphicsExtractor g, Font font, CustomVoiceLibrary.VoiceEntry e, int x, int y, int w,
                           int rowH, boolean selected, boolean hovered) {
        int dotY = y + (rowH - 4) / 2;
        g.fill(x, dotY, x + 4, dotY + 4, e.builtin ? UiTheme.INFO : UiTheme.ACCENT);
        int chipW = 0;
        if (e.id.equals(ctx.config.defaultVoice)) {
            String label = Component.translatable("chatvoice.voices.default_short").getString();
            int maxChip = Math.min(Math.max(30, w - 40), 92);
            chipW = Math.min(maxChip, font.width(label) + 6);
            UiDraw.chip(g, font, label, x + w - chipW, y + (rowH - 11) / 2, UiTheme.ACCENT,
                    UiTheme.alpha(UiTheme.ACCENT, 0x1E), UiTheme.alpha(UiTheme.ACCENT, 0x66), maxChip);
        }
        UiDraw.text(g, font, e.displayName, x + 8, y + (rowH - font.lineHeight) / 2 + 1,
                selected ? UiTheme.TEXT : UiTheme.TEXT2, w - 8 - chipW - 4);
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        String counter = Component.translatable("chatvoice.voices.counter",
                Integer.valueOf(entries.isEmpty() ? 0 : selectedIndex + 1),
                Integer.valueOf(entries.size())).getString();
        UiDraw.text(g, font, counter, cx(0), cy(0), UiTheme.TEXT2, contentW() - 50);
        if (current == null) {
            UiEmptyState.draw(g, font, UiIcons.Icon.VOICES, Component.translatable("chatvoice.voices.empty"), null,
                    cx(detailX), cy(detailY), detailW, 56);
            return;
        }
        int x = cx(detailX);
        int y = cy(detailY);
        UiCard.draw(g, x, y, detailW, detailH);
        int innerX = x + 8;
        int innerW = detailW - 16;
        boolean isDefault = current.id.equals(ctx.config.defaultVoice);
        int titleMax = innerW;
        if (isDefault) {
            String badge = Component.translatable("chatvoice.voices.default_badge").getString();
            int maxBadge = Math.max(40, innerW - font.width(current.displayName) - 10);
            int bw = UiDraw.chip(g, font, badge, x + detailW - 8 - Math.min(maxBadge, font.width(badge) + 6), y + 6,
                    UiTheme.ACCENT, UiTheme.alpha(UiTheme.ACCENT, 0x1E), UiTheme.alpha(UiTheme.ACCENT, 0x55),
                    maxBadge);
            titleMax = innerW - bw - 8;
            if (maxBadge < font.width(badge) + 6 && mouseX >= x + detailW - 8 - bw && mouseX < x + detailW - 8
                    && mouseY >= y + 4 && mouseY < y + 19) {
                g.setTooltipForNextFrame(font, Component.literal(badge), mouseX, mouseY);
            }
        }
        UiDraw.text(g, font, current.displayName, innerX, y + 8, UiTheme.TEXT, titleMax);
        String tag = Component.translatable(current.builtin ? "chatvoice.voices.builtin_tag"
                : "chatvoice.voices.custom_tag").getString();
        int tagW = UiDraw.chip(g, font, tag, innerX, y + 19, current.builtin ? UiTheme.INFO : UiTheme.ACCENT,
                UiTheme.SURFACE2, UiTheme.BORDER, 70);
        String source;
        if (current.builtin) {
            source = Component.translatable("chatvoice.voices.source", current.id).getString();
        } else {
            CustomVoiceProfile p = current.profile;
            source = Component.translatable("chatvoice.voices.custom_source", current.id,
                    String.valueOf(p.meta.frames), String.format(Locale.ROOT, "%.2f", p.meta.durationSec)).getString();
        }
        int sourceX = innerX + tagW + 5;
        int sourceMax = innerW - tagW - 5;
        UiDraw.text(g, font, source, sourceX, y + 21, UiTheme.TEXT2, sourceMax);
        if (font.width(source) > sourceMax && mouseX >= sourceX && mouseX < innerX + innerW
                && mouseY >= y + 19 && mouseY < y + 32) {
            g.setTooltipForNextFrame(font, Component.literal(source), mouseX, mouseY);
        }
        if (current.builtin) {
            String hint1 = Component.translatable("chatvoice.voices.builtin_hint").getString();
            String hint2 = Component.translatable("chatvoice.voices.hint2").getString();
            int h1 = UiDraw.wrapped(g, font, hint1, innerX, y + descY, UiTheme.TEXT2, innerW, 2);
            UiDraw.wrapped(g, font, hint2, innerX, y + descY + Math.max(h1, 10) + 2, UiTheme.MUTED, innerW, 2);
        } else {
            CustomVoiceProfile p = current.profile;
            String tLabel = transcriptLabel(p);
            UiDraw.wrapped(g, font, tLabel, innerX, y + descY, UiTheme.TEXT2, innerW, transcriptLines, true);
            if (UiDraw.clipped(font, tLabel, innerW, transcriptLines) && mouseX >= innerX && mouseX < innerX + innerW
                    && mouseY >= y + descY && mouseY < y + descY + transcriptLines * 10) {
                g.setTooltipForNextFrame(font, Component.literal(tLabel), mouseX, mouseY);
            }
            UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.frames").getString(),
                    String.valueOf(p.meta.frames), innerX, y + kvY, innerW, mouseX, mouseY);
            UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.duration").getString(),
                    String.format(Locale.ROOT, "%.2f", p.meta.durationSec), innerX, y + kvY + 11, innerW, mouseX,
                    mouseY);
            UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.voices.extract").getString(),
                    String.format(Locale.ROOT, "%.0f", p.meta.extractMs), innerX, y + kvY + 22, innerW, mouseX,
                    mouseY);
        }
    }
}
