package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Centered empty-state block: icon, title and wrapped hint. */
public final class UiEmptyState {
    private UiEmptyState() {}

    public static void draw(GuiGraphicsExtractor g, Font font, UiIcons.Icon icon, Component title, Component hint,
                            int x, int y, int w, int h) {
        int lines = hint == null ? 0 : font.split(hint, Math.max(24, w - 16)).size();
        int blockH = (icon == null ? 0 : 20) + (title == null ? 0 : 12) + lines * 9;
        int cy = y + Math.max(0, (h - blockH) / 2);
        if (icon != null) {
            UiIcons.draw(g, icon, x + w / 2 - 8, cy, 2, UiTheme.MUTED);
            cy += 20;
        }
        if (title != null) {
            UiDraw.centered(g, font, title.getString(), x + w / 2, cy, UiTheme.TEXT2, w - 8);
            cy += 12;
        }
        if (hint != null) {
            List<FormattedCharSequence> wrapped = font.split(hint, Math.max(24, w - 16));
            for (FormattedCharSequence line : wrapped) {
                int lw = font.width(line);
                g.text(font, line, x + (w - lw) / 2, cy, UiTheme.MUTED, false);
                cy += 9;
            }
        }
    }
}
