package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Themed button (primary / secondary / destructive / ghost) replacing vanilla grey buttons. */
public final class UiButton extends AbstractWidget {
    public enum Style { PRIMARY, SECONDARY, DESTRUCTIVE, GHOST }

    private final Runnable action;
    private UiIcons.Icon icon;
    private Style style;
    private boolean pressed;

    public UiButton(int x, int y, int width, int height, Component message, UiIcons.Icon icon, Style style,
                    Runnable action) {
        super(x, y, width, height, message == null ? Component.empty() : message);
        this.icon = icon;
        this.style = style;
        this.action = action;
    }

    public UiButton setStyle(Style style) {
        this.style = style;
        return this;
    }

    public UiButton setIcon(UiIcons.Icon icon) {
        this.icon = icon;
        return this;
    }

    public UiButton setLabel(Component label) {
        setMessage(label == null ? Component.empty() : label);
        return this;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean hover = active && isHovered();
        boolean focused = isFocused();
        boolean down = pressed && hover && active;
        int bg;
        int border;
        int fg;
        if (!active) {
            bg = UiTheme.DISABLED_BG;
            border = UiTheme.BORDER_SOFT;
            fg = UiTheme.DISABLED_TEXT;
        } else {
            switch (style) {
                case PRIMARY:
                    bg = down ? UiTheme.ACCENT_DARK_PRESSED : (hover ? UiTheme.ACCENT_DARK_HOVER : UiTheme.ACCENT_DARK);
                    border = hover || focused ? UiTheme.ACCENT : UiTheme.BORDER_HI;
                    fg = UiTheme.TEXT;
                    break;
                case DESTRUCTIVE:
                    bg = down ? UiTheme.ERROR : (hover ? UiTheme.ERROR_BG_HOVER : UiTheme.ERROR_BG);
                    border = UiTheme.ERROR;
                    fg = down ? UiTheme.BG : 0xFFFFE3E3;
                    break;
                case GHOST:
                    bg = hover ? UiTheme.SURFACE2 : 0x00000000;
                    border = focused ? UiTheme.ACCENT : 0x00000000;
                    fg = hover ? UiTheme.TEXT : UiTheme.TEXT2;
                    break;
                case SECONDARY:
                default:
                    bg = down ? UiTheme.BORDER : (hover ? UiTheme.SURFACE2 : UiTheme.CARD);
                    border = focused ? UiTheme.ACCENT : (hover ? UiTheme.BORDER_HI : UiTheme.BORDER);
                    fg = UiTheme.TEXT;
                    break;
            }
        }
        if (bg != 0) {
            g.fill(x, y, x + w, y + h, bg);
        }
        if (border != 0) {
            UiDraw.border(g, x, y, w, h, border);
        }
        if (active && (style == Style.PRIMARY || style == Style.SECONDARY) && w > 2) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, UiTheme.alpha(UiTheme.TEXT, 0x14));
        }
        if (focused && active) {
            UiDraw.border(g, x, y, w, h, style == Style.GHOST ? UiTheme.ACCENT : UiTheme.ACCENT);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        Font font = mc.font;
        if (font == null) {
            return;
        }
        String label = getMessage() == null ? "" : getMessage().getString();
        int textW = label.isEmpty() ? 0 : font.width(label);
        int iconSize = icon == null ? 0 : UiIcons.SIZE;
        int gap = icon != null && textW > 0 ? 4 : 0;
        int pad = 6;
        int avail = w - pad * 2;
        if (textW + iconSize + gap > avail && textW > 0) {
            iconSize = 0;
            gap = 0;
            textW = Math.min(textW, avail);
            if (font.width(label) > avail) {
                label = font.plainSubstrByWidth(label, Math.max(0, avail));
                textW = font.width(label);
            }
        }
        int total = iconSize + gap + textW;
        int cx = x + (w - total) / 2;
        int dy = down ? 1 : 0;
        int iconColor = style == Style.PRIMARY && active ? UiTheme.ACCENT : fg;
        if (icon != null && iconSize > 0) {
            UiIcons.draw(g, icon, cx, y + (h - UiIcons.SIZE) / 2 + dy, iconColor);
            cx += iconSize + gap;
        }
        if (textW > 0) {
            int ty = y + (h - font.lineHeight) / 2 + 1 + dy;
            g.text(font, label, cx, ty, fg, false);
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (!active) {
            return;
        }
        pressed = false;
        if (action != null) {
            action.run();
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean result = super.mouseClicked(event, doubleClick);
        if (result) {
            pressed = true;
        }
        return result;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        pressed = false;
        return super.mouseReleased(event);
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
