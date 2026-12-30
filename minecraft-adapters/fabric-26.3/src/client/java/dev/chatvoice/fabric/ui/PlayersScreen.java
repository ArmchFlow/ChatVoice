package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.profile.PlayerProfileService;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiDropdown;
import dev.chatvoice.fabric.ui.design.UiEmptyState;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiListWidget;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiSlider;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Advanced server player list: voice assignment, speech toggle, volume slider (0-200%), test, reset. */
public final class PlayersScreen extends BaseChatVoiceScreen {
    private static final int ROW_H = 18;
    private static final int HEADER_H = 14;
    private static final int DETAIL_H = 160;

    private final List<PlayerProfileService.PlayerView> views = new ArrayList<PlayerProfileService.PlayerView>();
    private final List<String> voiceIds = new ArrayList<String>();
    private final List<String> voiceNames = new ArrayList<String>();
    private UUID selected;
    private String lastSig = "";
    private int selectedIndex = -1;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int detailX;
    private int detailY;
    private int detailW;
    private PlayerProfileService.PlayerView current;
    private double pendingVolume = -1.0D;

    public PlayersScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.PLAYERS, Component.translatable("chatvoice.players.title"));
    }

    private void refresh() {
        views.clear();
        if (minecraft != null) {
            views.addAll(ctx.profiles.views(minecraft));
        }
        voiceIds.clear();
        voiceNames.clear();
        for (CustomVoiceLibrary.VoiceEntry e : ctx.customVoices.allVoices()) {
            voiceIds.add(e.id);
            voiceNames.add(e.displayName);
        }
        if (views.isEmpty()) {
            selected = null;
            selectedIndex = -1;
            current = null;
            return;
        }
        selectedIndex = -1;
        if (selected != null) {
            for (int i = 0; i < views.size(); i++) {
                if (selected.equals(views.get(i).uuid)) {
                    selectedIndex = i;
                    break;
                }
            }
        }
        if (selectedIndex < 0) {
            selectedIndex = 0;
            selected = views.get(0).uuid;
        }
        current = views.get(selectedIndex);
    }

    private String signature() {
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.profiles.serverKey()).append('|').append(selected).append('|');
        for (PlayerProfileService.PlayerView v : views) {
            sb.append(v.uuid).append(':').append(v.name).append(':').append(v.online).append(':')
                    .append(v.voiceId).append(':').append(v.enabled).append(':').append(v.volume).append(';');
        }
        sb.append('|').append(voiceIds.size());
        return sb.toString();
    }

    private String voiceLabel(String voiceId) {
        if (voiceId == null || voiceId.isEmpty()) {
            return Component.translatable("chatvoice.players.voice_default").getString();
        }
        for (int i = 0; i < voiceIds.size(); i++) {
            if (voiceIds.get(i).equals(voiceId)) {
                return voiceNames.get(i);
            }
        }
        return voiceId;
    }

    private void step(int dir) {
        if (views.size() <= 1) {
            return;
        }
        int idx = selectedIndex < 0 ? 0 : selectedIndex;
        idx = (idx + dir + views.size()) % views.size();
        selected = views.get(idx).uuid;
        pendingVolume = -1.0D;
        rebuildWidgets();
    }

    @Override
    protected void buildLayout() {
        pendingVolume = -1.0D;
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
        prev.active = views.size() > 1;
        UiButton next = addContent(new UiButton(0, 0, 20, 14, Component.empty(), UiIcons.Icon.RIGHT,
                UiButton.Style.GHOST, () -> step(1)), cw - 22, 0);
        next.active = views.size() > 1;
        if (current != null) {
            UiListWidget<PlayerProfileService.PlayerView> list = new UiListWidget<PlayerProfileService.PlayerView>(
                    0, 0, listW, listH, ROW_H, () -> views, v -> selected != null && selected.equals(v.uuid),
                    v -> {
                        selected = v.uuid;
                        pendingVolume = -1.0D;
                        rebuildWidgets();
                    }, this::renderRow, Component.translatable("chatvoice.players.none"));
            addContent(list, listX, listY);
            if (selectedIndex >= 0) {
                list.ensureVisible(selectedIndex);
            }
            buildDetail();
            setContentHeight(detailY + DETAIL_H + 4);
        } else {
            setContentHeight(detailY + 56);
        }
        lastSig = signature();
    }

    private void buildDetail() {
        final PlayerProfileService.PlayerView v = current;
        if (v == null) {
            return;
        }
        int innerX = detailX + 8;
        int innerW = detailW - 16;
        List<UiDropdown.Option<String>> opts = new ArrayList<UiDropdown.Option<String>>();
        opts.add(new UiDropdown.Option<String>("", Component.translatable("chatvoice.players.voice_default")));
        for (int i = 0; i < voiceIds.size(); i++) {
            opts.add(new UiDropdown.Option<String>(voiceIds.get(i), Component.literal(voiceNames.get(i))));
        }
        addContent(new UiDropdown<String>(0, 0, innerW, 18, opts,
                () -> v.voiceId == null ? "" : v.voiceId,
                id -> {
                    ctx.profiles.setVoice(v.uuid, v.name, id);
                    rebuildWidgets();
                }), innerX, detailY + 44);
        addContent(new UiSegmented<Boolean>(0, 0, innerW, 18, Arrays.asList(
                new UiSegmented.Option<Boolean>(Boolean.TRUE, Component.translatable("chatvoice.players.state_on")),
                new UiSegmented.Option<Boolean>(Boolean.FALSE, Component.translatable("chatvoice.players.state_off"))),
                () -> Boolean.valueOf(v.enabled),
                value -> {
                    ctx.profiles.setEnabled(v.uuid, v.name, value.booleanValue());
                    rebuildWidgets();
                }), innerX, detailY + 77);
        addContent(new UiSlider(0, 0, innerW, 18, 0.0D, 200.0D, 1.0D, "%", true,
                () -> Double.valueOf(pendingVolume >= 0.0D ? pendingVolume : v.volume * 100.0D),
                val -> pendingVolume = val.doubleValue(), () -> {
                    double vol = pendingVolume;
                    pendingVolume = -1.0D;
                    if (vol >= 0.0D) {
                        ctx.profiles.setVolume(v.uuid, v.name, vol / 100.0D);
                    }
                }), innerX, detailY + 111);
        int bw = (innerW - 6) / 2;
        addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.players.test"), UiIcons.Icon.PLAY,
                UiButton.Style.PRIMARY, () -> ctx.controller.playTestPhrase(v.voiceId)), innerX, detailY + 134);
        addContent(new UiButton(0, 0, innerW - bw - 6, 18, Component.translatable("chatvoice.players.reset"),
                UiIcons.Icon.REFRESH, UiButton.Style.SECONDARY, () -> {
                    ctx.profiles.resetPlayer(v.uuid, v.name);
                    pendingVolume = -1.0D;
                    rebuildWidgets();
                }), innerX + bw + 6, detailY + 134);
    }

    @Override
    protected void onTick() {
        refresh();
        if (!signature().equals(lastSig)) {
            rebuildWidgets();
        }
    }

    private void renderRow(GuiGraphicsExtractor g, Font font, PlayerProfileService.PlayerView v, int x, int y, int w,
                           int rowH, boolean selected, boolean hovered) {
        int dotY = y + (rowH - 4) / 2;
        g.fill(x, dotY, x + 4, dotY + 4, v.online ? UiTheme.ACCENT : UiTheme.MUTED);
        String chipLabel = null;
        int chipFg = UiTheme.TEXT2;
        int chipBg = UiTheme.SURFACE2;
        int chipBorder = UiTheme.BORDER;
        if (!v.enabled) {
            chipLabel = Component.translatable("chatvoice.players.state_off").getString();
            chipFg = UiTheme.ERROR;
            chipBg = UiTheme.ERROR_BG;
            chipBorder = UiTheme.alpha(UiTheme.ERROR, 0x88);
        } else {
            String voice = voiceLabel(v.voiceId);
            if (v.voiceId != null && !v.voiceId.isEmpty()) {
                chipLabel = voice;
                chipFg = UiTheme.ACCENT;
                chipBg = UiTheme.alpha(UiTheme.ACCENT, 0x1E);
                chipBorder = UiTheme.alpha(UiTheme.ACCENT, 0x66);
            }
        }
        int chipW = 0;
        if (chipLabel != null) {
            int maxChip = Math.min(Math.max(30, w - 44), 78);
            chipW = Math.min(maxChip, font.width(chipLabel) + 6);
            UiDraw.chip(g, font, chipLabel, x + w - chipW, y + (rowH - 11) / 2, chipFg, chipBg, chipBorder, maxChip);
        }
        UiDraw.text(g, font, v.name == null ? "" : v.name, x + 8, y + (rowH - font.lineHeight) / 2 + 1,
                selected ? UiTheme.TEXT : UiTheme.TEXT2, w - 8 - chipW - 4);
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        String server = ctx.profiles.serverDisplayName();
        String serverText = server == null || server.isEmpty() ? "-" : server;
        String header = Component.translatable("chatvoice.players.server", serverText).getString();
        UiDraw.text(g, font, header, cx(0), cy(0), UiTheme.TEXT2, contentW() - 50);
        if (mouseX >= cx(0) && mouseX < cx(contentW() - 50) && mouseY >= cy(0) && mouseY < cy(0) + 12) {
            g.setTooltipForNextFrame(font, Component.literal(header).append("\n")
                    .append(Component.translatable("chatvoice.players.hint")), mouseX, mouseY);
        }
        if (current == null) {
            int emptyH = layout.twoColumns() ? Math.max(110, contentH() - HEADER_H) : 56;
            UiEmptyState.draw(g, font, UiIcons.Icon.PLAYERS, Component.translatable("chatvoice.players.none"),
                    Component.translatable("chatvoice.players.empty"), cx(detailX), cy(detailY), detailW, emptyH);
            return;
        }
        int x = cx(detailX);
        int y = cy(detailY);
        UiCard.draw(g, x, y, detailW, DETAIL_H);
        int innerX = x + 8;
        int innerW = detailW - 16;
        String onlineLabel = Component.translatable(current.online ? "chatvoice.players.online"
                : "chatvoice.players.offline").getString();
        int pw = UiStatusPill.width(font, onlineLabel, true);
        UiStatusPill.draw(g, font, onlineLabel, x + detailW - 8 - pw, y + 6,
                current.online ? UiTheme.ACCENT : UiTheme.MUTED, true);
        UiDraw.text(g, font, current.name == null ? "" : current.name, innerX, y + 8, UiTheme.TEXT,
                innerW - pw - 6);
        String uuidText = String.valueOf(current.uuid);
        UiDraw.text(g, font, uuidText, innerX, y + 19, UiTheme.MUTED, innerW);
        if (font.width(uuidText) > innerW && mouseX >= innerX && mouseX < innerX + innerW
                && mouseY >= y + 19 && mouseY < y + 30) {
            g.setTooltipForNextFrame(font, Component.literal(uuidText), mouseX, mouseY);
        }
        UiDraw.text(g, font, Component.translatable("chatvoice.players.voice_label").getString(), innerX, y + 33,
                UiTheme.TEXT2, innerW);
        UiDraw.text(g, font, Component.translatable("chatvoice.players.speech_label").getString(), innerX, y + 66,
                UiTheme.TEXT2, innerW);
        double shownVol = pendingVolume >= 0.0D ? pendingVolume : current.volume * 100.0D;
        UiDraw.text(g, font, Component.translatable("chatvoice.players.volume",
                String.valueOf(Math.round(shownVol))).getString(), innerX, y + 100, UiTheme.TEXT2, innerW);
    }
}
