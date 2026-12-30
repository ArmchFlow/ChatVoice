package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Static progress bar used for SHA verification and model downloads. */
public final class UiProgressBar {
    private UiProgressBar() {}

    public static void draw(GuiGraphicsExtractor g, int x, int y, int w, int h, double fraction, int color) {
        double f = Math.max(0.0D, Math.min(1.0D, fraction));
        g.fill(x, y, x + w, y + h, UiTheme.FIELD_BG);
        UiDraw.border(g, x, y, w, h, UiTheme.BORDER_SOFT);
        int fillW = (int) Math.round((w - 2) * f);
        if (fillW > 0 && h > 2) {
            g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, color);
            if (h >= 5) {
                g.fill(x + 1, y + 1, x + 1 + fillW, y + 2, UiTheme.alpha(UiTheme.TEXT, 0x30));
            }
        }
    }
}
