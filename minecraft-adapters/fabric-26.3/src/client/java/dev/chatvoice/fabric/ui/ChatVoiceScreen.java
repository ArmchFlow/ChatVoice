package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiKeyValueRow;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSlider;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiTile;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Advanced overview dashboard: engine status, queue counters, speech controls and quick access. */
public final class ChatVoiceScreen extends BaseChatVoiceScreen {
    private static final UiSection[] QUICK_TILES = new UiSection[] {
            UiSection.PLAYERS, UiSection.VOICES, UiSection.STUDIO, UiSection.MY_VOICES,
            UiSection.MODELS, UiSection.ENGINE, UiSection.FILTERS, UiSection.SETTINGS
    };
    private static final int TILE_H = 28;
    private static final int TILE_GAP = 6;
    private static final int ENGINE_H = 64;
    private static final int QUEUE_H = 48;
    private static final int CONTROL_H = 108;
    private static final int BANNER_H = 30;

    private int engineX;
    private int engineY;
    private int engineW;
    private int queueX;
    private int queueY;
    private int queueW;
    private int controlX;
    private int controlY;
    private int controlW;
    private int quickX;
    private int quickY;
    private int quickW;
    private int quickH;
    private int bannerX;
    private int bannerY;
    private int bannerW;
    private boolean hasBanner;

    public ChatVoiceScreen(UiContext ctx) {
        this(ctx, ctx == null ? null : ctx.rootParent);
    }

    public ChatVoiceScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.OVERVIEW, Component.translatable("chatvoice.screen.title"));
    }

    private static int quickTilesBottom() {
        return 21 + 4 * TILE_H + 3 * TILE_GAP;
    }

    private static int quickLabelY() {
        return quickTilesBottom() + 6;
    }

    private static int quickSliderY() {
        return quickLabelY() + 11;
    }

    private static int quickHeight() {
        return quickSliderY() + 18 + 7;
    }

    @Override
    protected void buildLayout() {
        int cw = contentW();
        int y = 0;
        hasBanner = ctx != null && ctx.config != null && ctx.config.needsWizard();
        if (hasBanner) {
            bannerX = 0;
            bannerY = 0;
            bannerW = cw;
            int bw = 104;
            addContent(new UiButton(0, 0, bw, 16, Component.translatable("chatvoice.overview.wizard_open"),
                    UiIcons.Icon.WIZARD, UiButton.Style.SECONDARY, () -> navigate(UiSection.WIZARD)),
                    cw - bw - 6, 7);
            y = BANNER_H + 8;
        }
        boolean wide = layout.twoColumns();
        if (wide) {
            int colW = (cw - 8) / 2;
            int rightX = colW + 8;
            engineX = 0;
            engineY = y;
            engineW = colW;
            controlX = 0;
            controlY = engineY + ENGINE_H + 8;
            controlW = colW;
            queueX = rightX;
            queueY = y;
            queueW = colW;
            quickX = rightX;
            quickY = queueY + QUEUE_H + 8;
            quickW = colW;
            quickH = quickHeight();
        } else {
            engineX = 0;
            engineY = y;
            engineW = cw;
            queueX = 0;
            queueY = engineY + ENGINE_H + 8;
            queueW = cw;
            controlX = 0;
            controlY = queueY + QUEUE_H + 8;
            controlW = cw;
            quickX = 0;
            quickY = controlY + CONTROL_H + 8;
            quickW = cw;
            quickH = quickHeight();
        }
        int total = Math.max(controlY + CONTROL_H, quickY + quickH);
        buildControls();
        buildTiles();
        setContentHeight(total);
    }

    private void buildControls() {
        int tx = controlX + 8;
        int tw = controlW - 16;
        addContent(new UiToggle(0, 0, tw, 26, Component.translatable("chatvoice.overview.speech"),
                Component.translatable("chatvoice.overview.speech_desc"),
                () -> ctx.config.speechEnabled, () -> ctx.controller.toggleSpeech()), tx, controlY + 22);
        addContent(new UiToggle(0, 0, tw, 26, Component.translatable("chatvoice.overview.echo"),
                Component.translatable("chatvoice.overview.echo_desc"),
                () -> ctx.config.speakSelf, () -> {
                    ctx.config.speakSelf = !ctx.config.speakSelf;
                    ctx.config.save();
                }), tx, controlY + 51);
        int bw = (tw - 6) / 2;
        addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.button.test"), UiIcons.Icon.PLAY,
                UiButton.Style.PRIMARY, () -> ctx.controller.playTestPhrase()), tx, controlY + 84);
        addContent(new UiButton(0, 0, tw - bw - 6, 18, Component.translatable("chatvoice.button.stop"),
                UiIcons.Icon.STOP, UiButton.Style.SECONDARY, () -> ctx.controller.stopAll()), tx + bw + 6,
                controlY + 84);
    }

    private void buildTiles() {
        int innerX = quickX + 8;
        int innerW = quickW - 16;
        int tileW = (innerW - TILE_GAP) / 2;
        for (int i = 0; i < QUICK_TILES.length; i++) {
            final UiSection target = QUICK_TILES[i];
            int row = i / 2;
            int col = i % 2;
            addContent(new UiTile(0, 0, tileW, TILE_H, target.label(), target.icon, () -> navigate(target)),
                    innerX + col * (tileW + TILE_GAP), quickY + 21 + row * (TILE_H + TILE_GAP));
        }
        // Volume slider stretched across both tile columns under the tiles.
        addContent(new UiSlider(0, 0, innerW, 18, 0.0D, 200.0D, 1.0D, "%", true,
                () -> Double.valueOf(ctx.config.volume * 100.0D),
                v -> ctx.config.volume = ChatVoiceConfig.clampVolume(v.doubleValue() / 100.0D),
                () -> ctx.config.save()), innerX, quickY + quickSliderY());
    }

    private void drawTitleRow(GuiGraphicsExtractor g, Font font, Component title, int x, int y, int w,
                              Component pillText, int pillColor, int mouseX, int mouseY) {
        int ax = cx(x);
        int ay = cy(y);
        UiDraw.text(g, font, title.getString(), ax + 8, ay + 4, UiTheme.TEXT, w - 16 - 70);
        if (pillText != null) {
            String label = pillText.getString();
            int maxPill = w - 16 - 80;
            int pw = UiStatusPill.width(font, label, true);
            if (pw > maxPill) {
                UiStatusPill.draw(g, font, label, ax + w - 8 - maxPill, ay + 3, pillColor, true, maxPill);
            } else {
                UiStatusPill.draw(g, font, label, ax + w - 8 - pw, ay + 3, pillColor, true);
            }
        }
        g.fill(ax + 8, ay + 16, ax + w - 8, ay + 17, UiTheme.BORDER_SOFT);
    }

    private void drawKeyPillRow(GuiGraphicsExtractor g, Font font, String key, Component pillText, int pillColor,
                                int x, int y, int w) {
        int ax = cx(x);
        int ay = cy(y);
        int pw = UiStatusPill.width(font, pillText.getString(), true);
        int maxPill = w - 16 - 86;
        if (pw > maxPill) {
            pw = maxPill;
        }
        UiDraw.text(g, font, key, ax + 8, ay + 1, UiTheme.TEXT2, w - 16 - pw - 12);
        UiStatusPill.draw(g, font, pillText.getString(), ax + w - 8 - pw, ay - 1, pillColor, true, maxPill);
    }

    private void drawBanner(GuiGraphicsExtractor g, Font font, String bannerText, int mouseX, int mouseY) {
        g.fill(cx(bannerX), cy(bannerY), cx(bannerX + bannerW), cy(bannerY + BANNER_H),
                UiTheme.alpha(UiTheme.WARN, 0x22));
        UiDraw.border(g, cx(bannerX), cy(bannerY), bannerW, BANNER_H, UiTheme.alpha(UiTheme.WARN, 0xAA));
        UiIcons.draw(g, UiIcons.Icon.WARNING, cx(bannerX) + 8, cy(bannerY) + (BANNER_H - UiIcons.SIZE) / 2,
                UiTheme.WARN);
        int bannerMax = bannerW - 22 - 110;
        UiDraw.text(g, font, bannerText, cx(bannerX) + 22, cy(bannerY) + (BANNER_H - font.lineHeight) / 2 + 1,
                UiTheme.WARN, bannerMax);
        if (font.width(bannerText) > bannerMax && mouseX >= cx(bannerX) && mouseX < cx(bannerX + bannerW)
                && mouseY >= cy(bannerY) && mouseY < cy(bannerY + BANNER_H)) {
            g.setTooltipForNextFrame(font, Component.literal(bannerText), mouseX, mouseY);
        }
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null || ctx == null) {
            return;
        }
        if (hasBanner) {
            drawBanner(g, font, Component.translatable("chatvoice.overview.wizard_pending").getString(), mouseX,
                    mouseY);
        }

        // Engine card
        UiCard.draw(g, cx(engineX), cy(engineY), engineW, ENGINE_H);
        String state = ctx.controller.engineStateLabel();
        String stateLabel = Component.translatable("chatvoice.engine.state." + state).getString();
        drawTitleRow(g, font, Component.translatable("chatvoice.overview.card.engine"), engineX, engineY, engineW,
                Component.literal(stateLabel), engineStateColor(state), mouseX, mouseY);
        String dev = ctx.config.effectiveDevice();
        UiKeyValueRow.draw(g, font, Component.translatable("chatvoice.overview.device"), dev, cx(engineX + 8),
                cy(engineY + 23), engineW - 16, mouseX, mouseY);
        boolean modelOk = ctx.config.hasModelPaths();
        drawKeyPillRow(g, font, Component.translatable("chatvoice.overview.model").getString(),
                Component.translatable(modelOk ? "chatvoice.overview.found" : "chatvoice.overview.missing"),
                modelOk ? UiTheme.ACCENT : UiTheme.ERROR, engineX, engineY + 34, engineW);
        boolean hostOk = ctx.config.hasHostPaths();
        drawKeyPillRow(g, font, Component.translatable("chatvoice.overview.host").getString(),
                Component.translatable(hostOk ? "chatvoice.overview.found" : "chatvoice.overview.missing"),
                hostOk ? UiTheme.ACCENT : UiTheme.ERROR, engineX, engineY + 46, engineW);

        // Queue card
        UiCard.draw(g, cx(queueX), cy(queueY), queueW, QUEUE_H);
        drawTitleRow(g, font, Component.translatable("chatvoice.overview.card.queue"), queueX, queueY, queueW, null, 0,
                mouseX, mouseY);
        int innerX = queueX + 8;
        int innerW = queueW - 16;
        int blockW = innerW / 4;
        int waiting = ctx.controller.waitingCount();
        String[] labels = new String[] {
                Component.translatable("chatvoice.overview.waiting").getString(),
                Component.translatable("chatvoice.overview.active").getString(),
                Component.translatable("chatvoice.overview.completed").getString(),
                Component.translatable("chatvoice.overview.dropped").getString()
        };
        String[] values = new String[] {
                String.valueOf(waiting), ctx.controller.activeLabel(), String.valueOf(ctx.controller.completedCount()),
                String.valueOf(ctx.controller.droppedCount())
        };
        int[] colors = new int[] {
                waiting > 0 ? UiTheme.INFO : UiTheme.TEXT, UiTheme.ACCENT, UiTheme.TEXT, UiTheme.TEXT
        };
        for (int i = 0; i < 4; i++) {
            int bx = cx(innerX + i * blockW);
            if (i > 0) {
                g.fill(bx - 2, cy(queueY + 22), bx - 1, cy(queueY + 41), UiTheme.BORDER_SOFT);
            }
            UiDraw.text(g, font, labels[i], bx + 2, cy(queueY + 22), UiTheme.MUTED, blockW - 8);
            UiDraw.text(g, font, values[i], bx + 2, cy(queueY + 32), colors[i], blockW - 8);
        }

        // Speech control card
        UiCard.draw(g, cx(controlX), cy(controlY), controlW, CONTROL_H);
        drawTitleRow(g, font, Component.translatable("chatvoice.overview.card.control"), controlX, controlY, controlW,
                Component.translatable(ctx.config.speechEnabled ? "chatvoice.button.speech_on"
                        : "chatvoice.button.speech_off"),
                ctx.config.speechEnabled ? UiTheme.ACCENT : UiTheme.ERROR, mouseX, mouseY);

        // Quick access card
        UiCard.draw(g, cx(quickX), cy(quickY), quickW, quickH);
        drawTitleRow(g, font, Component.translatable("chatvoice.overview.card.quick"), quickX, quickY, quickW, null,
                0, mouseX, mouseY);
        UiDraw.text(g, font, Component.translatable("chatvoice.players.volume_label").getString(),
                cx(quickX + 8), cy(quickY + quickLabelY()), UiTheme.TEXT2, quickW - 16);
    }
}
