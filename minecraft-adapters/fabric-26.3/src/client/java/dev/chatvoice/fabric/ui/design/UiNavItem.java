package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Sidebar navigation item: icon + label with selected accent bar and hover state. */
public final class UiNavItem extends AbstractWidget {
    private final UiIcons.Icon icon;
    private final boolean selected;
    private final Runnable action;

    public UiNavItem(int x, int y, int width, int height, Component label, UiIcons.Icon icon, boolean selected,
                     Runnable action) {
        super(x, y, width, height, label == null ? Component.empty() : label);
        this.icon = icon;
        this.selected = selected;
        this.action = action;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean hover = isHovered();
        if (selected) {
            g.fill(x, y, x + w, y + h, UiTheme.alpha(UiTheme.ACCENT, 0x26));
            g.fill(x, y, x + 2, y + h, UiTheme.ACCENT);
        } else if (hover) {
            g.fill(x, y, x + w, y + h, UiTheme.SURFACE2);
        }
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        int iconColor = selected ? UiTheme.ACCENT : (hover ? UiTheme.TEXT : UiTheme.TEXT2);
        int textColor = selected ? UiTheme.TEXT : (hover ? UiTheme.TEXT : UiTheme.TEXT2);
        int iconX = x + 6;
        int iconY = y + (h - UiIcons.SIZE) / 2;
        UiIcons.draw(g, icon, iconX, iconY, iconColor);
        if (font != null) {
            int tx = iconX + UiIcons.SIZE + 4;
            int maxW = x + w - tx - 3;
            String label = getMessage().getString();
            if (font.width(label) > maxW) {
                label = font.plainSubstrByWidth(label, Math.max(0, maxW));
            }
            g.text(font, label, tx, y + (h - font.lineHeight) / 2 + 1, textColor, false);
        }
        if (isFocused()) {
            UiDraw.border(g, x, y, w, h, UiTheme.ACCENT);
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (action != null) {
            action.run();
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
