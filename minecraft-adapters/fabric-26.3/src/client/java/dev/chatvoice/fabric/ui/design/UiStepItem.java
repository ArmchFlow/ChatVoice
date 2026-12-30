package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Sidebar step item: number/check marker, active mint highlight, completed and muted states. */
public final class UiStepItem extends AbstractWidget {
    private final int number;
    private final boolean selected;
    private final boolean done;
    private final Runnable action;

    public UiStepItem(int x, int y, int width, int height, int number, Component label, boolean selected,
                      boolean done, Runnable action) {
        super(x, y, width, height, label == null ? Component.empty() : label);
        this.number = number;
        this.selected = selected;
        this.done = done;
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
        int markerColor = selected ? UiTheme.ACCENT : (done ? UiTheme.ACCENT : UiTheme.MUTED);
        int textColor = selected ? UiTheme.TEXT : (done ? UiTheme.TEXT2 : UiTheme.MUTED);
        if (done) {
            UiIcons.draw(g, UiIcons.Icon.CHECK, x + 5, y + (h - UiIcons.SIZE) / 2, markerColor);
        } else if (font != null) {
            String num = Integer.toString(number);
            int nx = x + 5 + (UiIcons.SIZE - font.width(num)) / 2;
            g.text(font, num, nx, y + (h - font.lineHeight) / 2 + 1, markerColor, false);
        }
        if (font != null) {
            int tx = x + 17;
            int maxW = Math.max(0, x + w - tx - 2);
            String full = getMessage().getString();
            java.util.List<String> lines = new java.util.ArrayList<String>();
            if (font.width(full) <= maxW) {
                lines.add(full);
            } else {
                int split = full.lastIndexOf(' ', full.length() - 1);
                while (split > 0) {
                    String first = full.substring(0, split);
                    String second = full.substring(split + 1);
                    if (font.width(first) <= maxW) {
                        lines.add(first);
                        if (font.width(second) <= maxW) {
                            lines.add(second);
                        } else {
                            lines.add(font.plainSubstrByWidth(second, maxW));
                            if (hover) {
                                g.setTooltipForNextFrame(font, Component.translatable("chatvoice.wizard.step",
                                        Integer.valueOf(number), getMessage()), mouseX, mouseY);
                            }
                        }
                        break;
                    }
                    split = full.lastIndexOf(' ', split - 1);
                }
                if (lines.isEmpty()) {
                    lines.add(font.plainSubstrByWidth(full, maxW));
                    if (hover) {
                        g.setTooltipForNextFrame(font, Component.translatable("chatvoice.wizard.step",
                                Integer.valueOf(number), getMessage()), mouseX, mouseY);
                    }
                }
            }
            int totalH = lines.size() * 9;
            int ty = y + (h - totalH) / 2 + 1;
            for (int i = 0; i < lines.size(); i++) {
                g.text(font, lines.get(i), tx, ty + i * 9, textColor, false);
            }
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
