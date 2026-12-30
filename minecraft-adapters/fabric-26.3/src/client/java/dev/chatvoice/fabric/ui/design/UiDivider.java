package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Static 1px horizontal divider. */
public final class UiDivider {
    private UiDivider() {}

    public static void draw(GuiGraphicsExtractor g, int x, int y, int w) {
        UiDraw.divider(g, x, y, w);
    }
}
