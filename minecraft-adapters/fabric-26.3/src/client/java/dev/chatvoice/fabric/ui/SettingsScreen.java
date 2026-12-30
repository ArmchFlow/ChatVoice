package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiDropdown;
import dev.chatvoice.fabric.ui.design.UiSavedIndicator;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Advanced global ChatVoice settings: speech, own chat, notifications, language, volume slider, queue. */
public final class SettingsScreen extends BaseChatVoiceScreen {
    private static final String[] LANGUAGES = new String[] {
            "russian", "english", "auto", "german", "french", "spanish", "italian",
            "portuguese", "japanese", "korean", "chinese"
    };
    private static final int[] QUEUES = new int[] {5, 10, 15, 25};
    private static final int HEADER_H = 14;
    private static final int CARD1_H = 138;
    private static final int CARD2_H = 86;

    private final UiSavedIndicator saved = new UiSavedIndicator();
    private UiToggle accentToggle;
    private int card1X;
    private int card1Y;
    private int card1W;
    private int card2X;
    private int card2Y;
    private int card2W;

    public SettingsScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.SETTINGS, Component.translatable("chatvoice.settings.title"));
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private int languageIndex() {
        String cur = ctx.config.language == null ? "" : ctx.config.language.trim();
        for (int i = 0; i < LANGUAGES.length; i++) {
            if (LANGUAGES[i].equals(cur)) {
                return i;
            }
        }
        return 2;
    }

    private static int nearestIndex(int[] values, int value) {
        int best = 0;
        int diff = Integer.MAX_VALUE;
        for (int i = 0; i < values.length; i++) {
            int d = Math.abs(values[i] - value);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        return best;
    }

    @Override
    protected void buildLayout() {
        int cw = contentW();
        boolean wide = layout.twoColumns();
        int colW = (cw - 8) / 2;
        if (wide) {
            card1X = 0;
            card1Y = HEADER_H;
            card1W = colW;
            card2X = colW + 8;
            card2Y = HEADER_H;
            card2W = colW;
            setContentHeight(HEADER_H + Math.max(CARD1_H, CARD2_H) + 4);
        } else {
            card1X = 0;
            card1Y = HEADER_H;
            card1W = cw;
            card2X = 0;
            card2Y = card1Y + CARD1_H + 8;
            card2W = cw;
            setContentHeight(card2Y + CARD2_H + 4);
        }

        int x1 = card1X + 8;
        int w1 = card1W - 16;
        addContent(new UiToggle(0, 0, w1, 26, Component.translatable("chatvoice.overview.speech"),
                Component.translatable("chatvoice.overview.speech_desc"),
                () -> ctx.config.speechEnabled, () -> {
                    ctx.config.speechEnabled = !ctx.config.speechEnabled;
                    ctx.config.save();
                    saved.markSaved();
                }), x1, card1Y + 22);
        addContent(new UiToggle(0, 0, w1, 26, Component.translatable("chatvoice.overview.echo"),
                Component.translatable("chatvoice.overview.echo_desc"),
                () -> ctx.config.speakSelf, () -> {
                    ctx.config.speakSelf = !ctx.config.speakSelf;
                    ctx.config.save();
                    saved.markSaved();
                }), x1, card1Y + 50);
        addContent(new UiToggle(0, 0, w1, 26, Component.translatable("chatvoice.settings.notifications"),
                Component.translatable("chatvoice.settings.notifications_desc"),
                () -> ctx.config.notifications, () -> {
                    ctx.config.notifications = !ctx.config.notifications;
                    ctx.config.save();
                    saved.markSaved();
                }), x1, card1Y + 78);
        accentToggle = addContent(new UiToggle(0, 0, w1, 26, Component.translatable("chatvoice.settings.accent_toggle"),
                Component.translatable("chatvoice.settings.accent_desc"),
                () -> ctx.config.accentEnabled, () -> {
                    ctx.config.accentEnabled = !ctx.config.accentEnabled;
                    ctx.config.save();
                    saved.markSaved();
                    ctx.controller.applyDeviceChange();
                }), x1, card1Y + 106);
        syncAccentToggle();

        int x2 = card2X + 8;
        int w2 = card2W - 16;
        List<UiDropdown.Option<String>> langOpts = new ArrayList<UiDropdown.Option<String>>();
        for (String lang : LANGUAGES) {
            langOpts.add(new UiDropdown.Option<String>(lang, Component.translatable("chatvoice.lang." + lang)));
        }
        addContent(new UiDropdown<String>(0, 0, w2, 18, langOpts, () -> LANGUAGES[languageIndex()], v -> {
            ctx.config.language = v;
            ctx.config.save();
            saved.markSaved();
        }), x2, card2Y + 30);
        List<UiSegmented.Option<Integer>> queueOpts = new ArrayList<UiSegmented.Option<Integer>>();
        for (int q : QUEUES) {
            queueOpts.add(new UiSegmented.Option<Integer>(Integer.valueOf(q), String.valueOf(q)));
        }
        addContent(new UiSegmented<Integer>(0, 0, w2, 18, queueOpts,
                () -> Integer.valueOf(QUEUES[nearestIndex(QUEUES, ctx.config.maxQueue)]), v -> {
                    ctx.config.maxQueue = v.intValue();
                    ctx.config.save();
                    saved.markSaved();
                }), x2, card2Y + 62);
    }

    private void syncAccentToggle() {
        if (accentToggle != null) {
            accentToggle.active = ctx.modelManager != null && ctx.modelManager.accentInstalled();
        }
    }

    @Override
    protected void onTick() {
        syncAccentToggle();
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        int cw = contentW();
        String savedText = tr("chatvoice.common.saved");
        int savedReserve = saved.visible() ? 76 : 0;
        UiDraw.text(g, font, tr("chatvoice.settings.hint"), cx(0), cy(0), UiTheme.TEXT2, cw - savedReserve);
        saved.draw(g, font, cx(cw), cy(0), savedText);

        int x1 = cx(card1X);
        int y1 = cy(card1Y);
        UiCard.draw(g, x1, y1, card1W, CARD1_H);
        UiDraw.text(g, font, tr("chatvoice.settings.card.behavior"), x1 + 8, y1 + 4, UiTheme.TEXT, card1W - 16);
        g.fill(x1 + 8, y1 + 16, x1 + card1W - 8, y1 + 17, UiTheme.BORDER_SOFT);

        int x2 = cx(card2X);
        int y2 = cy(card2Y);
        UiCard.draw(g, x2, y2, card2W, CARD2_H);
        UiDraw.text(g, font, tr("chatvoice.settings.card.speech"), x2 + 8, y2 + 4, UiTheme.TEXT, card2W - 16);
        g.fill(x2 + 8, y2 + 16, x2 + card2W - 8, y2 + 17, UiTheme.BORDER_SOFT);
        UiDraw.text(g, font, tr("chatvoice.settings.language_label"), x2 + 8, y2 + 20, UiTheme.TEXT2, card2W - 16);
        UiDraw.text(g, font, tr("chatvoice.settings.queue_label"), x2 + 8, y2 + 52, UiTheme.TEXT2, card2W - 16);
    }
}
