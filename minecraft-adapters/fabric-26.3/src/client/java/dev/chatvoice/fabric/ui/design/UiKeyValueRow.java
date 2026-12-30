package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Key/value row: muted key on the left, value right-aligned; overflow shows a tooltip on hover. */
public final class UiKeyValueRow {
    public static final int HEIGHT = 10;

    private UiKeyValueRow() {}

    public static void draw(GuiGraphicsExtractor g, Font font, String key, String value, int x, int y, int w,
                            int mouseX, int mouseY) {
        String k = key == null ? "" : key;
        String v = value == null ? "" : value;
        int keyMax = Math.max(20, w * 38 / 100);
        String kShown = font.width(k) > keyMax ? font.plainSubstrByWidth(k, keyMax) : k;
        int valMax = Math.max(12, w - font.width(kShown) - 8);
        String vShown = font.width(v) > valMax ? font.plainSubstrByWidth(v, valMax) : v;
        g.text(font, kShown, x, y, UiTheme.TEXT2, false);
        g.text(font, vShown, x + w - font.width(vShown), y, UiTheme.TEXT, false);
        if (mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + HEIGHT
                && (font.width(k) > keyMax || font.width(v) > valMax)) {
            g.setTooltipForNextFrame(font, Component.literal(k + ": " + v), mouseX, mouseY);
        }
    }

    public static void draw(GuiGraphicsExtractor g, Font font, Component key, String value, int x, int y, int w,
                            int mouseX, int mouseY) {
        draw(g, font, key == null ? "" : key.getString(), value, x, y, w, mouseX, mouseY);
    }
}
