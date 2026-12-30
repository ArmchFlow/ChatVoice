package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Static card surface + section header helpers. */
public final class UiCard {
    public static final int PAD = 8;
    public static final int HEADER_H = 13;

    private UiCard() {}

    public static void draw(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        UiDraw.card(g, x, y, w, h);
    }

    public static void draw(GuiGraphicsExtractor g, int x, int y, int w, int h, int borderColor) {
        UiDraw.card(g, x, y, w, h, borderColor);
    }

    /** Draws an uppercase-looking small section title with a divider underneath. */
    public static void header(GuiGraphicsExtractor g, Font font, Component title, int x, int y, int w) {
        UiDraw.text(g, font, title.getString().toUpperCase(java.util.Locale.ROOT), x, y, UiTheme.TEXT2, w - 4);
        g.fill(x, y + 10, x + w, y + 11, UiTheme.BORDER_SOFT);
    }

    public static void header(GuiGraphicsExtractor g, Font font, String title, int x, int y, int w) {
        header(g, font, Component.literal(title), x, y, w);
    }
}
