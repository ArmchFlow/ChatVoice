package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * Multiline text area in the ChatVoice dark style. Wraps a vanilla {@link MultiLineEditBox}
 * (which cannot be subclassed) and delegates input/IME/selection/scroll to it while drawing the
 * themed field, border, hint and tooltips itself.
 */
public final class UiTextArea extends AbstractWidget {
    private final Font fontRef;
    private final MultiLineEditBox inner;
    private Component hintText;
    private boolean error;

    public UiTextArea(Font font, int x, int y, int width, int height, Component narration) {
        super(x, y, width, height, narration == null ? Component.empty() : narration);
        this.fontRef = font;
        this.inner = MultiLineEditBox.builder()
                .setShowBackground(false)
                .setShowDecorations(true)
                .setTextColor(UiTheme.TEXT)
                .setTextShadow(false)
                .setCursorColor(UiTheme.ACCENT)
                .build(font, width, height, Component.empty());
        syncInner();
    }

    private void syncInner() {
        if (inner == null) {
            return;
        }
        inner.setX(getX());
        inner.setY(getY());
        inner.setWidth(getWidth());
        inner.setHeight(getHeight());
    }

    @Override
    public void setX(int x) {
        super.setX(x);
        syncInner();
    }

    @Override
    public void setY(int y) {
        super.setY(y);
        syncInner();
    }

    @Override
    public void setWidth(int width) {
        super.setWidth(width);
        syncInner();
    }

    @Override
    public void setHeight(int height) {
        super.setHeight(height);
        syncInner();
    }

    public UiTextArea setHint(Component hint) {
        this.hintText = hint;
        return this;
    }

    public UiTextArea setError(boolean error) {
        this.error = error;
        return this;
    }

    public boolean hasError() {
        return error;
    }

    public UiTextArea setMaxLength(int maxLength) {
        inner.setCharacterLimit(maxLength);
        return this;
    }

    public void setValue(String value) {
        inner.setValue(value == null ? "" : value);
    }

    public String getValue() {
        return inner.getValue();
    }

    public void setResponder(Consumer<String> responder) {
        inner.setValueListener(responder);
    }

    public void setEditable(boolean editable) {
        active = editable;
    }

    public boolean isEditable() {
        return active;
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (inner != null) {
            inner.setFocused(focused);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!active || !visible || !isMouseOver(event.x(), event.y())) {
            return false;
        }
        syncInner();
        inner.mouseClicked(event, doubleClick);
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (!active || !visible) {
            return false;
        }
        return inner.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (!active || !visible) {
            return false;
        }
        return inner.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!visible || !isMouseOver(mouseX, mouseY)) {
            return false;
        }
        syncInner();
        return inner.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active || !visible) {
            return false;
        }
        return inner.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (!active || !visible) {
            return false;
        }
        return inner.charTyped(event);
    }

    @Override
    public boolean preeditUpdated(PreeditEvent event) {
        if (!active || !visible) {
            return false;
        }
        return inner.preeditUpdated(event);
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean hover = active && isHovered();
        g.fill(x, y, x + w, y + h, UiTheme.FIELD_BG);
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
        UiDraw.border(g, x, y, w, h, border);
        syncInner();
        if (!active && inner.isFocused()) {
            inner.setFocused(false);
        }
        if (hintText != null && fontRef != null && getValue().isEmpty()) {
            g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
            g.text(fontRef, hintText, x + 4, y + 4, UiTheme.MUTED, false);
            g.disableScissor();
        }
        g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        inner.extractRenderState(g, mouseX, mouseY, partialTick);
        g.disableScissor();
        if (hintText != null && fontRef != null && getValue().isEmpty() && hover
                && fontRef.width(hintText.getString()) > w - 12) {
            g.setTooltipForNextFrame(fontRef, hintText, mouseX, mouseY);
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
