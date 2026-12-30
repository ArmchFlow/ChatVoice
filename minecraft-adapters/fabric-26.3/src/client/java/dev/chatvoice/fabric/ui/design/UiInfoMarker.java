package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Small hover-only info marker with a multi-line tooltip. */
public final class UiInfoMarker extends AbstractWidget {
    private final List<Component> lines;

    public UiInfoMarker(int x, int y, Component tooltip) {
        super(x, y, 10, 10, tooltip == null ? Component.empty() : tooltip);
        this.lines = new ArrayList<Component>();
        if (tooltip != null) {
            for (String part : tooltip.getString().split("\\r?\\n")) {
                if (!part.trim().isEmpty()) {
                    this.lines.add(Component.literal(part));
                }
            }
        }
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        boolean hover = isHovered();
        UiIcons.draw(g, UiIcons.Icon.INFO, getX(), getY(), hover ? UiTheme.ACCENT : UiTheme.INFO);
        if (hover) {
            Minecraft mc = Minecraft.getInstance();
            Font font = mc == null ? null : mc.font;
            if (font != null && !lines.isEmpty()) {
                g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
            }
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        // hover-only marker
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
