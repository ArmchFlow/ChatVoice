package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/**
 * Themed single-line text field: keeps all EditBox input/selection/IME behaviour and replaces the
 * vanilla bordered skin with a dark field, focus accent border and error border. Text is vertically
 * centered, hard-clipped to the field and shows a tooltip with the full value when unfocused and
 * clipped by the field width.
 */
public final class UiTextBox extends EditBox {
    private static final int PAD_X = 4;
    private final Font fontRef;
    private final int vPad;
    private Component hintText;
    private boolean error;

    public UiTextBox(Font font, int boxX, int boxY, int width, int height, Component narration) {
        super(font, boxX + PAD_X, boxY + Math.max(0, (height - 8) / 2), Math.max(8, width - PAD_X * 2),
                Math.max(8, height - Math.max(0, (height - 8) / 2)), narration);
        this.fontRef = font;
        this.vPad = Math.max(0, (height - 8) / 2);
        setBordered(false);
        setTextColor(UiTheme.TEXT);
        setTextColorUneditable(UiTheme.TEXT2);
        setTextShadow(false);
    }

    @Override
    public void setHint(Component hint) {
        this.hintText = hint;
    }

    /** X is the left edge of the visible field box (the inner EditBox is shifted by the padding). */
    @Override
    public void setX(int boxX) {
        super.setX(boxX + PAD_X);
    }

    @Override
    public void setY(int boxY) {
        super.setY(boxY + vPad);
    }

    @Override
    public void setWidth(int width) {
        super.setWidth(Math.max(8, width - PAD_X * 2));
    }

    @Override
    public void setHeight(int height) {
        super.setHeight(Math.max(8, height - vPad));
    }

    @Override
    public void setValue(String value) {
        super.setValue(value);
        if (!isFocused()) {
            moveCursorToStart(false);
        }
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused && getValue() != null && !getValue().isEmpty()) {
            moveCursorToStart(false);
        }
    }

    public UiTextBox setError(boolean error) {
        this.error = error;
        return this;
    }

    public boolean hasError() {
        return error;
    }

    public int boxX() {
        return getX() - PAD_X;
    }

    public int boxY() {
        return getY() - vPad;
    }

    public int boxWidth() {
        return getWidth() + PAD_X * 2;
    }

    public int boxHeight() {
        return getHeight() + vPad;
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        int bx = boxX();
        int by = boxY();
        return mouseX >= bx && mouseX < bx + boxWidth() && mouseY >= by && mouseY < by + boxHeight();
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int bx = boxX();
        int by = boxY();
        int bw = boxWidth();
        int bh = boxHeight();
        boolean hover = active && isMouseOver(mouseX, mouseY);
        g.fill(bx, by, bx + bw, by + bh, UiTheme.FIELD_BG);
        int border;
        if (!active) {
            border = UiTheme.BORDER_SOFT;
        } else if (error) {
            border = UiTheme.ERROR;
        } else if (isFocused()) {
            border = UiTheme.ACCENT;
        } else if (hover) {
            border = UiTheme.BORDER_HI;
        } else {
            border = UiTheme.BORDER;
        }
        UiDraw.border(g, bx, by, bw, bh, border);
        if (hintText != null && fontRef != null && getValue().isEmpty()) {
            g.enableScissor(bx + 1, by + 1, bx + bw - 1, by + bh - 1);
            g.text(fontRef, hintText, getX(), getY(), UiTheme.MUTED, false);
            g.disableScissor();
        }
        g.enableScissor(bx + 1, by + 1, bx + bw - 1, by + bh - 1);
        super.extractWidgetRenderState(g, mouseX, mouseY, partialTick);
        g.disableScissor();
        if (fontRef != null && hover) {
            if (hintText != null && getValue().isEmpty() && fontRef.width(hintText.getString()) > getWidth()) {
                g.setTooltipForNextFrame(fontRef, hintText, mouseX, mouseY);
            } else if (!isFocused() && !getValue().isEmpty()
                    && fontRef.width(getValue()) > getWidth()) {
                g.setTooltipForNextFrame(fontRef, Component.literal(getValue()), mouseX, mouseY);
            }
        }
    }
}
