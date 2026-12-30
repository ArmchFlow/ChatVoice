package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Transient "Saved" indicator that fades out a few seconds after markSaved(). */
public final class UiSavedIndicator {
    private static final long TOTAL_MS = 3000L;
    private static final long SOLID_MS = 2200L;
    private long savedAt;

    public void markSaved() {
        savedAt = System.currentTimeMillis();
    }

    public void clear() {
        savedAt = 0L;
    }

    public boolean visible() {
        return savedAt != 0L && System.currentTimeMillis() - savedAt <= TOTAL_MS;
    }

    /** Draws right-aligned to rightX; returns true when it drew something. */
    public boolean draw(GuiGraphicsExtractor g, Font font, int rightX, int y, String text) {
        long dt = System.currentTimeMillis() - savedAt;
        if (savedAt == 0L || dt > TOTAL_MS || text == null || text.isEmpty()) {
            return false;
        }
        float fade = dt <= SOLID_MS ? 1.0F : 1.0F - (dt - SOLID_MS) / (float) (TOTAL_MS - SOLID_MS);
        int alpha = (int) (255.0F * Math.max(0.0F, Math.min(1.0F, fade)));
        int color = UiTheme.alpha(UiTheme.ACCENT, alpha);
        int tw = font.width(text);
        int x = rightX - tw;
        g.text(font, text, x, y, color, false);
        UiIcons.draw(g, UiIcons.Icon.CHECK, x - 11, y + 1, color);
        return true;
    }
}
