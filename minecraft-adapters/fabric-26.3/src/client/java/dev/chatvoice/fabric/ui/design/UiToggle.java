package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** Toggle row: label (+ optional description) on the left, compact switch on the right. */
public final class UiToggle extends AbstractWidget {
    private final Component label;
    private final Component description;
    private final BooleanSupplier getter;
    private final Runnable onToggle;

    public UiToggle(int x, int y, int width, int height, Component label, Component description,
                    BooleanSupplier getter, Runnable onToggle) {
        super(x, y, width, height, label == null ? Component.empty() : label);
        this.label = label == null ? Component.empty() : label;
        this.description = description;
        this.getter = getter;
        this.onToggle = onToggle;
    }

    private boolean value() {
        return getter != null && getter.getAsBoolean();
    }

    private void toggle() {
        if (onToggle != null) {
            onToggle.run();
        }
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean on = value();
        boolean hover = active && isHovered();
        g.fill(x, y, x + w, y + h, hover ? UiTheme.SURFACE2 : UiTheme.CARD);
        UiDraw.border(g, x, y, w, h, isFocused() ? UiTheme.ACCENT : (hover ? UiTheme.BORDER_HI : UiTheme.BORDER_SOFT));
        int sw = 22;
        int sh = 10;
        int sx = x + w - sw - 6;
        int sy = y + (h - sh) / 2;
        int track = on ? UiTheme.ACCENT_DARK : UiTheme.FIELD_BG;
        int trackBorder = on ? UiTheme.ACCENT : UiTheme.BORDER;
        UiDraw.box(g, sx, sy, sw, sh, track, trackBorder);
        int knobX = on ? sx + sw - 8 : sx + 2;
        int knobColor = !active ? UiTheme.DISABLED_TEXT : (on ? UiTheme.ACCENT : UiTheme.TEXT2);
        g.fill(knobX, sy + 2, knobX + 6, sy + sh - 2, knobColor);
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        if (font != null) {
            int textColor = !active ? UiTheme.DISABLED_TEXT : UiTheme.TEXT;
            int maxW = sx - x - 10;
            int labelY = description == null || description.getString().isEmpty()
                    ? y + (h - font.lineHeight) / 2 + 1 : y + 4;
            UiDraw.text(g, font, label.getString(), x + 6, labelY, textColor, maxW);
            if (description != null && !description.getString().isEmpty()) {
                UiDraw.text(g, font, description.getString(), x + 6, y + 14, UiTheme.TEXT2, maxW);
            }
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (!active) {
            return;
        }
        toggle();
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
        toggle();
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
