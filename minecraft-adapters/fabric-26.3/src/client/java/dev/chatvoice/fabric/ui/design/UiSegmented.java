package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Mutually exclusive segmented control (device, queue, min/max message length).
 * Contract: {@code getter} returns the current option VALUE (not its index) and
 * {@code onSelect} receives the selected option VALUE; selection is matched with
 * {@link Objects#equals(Object, Object)} against {@link Option#value}.
 */
public final class UiSegmented<T> extends AbstractWidget {
    public static final class Option<T> {
        public final T value;
        private final Supplier<Component> label;

        public Option(T value, Supplier<Component> label) {
            this.value = value;
            this.label = label;
        }

        public Option(T value, Component label) {
            this(value, () -> label);
        }

        public Option(T value, String label) {
            this(value, Component.literal(label));
        }

        public Component label() {
            return label == null ? Component.empty() : label.get();
        }
    }

    private final List<Option<T>> options;
    private final Supplier<T> getter;
    private final Consumer<T> onSelect;

    public UiSegmented(int x, int y, int width, int height, List<Option<T>> options, Supplier<T> getter,
                       Consumer<T> onSelect) {
        super(x, y, width, height, Component.empty());
        this.options = options;
        this.getter = getter;
        this.onSelect = onSelect;
    }

    private T current() {
        return getter == null ? null : getter.get();
    }

    private int segmentAt(double mouseX) {
        int n = options.size();
        if (n <= 0 || mouseX < getX() || mouseX >= getX() + getWidth()) {
            return -1;
        }
        int rel = (int) (mouseX - getX());
        return Math.min(n - 1, rel * n / getWidth());
    }

    private int segmentX(int i) {
        int n = options.size();
        int x = getX();
        int w = getWidth();
        int x1 = x + i * w / n;
        int x2 = x + (i + 1) * w / n;
        return x1;
    }

    private void choose(int index) {
        if (!active || index < 0 || index >= options.size()) {
            return;
        }
        T value = options.get(index).value;
        if (Objects.equals(value, current())) {
            return;
        }
        if (onSelect != null) {
            onSelect.accept(value);
        }
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        int n = options.size();
        g.fill(x, y, x + w, y + h, UiTheme.FIELD_BG);
        T value = current();
        int hover = active && isHovered() ? segmentAt(mouseX) : -1;
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        for (int i = 0; i < n; i++) {
            int sx1 = segmentX(i);
            int sx2 = segmentX(i + 1);
            if (i > 0) {
                g.fill(sx1, y + 2, sx1 + 1, y + h - 2, UiTheme.BORDER_SOFT);
            }
            boolean selected = Objects.equals(options.get(i).value, value);
            if (selected) {
                int bg = active ? (hover == i ? UiTheme.ACCENT_DARK_HOVER : UiTheme.ACCENT_DARK) : UiTheme.DISABLED_BG;
                g.fill(sx1 + 1, y + 1, sx2 - 1, y + h - 1, bg);
                g.fill(sx1 + 1, y + h - 1, sx2 - 1, y + h, UiTheme.ACCENT);
            } else if (hover == i) {
                g.fill(sx1, y + 1, sx2, y + h - 1, UiTheme.SURFACE2);
            }
            if (font != null) {
                int fg = !active ? UiTheme.DISABLED_TEXT : (selected ? UiTheme.TEXT : UiTheme.TEXT2);
                String label = options.get(i).label().getString();
                int maxW = Math.max(0, sx2 - sx1 - 4);
                if (font.width(label) > maxW) {
                    label = font.plainSubstrByWidth(label, maxW);
                }
                g.text(font, label, (sx1 + sx2) / 2 - font.width(label) / 2, y + (h - font.lineHeight) / 2 + 1, fg, false);
            }
        }
        int border = isFocused() ? UiTheme.ACCENT : (hover >= 0 ? UiTheme.BORDER_HI : UiTheme.BORDER);
        UiDraw.border(g, x, y, w, h, border);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        choose(segmentAt(event.x()));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active || options.isEmpty()) {
            return false;
        }
        if (!event.isLeft() && !event.isRight()) {
            return false;
        }
        int cur = 0;
        T value = current();
        for (int i = 0; i < options.size(); i++) {
            if (Objects.equals(options.get(i).value, value)) {
                cur = i;
                break;
            }
        }
        int next = (cur + (event.isRight() ? 1 : -1) + options.size()) % options.size();
        choose(next);
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
