package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Low-level drawing helpers shared by the ChatVoice design system. */
public final class UiDraw {
    private UiDraw() {}

    /** 1px rectangle border inside the given bounds. */
    public static void border(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y + 1, x + 1, y + h - 1, color);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    /** Filled rectangle with a 1px border. */
    public static void box(GuiGraphicsExtractor g, int x, int y, int w, int h, int bg, int borderColor) {
        g.fill(x, y, x + w, y + h, bg);
        border(g, x, y, w, h, borderColor);
    }

    /** Card: CARD fill, soft border and a 1px top highlight. */
    public static void card(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        box(g, x, y, w, h, UiTheme.CARD, UiTheme.BORDER_SOFT);
        if (w > 2) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, UiTheme.alpha(UiTheme.TEXT, 0x0E));
        }
    }

    public static void card(GuiGraphicsExtractor g, int x, int y, int w, int h, int borderColor) {
        box(g, x, y, w, h, UiTheme.CARD, borderColor);
    }

    public static void divider(GuiGraphicsExtractor g, int x, int y, int w) {
        g.fill(x, y, x + w, y + 1, UiTheme.BORDER_SOFT);
    }

    /** Draws a single-line string clipped to maxWidth (never overflows the container). */
    public static void text(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color, int maxWidth) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String clipped = maxWidth > 0 && font.width(text) > maxWidth
                ? font.plainSubstrByWidth(text, maxWidth) : text;
        g.text(font, clipped, x, y, color, false);
    }

    public static void text(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, int maxWidth) {
        if (text == null) {
            return;
        }
        text(g, font, text.getString(), x, y, color, maxWidth);
    }

    public static void textRight(GuiGraphicsExtractor g, Font font, String text, int rightX, int y, int color,
                                 int maxWidth) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String clipped = maxWidth > 0 && font.width(text) > maxWidth
                ? font.plainSubstrByWidth(text, maxWidth) : text;
        g.text(font, clipped, rightX - font.width(clipped), y, color, false);
    }

    /** Wraps text to maxWidth and draws it; returns the total height used. */
    public static int wrapped(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color, int maxWidth,
                              int maxLines) {
        return wrapped(g, font, text, x, y, color, maxWidth, maxLines, false);
    }

    /** True when the text does not fit into maxLines at maxWidth. */
    public static boolean clipped(Font font, String text, int maxWidth, int maxLines) {
        if (font == null || text == null || text.isEmpty() || maxLines <= 0) {
            return false;
        }
        return font.split(Component.literal(text), Math.max(8, maxWidth)).size() > maxLines;
    }

    public static int wrapped(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color, int maxWidth,
                              int maxLines, boolean ellipsis) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        List<FormattedCharSequence> lines = font.split(Component.literal(text), Math.max(8, maxWidth));
        int drawCount = maxLines > 0 ? Math.min(maxLines, lines.size()) : lines.size();
        for (int i = 0; i < drawCount; i++) {
            FormattedCharSequence line = lines.get(i);
            int ly = y + i * 10;
            boolean lastClipped = ellipsis && maxLines > 0 && lines.size() > maxLines && i == drawCount - 1;
            if (lastClipped) {
                int ew = font.width("\u2026");
                int clipW = Math.max(0, maxWidth - ew);
                if (clipW > 0) {
                    g.enableScissor(x, ly, x + clipW, ly + 10);
                    g.text(font, line, x, ly, color, false);
                    g.disableScissor();
                }
                g.text(font, "\u2026", x + clipW, ly, color, false);
            } else if (font.width(line) > maxWidth) {
                g.enableScissor(x, ly, x + maxWidth, ly + 10);
                g.text(font, line, x, ly, color, false);
                g.disableScissor();
            } else {
                g.text(font, line, x, ly, color, false);
            }
        }
        return drawCount * 10;
    }

    public static int wrappedHeight(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return font.split(Component.literal(text), Math.max(8, maxWidth)).size() * 10;
    }

    public static void centered(GuiGraphicsExtractor g, Font font, String text, int cx, int y, int color,
                                int maxWidth) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String clipped = maxWidth > 0 && font.width(text) > maxWidth
                ? font.plainSubstrByWidth(text, maxWidth) : text;
        g.text(font, clipped, cx - font.width(clipped) / 2, y, color, false);
    }

    /** Small rounded "chip" (returned width includes padding). */
    public static int chip(GuiGraphicsExtractor g, Font font, String label, int x, int y, int fg, int bg,
                           int borderColor, int maxWidth) {
        String text = label == null ? "" : label;
        if (maxWidth > 0 && font.width(text) > maxWidth - 6) {
            text = font.plainSubstrByWidth(text, Math.max(0, maxWidth - 6));
        }
        int w = font.width(text) + 6;
        boxFill(g, x, y, w, 11, bg, borderColor);
        g.text(font, text, x + 3, y + 2, fg, false);
        return w;
    }

    private static void boxFill(GuiGraphicsExtractor g, int x, int y, int w, int h, int bg, int border) {
        if (bg != 0) {
            g.fill(x, y, x + w, y + h, bg);
        }
        if (border != 0) {
            border(g, x, y, w, h, border);
        }
    }
}
