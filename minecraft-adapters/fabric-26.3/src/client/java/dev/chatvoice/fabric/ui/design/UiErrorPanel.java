package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Error panel: error icon + wrapped message in an error-tinted card. Returns its height. */
public final class UiErrorPanel {
    private UiErrorPanel() {}

    public static int height(Font font, String message, int w) {
        int lines = font.split(Component.literal(message == null ? "" : message), Math.max(24, w - 22)).size();
        return Math.max(18, lines * 10 + 8);
    }

    public static int draw(GuiGraphicsExtractor g, Font font, String message, int x, int y, int w) {
        String text = message == null ? "" : message;
        List<FormattedCharSequence> lines = font.split(Component.literal(text), Math.max(24, w - 22));
        int h = Math.max(18, lines.size() * 10 + 8);
        g.fill(x, y, x + w, y + h, UiTheme.ERROR_BG);
        UiDraw.border(g, x, y, w, h, UiTheme.alpha(UiTheme.ERROR, 0x99));
        int ty = y + (h - lines.size() * 10) / 2 + 1;
        UiIcons.draw(g, UiIcons.Icon.ERROR, x + 7, y + (h - UiIcons.SIZE) / 2, UiTheme.ERROR);
        for (FormattedCharSequence line : lines) {
            g.text(font, line, x + 20, ty, UiTheme.ERROR, false);
            ty += 10;
        }
        return h;
    }

    public static int draw(GuiGraphicsExtractor g, Font font, Component message, int x, int y, int w) {
        return draw(g, font, message == null ? "" : message.getString(), x, y, w);
    }
}
