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

/** Dropdown selector. The closed box is rendered as a normal widget; the popup is an overlay. */
public final class UiDropdown<T> extends AbstractWidget implements UiOverlay {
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

    private static final int ITEM_H = 11;
    private static final int MAX_VISIBLE = 9;

    private final List<Option<T>> options;
    private final Supplier<T> getter;
    private final Consumer<T> onSelect;
    private boolean open;
    private int first;
    private int hover = -1;
    private int popupX;
    private int popupY;
    private int popupW;
    private int popupH;
    private int visibleRows;

    public UiDropdown(int x, int y, int width, int height, List<Option<T>> options, Supplier<T> getter,
                      Consumer<T> onSelect) {
        super(x, y, width, height, Component.empty());
        this.options = options;
        this.getter = getter;
        this.onSelect = onSelect;
    }

    private T current() {
        return getter == null ? null : getter.get();
    }

    private Component currentLabel() {
        T value = current();
        for (Option<T> o : options) {
            if (Objects.equals(o.value, value)) {
                return o.label();
            }
        }
        return options.isEmpty() ? Component.empty() : options.get(0).label();
    }

    private int selectedIndex() {
        T value = current();
        for (int i = 0; i < options.size(); i++) {
            if (Objects.equals(options.get(i).value, value)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void closeOverlay() {
        open = false;
        hover = -1;
    }

    private void openPopup() {
        if (!active || options.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        open = true;
        int sel = selectedIndex();
        hover = sel;
        visibleRows = Math.min(options.size(), MAX_VISIBLE);
        first = 0;
        if (sel >= visibleRows) {
            first = sel - visibleRows + 1;
        }
        first = Math.max(0, Math.min(first, Math.max(0, options.size() - visibleRows)));
        computePopupGeometry(mc == null ? null : mc.font, mc);
    }

    private void computePopupGeometry(Font font, Minecraft mc) {
        int screenW = mc == null ? 427 : mc.getWindow().getGuiScaledWidth();
        int screenH = mc == null ? 240 : mc.getWindow().getGuiScaledHeight();
        int labelW = 0;
        if (font != null) {
            for (Option<T> o : options) {
                labelW = Math.max(labelW, font.width(o.label().getString()));
            }
        }
        popupW = Math.min(screenW - 8, Math.max(getWidth(), labelW + 18));
        popupH = visibleRows * ITEM_H + 2;
        popupX = Math.max(2, Math.min(getX(), screenW - popupW - 2));
        popupY = getY() + getHeight() + 1;
        if (popupY + popupH > screenH - 2) {
            popupY = getY() - popupH - 1;
        }
        if (popupY < 2) {
            popupY = Math.max(2, Math.min(screenH - popupH - 2, getY() + getHeight() + 1));
        }
    }

    private int popupRowAt(double mx, double my) {
        if (mx < popupX || mx >= popupX + popupW || my < popupY + 1 || my >= popupY + 1 + visibleRows * ITEM_H) {
            return -1;
        }
        int row = (int) ((my - (popupY + 1)) / ITEM_H);
        int idx = first + row;
        return idx >= 0 && idx < options.size() ? idx : -1;
    }

    private boolean insideBox(double mx, double my) {
        return mx >= getX() && mx < getX() + getWidth() && my >= getY() && my < getY() + getHeight();
    }

    private void selectIndex(int idx) {
        if (idx < 0 || idx >= options.size()) {
            return;
        }
        T value = options.get(idx).value;
        closeOverlay();
        if (!Objects.equals(value, current())) {
            if (onSelect != null) {
                onSelect.accept(value);
            }
        }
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
        } else if (open || isFocused()) {
            border = UiTheme.ACCENT;
        } else if (hover) {
            border = UiTheme.BORDER_HI;
        } else {
            border = UiTheme.BORDER;
        }
        UiDraw.border(g, x, y, w, h, border);
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        if (font != null) {
            int fg = !active ? UiTheme.DISABLED_TEXT : UiTheme.TEXT;
            String label = currentLabel().getString();
            int maxW = w - 18;
            if (font.width(label) > maxW) {
                label = font.plainSubstrByWidth(label, Math.max(0, maxW));
            }
            g.text(font, label, x + 5, y + (h - font.lineHeight) / 2 + 1, fg, false);
            int iconColor = open ? UiTheme.ACCENT : (hover ? UiTheme.TEXT : UiTheme.TEXT2);
            UiIcons.draw(g, open ? UiIcons.Icon.UP : UiIcons.Icon.CHEVRON, x + w - 12, y + (h - UiIcons.SIZE) / 2,
                    iconColor);
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (open) {
            closeOverlay();
        } else {
            openPopup();
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active || options.isEmpty()) {
            return false;
        }
        if (event.isSelection()) {
            if (open) {
                closeOverlay();
            } else {
                openPopup();
            }
            return true;
        }
        if (event.isLeft() || event.isRight()) {
            int cur = selectedIndex();
            if (cur < 0) {
                cur = 0;
            }
            int next = (cur + (event.isRight() ? 1 : -1) + options.size()) % options.size();
            T value = options.get(next).value;
            if (!Objects.equals(value, current()) && onSelect != null) {
                onSelect.accept(value);
            }
            return true;
        }
        return false;
    }

    @Override
    public void extractOverlay(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (!open) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        if (font == null) {
            return;
        }
        g.fill(popupX + 2, popupY + 2, popupX + popupW + 2, popupY + popupH + 2, UiTheme.SHADOW);
        g.fill(popupX, popupY, popupX + popupW, popupY + popupH, UiTheme.PANEL);
        UiDraw.border(g, popupX, popupY, popupW, popupH, UiTheme.BORDER_HI);
        int selected = selectedIndex();
        boolean overPopup = mouseX >= popupX && mouseX < popupX + popupW && mouseY >= popupY + 1
                && mouseY < popupY + 1 + visibleRows * ITEM_H;
        for (int row = 0; row < visibleRows; row++) {
            int idx = first + row;
            if (idx >= options.size()) {
                break;
            }
            int ry = popupY + 1 + row * ITEM_H;
            boolean isHover = overPopup && mouseY >= ry && mouseY < ry + ITEM_H;
            boolean isSelected = idx == selected;
            if (isSelected) {
                g.fill(popupX + 1, ry, popupX + popupW - 1, ry + ITEM_H, UiTheme.ACCENT_DARK);
            } else if (isHover) {
                g.fill(popupX + 1, ry, popupX + popupW - 1, ry + ITEM_H, UiTheme.SURFACE2);
            }
            int fg = isSelected ? UiTheme.TEXT : (isHover ? UiTheme.TEXT : UiTheme.TEXT2);
            String label = options.get(idx).label().getString();
            int maxW = popupW - 14;
            if (font.width(label) > maxW) {
                label = font.plainSubstrByWidth(label, maxW);
            }
            g.text(font, label, popupX + 7, ry + (ITEM_H - font.lineHeight) / 2 + 1, fg, false);
        }
        if (options.size() > visibleRows) {
            int trackY = popupY + 2;
            int trackH = popupH - 4;
            int thumbH = Math.max(6, trackH * visibleRows / options.size());
            int maxFirst = options.size() - visibleRows;
            int thumbY = trackY + (trackH - thumbH) * first / Math.max(1, maxFirst);
            g.fill(popupX + popupW - 4, trackY, popupX + popupW - 2, trackY + trackH, UiTheme.BORDER_SOFT);
            g.fill(popupX + popupW - 4, thumbY, popupX + popupW - 2, thumbY + thumbH, UiTheme.alpha(UiTheme.ACCENT, 0xCC));
        }
    }

    @Override
    public boolean mouseClickedOverlay(MouseButtonEvent event, boolean doubleClick) {
        if (!open) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        boolean primary = event.button() == 1;
        int row = popupRowAt(mx, my);
        if (row >= 0) {
            if (primary) {
                selectIndex(row);
            }
            return true;
        }
        if (insideBox(mx, my)) {
            closeOverlay();
            return true;
        }
        closeOverlay();
        return false;
    }

    @Override
    public boolean keyPressedOverlay(KeyEvent event) {
        if (!open) {
            return false;
        }
        if (event.isDown()) {
            hover = Math.min(options.size() - 1, Math.max(0, hover) + 1);
            clampFirst();
            return true;
        }
        if (event.isUp()) {
            hover = Math.max(0, (hover < 0 ? first : hover) - 1);
            clampFirst();
            return true;
        }
        if (event.isSelection()) {
            if (hover < 0) {
                hover = first;
            }
            selectIndex(hover);
            return true;
        }
        return false;
    }

    private void clampFirst() {
        if (hover < first) {
            first = hover;
        } else if (hover >= first + visibleRows) {
            first = hover - visibleRows + 1;
        }
        first = Math.max(0, Math.min(first, Math.max(0, options.size() - visibleRows)));
    }

    @Override
    public boolean scrollOverlay(double mouseX, double mouseY, double scrollY) {
        if (!open || options.size() <= visibleRows) {
            return false;
        }
        if (mouseX < popupX || mouseX >= popupX + popupW || mouseY < popupY || mouseY >= popupY + popupH) {
            return false;
        }
        int step = (int) Math.round(scrollY);
        first = Math.max(0, Math.min(options.size() - visibleRows, first - step));
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
