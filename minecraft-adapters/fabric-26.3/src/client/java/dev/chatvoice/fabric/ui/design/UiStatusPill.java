package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Small status pill with optional leading dot (engine state, model state, online markers). */
public final class UiStatusPill {
    public static final int HEIGHT = 12;

    private UiStatusPill() {}

    public static int width(Font font, String label, boolean dot) {
        return 5 + (dot ? 6 : 0) + (label == null ? 0 : font.width(label)) + 5;
    }

    /** Draws the pill at (x, y) and returns its width. */
    public static int draw(GuiGraphicsExtractor g, Font font, String label, int x, int y, int color, boolean dot,
                           int maxWidth) {
        String text = label == null ? "" : label;
        int avail = maxWidth > 0 ? maxWidth : Integer.MAX_VALUE;
        int textMax = avail - 10 - (dot ? 6 : 0);
        if (textMax < 0) {
            textMax = 0;
        }
        if (font.width(text) > textMax) {
            text = font.plainSubstrByWidth(text, textMax);
        }
        int w = 5 + (dot ? 6 : 0) + font.width(text) + 5;
        int bg = UiTheme.alpha(color, 0x24);
        int border = UiTheme.alpha(color, 0x80);
        g.fill(x, y, x + w, y + HEIGHT, bg);
        UiDraw.border(g, x, y, w, HEIGHT, border);
        if (dot) {
            g.fill(x + 5, y + 4, x + 9, y + 8, color);
        }
        g.text(font, text, x + 5 + (dot ? 6 : 0), y + (HEIGHT - font.lineHeight) / 2 + 1, color, false);
        return w;
    }

    public static int draw(GuiGraphicsExtractor g, Font font, String label, int x, int y, int color, boolean dot) {
        return draw(g, font, label, x, y, color, dot, 0);
    }
}
