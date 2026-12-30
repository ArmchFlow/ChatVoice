package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Horizontal themed slider (e.g. volume 0..200%): draggable knob, click, arrow keys; the current
 * value is shown on the right. {@code onChange} updates the model (live render via getter),
 * {@code onCommit} persists on mouse release / key step.
 */
public final class UiSlider extends AbstractWidget {
    private static final int LABEL_GAP = 8;

    private final double min;
    private final double max;
    private final double step;
    private final Supplier<Double> getter;
    private final Consumer<Double> onChange;
    private final Runnable onCommit;
    private final String suffix;
    private final boolean integer;

    public UiSlider(int x, int y, int width, int height, double min, double max, double step, String suffix,
                    boolean integer, Supplier<Double> getter, Consumer<Double> onChange, Runnable onCommit) {
        super(x, y, width, height, net.minecraft.network.chat.Component.empty());
        this.min = min;
        this.max = Math.max(min + 0.0001D, max);
        this.step = Math.max(0.0001D, step);
        this.suffix = suffix == null ? "" : suffix;
        this.integer = integer;
        this.getter = getter;
        this.onChange = onChange;
        this.onCommit = onCommit;
    }

    private double current() {
        double v = getter == null || getter.get() == null ? min : getter.get().doubleValue();
        if (Double.isNaN(v)) {
            v = min;
        }
        return Math.max(min, Math.min(max, v));
    }

    private String valueText(Font font, double value) {
        if (integer) {
            return Math.round(value) + suffix;
        }
        return String.format(java.util.Locale.ROOT, "%.1f", value) + suffix;
    }

    private int labelWidth(Font font, double value) {
        return font == null ? 36 : font.width(valueText(font, value));
    }

    private int trackWidth(Font font) {
        int lw = labelWidth(font, max) + LABEL_GAP;
        return Math.max(20, getWidth() - lw);
    }

    private double quantize(double raw) {
        double clamped = Math.max(min, Math.min(max, raw));
        double steps = Math.round((clamped - min) / step);
        double v = min + steps * step;
        return Math.max(min, Math.min(max, v));
    }

    private void apply(double raw, boolean commit) {
        if (!active) {
            return;
        }
        double v = quantize(raw);
        if (Math.abs(v - current()) > 1e-6D && onChange != null) {
            onChange.accept(Double.valueOf(v));
        }
        if (commit && onCommit != null) {
            onCommit.run();
        }
    }

    private void fromMouse(double mouseX) {
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        int tw = trackWidth(font);
        double frac = (mouseX - (getX() + 1.0D)) / Math.max(1.0D, tw - 2.0D);
        frac = Math.max(0.0D, Math.min(1.0D, frac));
        apply(min + (max - min) * frac, false);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!active || !isMouseOver(event.x(), event.y())) {
            return false;
        }
        fromMouse(event.x());
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (!active) {
            return false;
        }
        fromMouse(event.x());
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (!active) {
            return false;
        }
        if (onCommit != null) {
            onCommit.run();
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active) {
            return false;
        }
        if (event.isLeft() || event.isDown()) {
            apply(current() - step, true);
            return true;
        }
        if (event.isRight() || event.isUp()) {
            apply(current() + step, true);
            return true;
        }
        return false;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        double value = current();
        double frac = (value - min) / (max - min);
        int lw = labelWidth(font, value);
        int tw = trackWidth(font);
        int trackH = 6;
        int ty = y + (h - trackH) / 2;
        boolean hover = active && isHovered();
        int trackX = x;
        g.fill(trackX, ty, trackX + tw, ty + trackH, UiTheme.FIELD_BG);
        int border = !active ? UiTheme.BORDER_SOFT : (isFocused() ? UiTheme.ACCENT
                : (hover ? UiTheme.BORDER_HI : UiTheme.BORDER));
        UiDraw.border(g, trackX, ty, tw, trackH, border);
        int fillW = (int) Math.round((tw - 2) * frac);
        if (fillW > 0) {
            g.fill(trackX + 1, ty + 1, trackX + 1 + fillW, ty + trackH - 1,
                    active ? UiTheme.ACCENT : UiTheme.DISABLED_TEXT);
        }
        int knobW = 4;
        int knobH = h - 4;
        int knobX = trackX + 1 + fillW - knobW / 2;
        knobX = Math.max(trackX + 1, Math.min(trackX + tw - 1 - knobW, knobX));
        int knobY = y + 2;
        g.fill(knobX, knobY, knobX + knobW, knobY + knobH, active ? UiTheme.TEXT : UiTheme.DISABLED_TEXT);
        UiDraw.border(g, knobX, knobY, knobW, knobH, UiTheme.BG);
        if (font != null) {
            String text = valueText(font, value);
            int color = !active ? UiTheme.DISABLED_TEXT : (isFocused() || hover ? UiTheme.TEXT : UiTheme.TEXT2);
            g.text(font, text, x + w - font.width(text), y + (h - font.lineHeight) / 2 + 1, color, false);
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
