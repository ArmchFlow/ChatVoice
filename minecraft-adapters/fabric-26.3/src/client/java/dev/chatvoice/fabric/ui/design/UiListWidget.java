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
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Scrollable list with hover/selection, wheel + keyboard selection and an internal scrollbar.
 * Lives inside the screen content area; the screen provides items and a row renderer.
 */
public final class UiListWidget<T> extends AbstractWidget {
    public interface RowRenderer<T> {
        void render(GuiGraphicsExtractor g, Font font, T item, int x, int y, int w, int rowH, boolean selected,
                    boolean hovered);
    }

    private final int rowH;
    private final Supplier<List<T>> items;
    private final Predicate<T> isSelected;
    private final Consumer<T> onSelect;
    private final RowRenderer<T> renderer;
    private final Component emptyText;
    private int scroll;

    public UiListWidget(int x, int y, int width, int height, int rowH, Supplier<List<T>> items,
                        Predicate<T> isSelected, Consumer<T> onSelect, RowRenderer<T> renderer, Component emptyText) {
        super(x, y, width, height, Component.empty());
        this.rowH = Math.max(10, rowH);
        this.items = items;
        this.isSelected = isSelected == null ? v -> false : isSelected;
        this.onSelect = onSelect;
        this.renderer = renderer;
        this.emptyText = emptyText;
    }

    private int maxScroll() {
        List<T> list = items.get();
        return Math.max(0, list.size() * rowH - getHeight());
    }

    private void clampScroll() {
        int max = maxScroll();
        if (scroll > max) {
            scroll = max;
        }
        if (scroll < 0) {
            scroll = 0;
        }
    }

    public void ensureVisible(int index) {
        int y1 = index * rowH;
        int y2 = y1 + rowH;
        if (y1 < scroll) {
            scroll = y1;
        } else if (y2 > scroll + getHeight()) {
            scroll = y2 - getHeight();
        }
        clampScroll();
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        g.fill(x, y, x + w, y + h, UiTheme.FIELD_BG);
        int border = !active ? UiTheme.BORDER_SOFT : (isFocused() ? UiTheme.ACCENT : (isHovered() ? UiTheme.BORDER_HI : UiTheme.BORDER));
        UiDraw.border(g, x, y, w, h, border);
        List<T> list = items.get();
        clampScroll();
        boolean scrollable = list.size() * rowH > h - 2;
        int innerX = x + 1;
        int innerY = y + 1;
        int innerW = w - 2 - (scrollable ? 5 : 0);
        int innerH = h - 2;
        Minecraft mc = Minecraft.getInstance();
        Font font = mc == null ? null : mc.font;
        if (font == null) {
            return;
        }
        g.enableScissor(innerX, innerY, innerX + innerW, innerY + innerH);
        if (list.isEmpty()) {
            if (emptyText != null) {
                String msg = font.plainSubstrByWidth(emptyText.getString(), Math.max(8, innerW - 8));
                g.text(font, msg, innerX + (innerW - font.width(msg)) / 2, innerY + (innerH - font.lineHeight) / 2,
                        UiTheme.TEXT2, false);
            }
        } else {
            boolean mouseInside = mouseX >= innerX && mouseX < innerX + innerW && mouseY >= innerY
                    && mouseY < innerY + innerH;
            int first = scroll / rowH;
            for (int i = first; i < list.size(); i++) {
                int ry = innerY + i * rowH - scroll;
                if (ry >= innerY + innerH) {
                    break;
                }
                if (ry + rowH <= innerY) {
                    continue;
                }
                boolean hovered = active && mouseInside && mouseY >= ry && mouseY < ry + rowH;
                T item = list.get(i);
                boolean selected = isSelected.test(item);
                if (selected) {
                    g.fill(innerX, ry, innerX + innerW, ry + rowH, UiTheme.alpha(UiTheme.ACCENT, 0x26));
                    g.fill(innerX, ry, innerX + 2, ry + rowH, UiTheme.ACCENT);
                } else if (hovered) {
                    g.fill(innerX, ry, innerX + innerW, ry + rowH, UiTheme.SURFACE2);
                }
                renderer.render(g, font, item, innerX + 5, ry, innerW - 8, rowH, selected, hovered);
            }
        }
        g.disableScissor();
        if (scrollable) {
            int trackX = x + w - 5;
            int trackY = y + 2;
            int trackH = h - 4;
            int total = list.size() * rowH;
            int thumbH = Math.max(6, trackH * innerH / Math.max(1, total));
            int max = Math.max(1, maxScroll());
            int thumbY = trackY + (trackH - thumbH) * scroll / max;
            g.fill(trackX, trackY, trackX + 2, trackY + trackH, UiTheme.BORDER_SOFT);
            g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, UiTheme.alpha(UiTheme.ACCENT, 0xCC));
        }
    }

    public int indexAt(double mouseX, double mouseY) {
        if (!isMouseOver(mouseX, mouseY)) {
            return -1;
        }
        int innerX = getX() + 1;
        int innerW = getWidth() - 2;
        if (mouseX < innerX || mouseX >= innerX + innerW) {
            return -1;
        }
        int idx = (int) Math.floor((mouseY - (getY() + 1) + scroll) / rowH);
        return idx >= 0 && idx < items.get().size() ? idx : -1;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (!active) {
            return;
        }
        double mx = event.x();
        double my = event.y();
        int innerX = getX() + 1;
        int innerW = getWidth() - 2;
        if (mx < innerX || mx >= innerX + innerW) {
            return;
        }
        int idx = (int) Math.floor((my - (getY() + 1) + scroll) / rowH);
        List<T> list = items.get();
        if (idx >= 0 && idx < list.size()) {
            if (onSelect != null) {
                onSelect.accept(list.get(idx));
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!active || !visible || !isMouseOver(mouseX, mouseY)) {
            return false;
        }
        if (maxScroll() <= 0) {
            return false;
        }
        scroll = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.round(scrollY * rowH)));
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!active) {
            return false;
        }
        List<T> list = items.get();
        if (list.isEmpty()) {
            return false;
        }
        int cur = -1;
        for (int i = 0; i < list.size(); i++) {
            if (isSelected.test(list.get(i))) {
                cur = i;
                break;
            }
        }
        if (event.isDown() || event.isUp()) {
            int next = event.isDown() ? Math.min(list.size() - 1, cur + 1) : Math.max(0, cur - 1);
            if (next != cur) {
                ensureVisible(next);
                if (onSelect != null) {
                    onSelect.accept(list.get(next));
                }
            }
            return true;
        }
        if (event.isSelection()) {
            return true;
        }
        return false;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
