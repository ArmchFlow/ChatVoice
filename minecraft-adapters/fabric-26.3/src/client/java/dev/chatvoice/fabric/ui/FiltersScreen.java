package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.speech.ChatTextFilter;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiListWidget;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Chat filters: min/max message length and blocked words (hidden by default, streamer-safe). */
public final class FiltersScreen extends BaseChatVoiceScreen {
    private static final int[] MIN_VALUES = new int[] {1, 2, 3, 5, 8, 12};
    private static final int[] MAX_VALUES = new int[] {100, 200, 300, 500, 1000, 2000};
    private static final int CARD1_H = 86;
    private static final int LIST_H = 66;
    private static final int ROW_H = 16;
    private static final int HIDE_BTN_W = 112;

    private String selectedWord = "";
    private boolean wordsHidden = true;
    private String wordText = "";
    private UiTextBox wordBox;
    private UiButton addButton;
    private UiButton removeButton;
    private int card1X;
    private int card1Y;
    private int card1W;
    private int card2X;
    private int card2Y;
    private int card2W;
    private int card2H;
    private int hintRel;

    public FiltersScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.FILTERS, Component.translatable("chatvoice.filters.title"));
        ctx.config.blockedWords = ChatTextFilter.normalizeBlockedWords(ctx.config.blockedWords);
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private int wrappedHeight(Font font, String text, int maxW) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(2, font.split(Component.literal(text), Math.max(16, maxW)).size()) * 10;
    }

    private int card2Height(Font font, int innerW) {
        int hintH = wrappedHeight(font, tr("chatvoice.filters.hint2"), innerW);
        hintRel = wordsHidden ? 56 : 136;
        return hintRel + Math.max(hintH, 10) + 6;
    }

    @Override
    protected void buildLayout() {
        ctx.config.blockedWords = ChatTextFilter.normalizeBlockedWords(ctx.config.blockedWords);
        if (ctx.config.blockedWords.isEmpty()) {
            selectedWord = "";
        } else if (!ctx.config.blockedWords.contains(selectedWord)) {
            selectedWord = ctx.config.blockedWords.get(0);
        }
        Font font = this.font;
        int cw = contentW();
        boolean wide = layout.twoColumns();
        int colW = (cw - 8) / 2;
        int w1 = wide ? colW : cw;
        int w2 = wide ? colW : cw;
        int h2 = card2Height(font, w2 - 16);
        if (wide) {
            card1X = 0;
            card1Y = 0;
            card1W = w1;
            card2X = colW + 8;
            card2Y = 0;
            card2W = w2;
            card2H = h2;
            setContentHeight(Math.max(CARD1_H, h2) + 4);
        } else {
            card1X = 0;
            card1Y = 0;
            card1W = w1;
            card2X = 0;
            card2Y = CARD1_H + 8;
            card2W = w2;
            card2H = h2;
            setContentHeight(card2Y + h2 + 4);
        }
        int inner1 = card1W - 16;
        List<UiSegmented.Option<Integer>> minOpts = new ArrayList<UiSegmented.Option<Integer>>();
        for (int v : MIN_VALUES) {
            minOpts.add(new UiSegmented.Option<Integer>(Integer.valueOf(v), String.valueOf(v)));
        }
        addContent(new UiSegmented<Integer>(0, 0, inner1, 18, minOpts,
                () -> Integer.valueOf(ctx.config.minChars),
                v -> {
                    ctx.config.minChars = v.intValue();
                    if (ctx.config.maxChars < ctx.config.minChars) {
                        ctx.config.maxChars = ctx.config.minChars;
                    }
                    ctx.config.save();
                }), card1X + 8, card1Y + 30);
        List<UiSegmented.Option<Integer>> maxOpts = new ArrayList<UiSegmented.Option<Integer>>();
        for (int v : MAX_VALUES) {
            maxOpts.add(new UiSegmented.Option<Integer>(Integer.valueOf(v), String.valueOf(v)));
        }
        addContent(new UiSegmented<Integer>(0, 0, inner1, 18, maxOpts,
                () -> Integer.valueOf(ctx.config.maxChars),
                v -> {
                    ctx.config.maxChars = v.intValue();
                    if (ctx.config.maxChars < ctx.config.minChars) {
                        ctx.config.minChars = ctx.config.maxChars;
                    }
                    ctx.config.save();
                }), card1X + 8, card1Y + 62);

        int inner2 = card2W - 16;
        addContent(new UiButton(0, 0, HIDE_BTN_W, 16,
                Component.translatable(wordsHidden ? "chatvoice.filters.show_words"
                        : "chatvoice.filters.hide_words"),
                wordsHidden ? UiIcons.Icon.EYE : UiIcons.Icon.EYE_OFF, UiButton.Style.SECONDARY, () -> {
                    wordsHidden = !wordsHidden;
                    rebuildWidgets();
                }), card2X + 8 + inner2 - HIDE_BTN_W, card2Y + 2);
        wordBox = null;
        addButton = null;
        removeButton = null;
        if (!wordsHidden) {
            UiListWidget<String> wordList = new UiListWidget<String>(0, 0, inner2, LIST_H, ROW_H,
                    () -> ctx.config.blockedWords, w -> w.equals(selectedWord), w -> {
                        selectedWord = w;
                        rebuildWidgets();
                    }, this::renderWordRow, Component.translatable("chatvoice.filters.none"));
            addContent(wordList, card2X + 8, card2Y + 22);
            int si = ctx.config.blockedWords.indexOf(selectedWord);
            if (si >= 0) {
                wordList.ensureVisible(si);
            }
            wordBox = new UiTextBox(font, 0, 0, inner2 - 94, 18, Component.translatable("chatvoice.filters.word"));
            wordBox.setMaxLength(ChatTextFilter.MAX_WORD_LENGTH);
            wordBox.setHint(Component.translatable("chatvoice.filters.word_hint"));
            wordBox.setValue(wordText);
            wordBox.setResponder(v -> wordText = v);
            addContent(wordBox, card2X + 8, card2Y + 92);
            addButton = addContent(new UiButton(0, 0, 88, 18, Component.translatable("chatvoice.filters.add"),
                    UiIcons.Icon.PLUS, UiButton.Style.PRIMARY, this::addWord), card2X + 8 + inner2 - 88,
                    card2Y + 92);
            addButton.active = false;
            removeButton = addContent(new UiButton(0, 0, inner2, 18,
                    Component.translatable("chatvoice.filters.remove"), UiIcons.Icon.TRASH,
                    UiButton.Style.DESTRUCTIVE, this::removeWord), card2X + 8, card2Y + 114);
            removeButton.active = !ctx.config.blockedWords.isEmpty();
        }
    }

    private void addWord() {
        if (wordBox == null) {
            return;
        }
        String w = wordBox.getValue().trim();
        if (w.isEmpty()) {
            return;
        }
        List<String> list = new ArrayList<String>(ctx.config.blockedWords);
        list.add(w);
        ctx.config.blockedWords = ChatTextFilter.normalizeBlockedWords(list);
        for (String s : ctx.config.blockedWords) {
            if (s.equalsIgnoreCase(w)) {
                selectedWord = s;
                break;
            }
        }
        wordText = "";
        ctx.config.save();
        rebuildWidgets();
    }

    private void removeWord() {
        List<String> list = new ArrayList<String>(ctx.config.blockedWords);
        int idx = list.indexOf(selectedWord);
        if (idx < 0) {
            return;
        }
        list.remove(idx);
        ctx.config.blockedWords = ChatTextFilter.normalizeBlockedWords(list);
        if (ctx.config.blockedWords.isEmpty()) {
            selectedWord = "";
        } else {
            selectedWord = ctx.config.blockedWords.get(Math.min(idx, ctx.config.blockedWords.size() - 1));
        }
        ctx.config.save();
        rebuildWidgets();
    }

    @Override
    protected void onTick() {
        if (addButton != null) {
            addButton.active = wordBox != null && !wordBox.getValue().trim().isEmpty();
        }
        if (removeButton != null) {
            removeButton.active = !ctx.config.blockedWords.isEmpty();
        }
    }

    private void renderWordRow(GuiGraphicsExtractor g, Font font, String word, int x, int y, int w, int rowH,
                               boolean selected, boolean hovered) {
        int idx = ctx.config.blockedWords.indexOf(word);
        String num = (idx + 1) + ".";
        g.text(font, num, x, y + (rowH - font.lineHeight) / 2 + 1, selected ? UiTheme.INFO : UiTheme.MUTED, false);
        UiDraw.text(g, font, word, x + 16, y + (rowH - font.lineHeight) / 2 + 1,
                selected ? UiTheme.TEXT : UiTheme.TEXT2, w - 18);
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        // Card 1: message length
        int x1 = cx(card1X);
        int y1 = cy(card1Y);
        UiCard.draw(g, x1, y1, card1W, CARD1_H);
        UiDraw.text(g, font, tr("chatvoice.filters.card.length"), x1 + 8, y1 + 4, UiTheme.TEXT, card1W - 16);
        g.fill(x1 + 8, y1 + 16, x1 + card1W - 8, y1 + 17, UiTheme.BORDER_SOFT);
        UiDraw.text(g, font, tr("chatvoice.filters.min_label"), x1 + 8, y1 + 20, UiTheme.TEXT2, card1W - 16);
        UiDraw.text(g, font, tr("chatvoice.filters.max_label"), x1 + 8, y1 + 52, UiTheme.TEXT2, card1W - 16);

        // Card 2: blocked words (hidden by default; the button reveals/ hides the list)
        int x2 = cx(card2X);
        int y2 = cy(card2Y);
        UiCard.draw(g, x2, y2, card2W, card2H);
        int count = ctx.config.blockedWords.size();
        int pillW = 0;
        if (!wordsHidden && count > 0) {
            int idx = ctx.config.blockedWords.indexOf(selectedWord);
            String counter = (idx < 0 ? 0 : idx + 1) + "/" + count;
            pillW = UiStatusPill.draw(g, font, counter,
                    x2 + card2W - 8 - HIDE_BTN_W - 4 - UiStatusPill.width(font, counter, false), y2 + 4, UiTheme.INFO,
                    false, 52);
        }
        UiDraw.text(g, font, tr("chatvoice.filters.card.words"), x2 + 8, y2 + 4, UiTheme.TEXT,
                card2W - 16 - HIDE_BTN_W - 8 - (pillW > 0 ? pillW + 4 : 0));
        g.fill(x2 + 8, y2 + 20, x2 + card2W - 8, y2 + 21, UiTheme.BORDER_SOFT);
        int inner2 = card2W - 16;
        if (wordsHidden) {
            g.fill(x2 + 8, y2 + 22, x2 + 8 + inner2, y2 + 52, UiTheme.FIELD_BG);
            UiDraw.border(g, x2 + 8, y2 + 22, inner2, 30, UiTheme.BORDER_SOFT);
            UiDraw.centered(g, font, tr("chatvoice.filters.words_hidden"), x2 + 8 + inner2 / 2, y2 + 22 + 10,
                    UiTheme.MUTED, inner2 - 8);
        }
        String hint = tr("chatvoice.filters.hint2");
        int hy = y2 + hintRel;
        int hh = UiDraw.wrapped(g, font, hint, x2 + 8, hy, UiTheme.MUTED, inner2, 2, true);
        if (UiDraw.clipped(font, hint, inner2, 2) && mouseX >= x2 + 8 && mouseX < x2 + 8 + inner2 && mouseY >= hy
                && mouseY < hy + Math.max(hh, 10)) {
            g.setTooltipForNextFrame(font, Component.literal(hint), mouseX, mouseY);
        }
    }
}
