package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Quick-access tile: icon + label, used by the Overview grid. */
public final class UiTile extends AbstractWidget {
    private final UiIcons.Icon icon;
    private final Runnable action;

    public UiTile(int x, int y, int width, int height, Component label, UiIcons.Icon icon, Runnable action) {
        super(x, y, width, height, label == null ? Component.empty() : label);
        this.icon = icon;
        this.action = action;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean hover = active && isHovered();
        g.fill(x, y, x + w, y + h, hover ? UiTheme.SURFACE2 : UiTheme.CARD);
        int border = isFocused() ? UiTheme.ACCENT : (hover ? UiTheme.BORDER_HI : UiTheme.BORDER_SOFT);
        UiDraw.border(g, x, y, w, h, border);
        boolean down = hover && isFocused();
        int iconColor = hover ? UiTheme.ACCENT : UiTheme.ACCENT_DARK_HOVER;
        UiIcons.draw(g, icon, x + 8, y + (h - UiIcons.SIZE) / 2, iconColor);
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        if (font != null) {
            int tx = x + 22;
            int maxW = x + w - tx - 6;
            String label = getMessage().getString();
            if (font.width(label) > maxW) {
                label = font.plainSubstrByWidth(label, Math.max(0, maxW));
            }
            int color = hover ? UiTheme.TEXT : UiTheme.TEXT2;
            g.text(font, label, tx, y + (h - font.lineHeight) / 2 + 1 + (down ? 1 : 0), color, false);
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (action != null) {
            action.run();
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active || !event.isSelection()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            playDownSound(mc.getSoundManager());
        }
        if (action != null) {
            action.run();
        }
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
