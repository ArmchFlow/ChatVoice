package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** 20x20 vanilla-style button with a pixel-art ChatVoice icon for the vanilla menu screens. */
public final class ChatVoiceMenuButton extends AbstractWidget {
    private static final String[] ICON = new String[]{
            "................",
            "..############..",
            ".#............#.",
            ".#............#.",
            ".#.....=......#.",
            ".#...=.=.=....#.",
            ".#...=.=.=.=..#.",
            ".#...=.=.=.=..#.",
            ".#............#.",
            ".#............#.",
            "..############..",
            "....###.........",
            "....#...........",
            "................",
            "................",
            "................"
    };
    private final Runnable action;
    private boolean pressed;

    public ChatVoiceMenuButton(int x, int y, Runnable action) {
        super(x, y, 20, 20, Component.translatable("chatvoice.options.tooltip"));
        this.action = action;
        setTooltip(Tooltip.create(Component.translatable("chatvoice.options.tooltip")));
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        boolean hover = active && isHoveredOrFocused();
        boolean down = pressed && hover;
        int border = active ? 0xFF000000 : 0xFF101010;
        int bg = !active ? 0xFF3A3A3A : (down ? 0xFF5E5E5E : (hover ? 0xFF8B8B8B : 0xFF707070));
        int hi = !active ? 0xFF4A4A4A : 0xFFB8B8B8;
        int lo = !active ? 0xFF2A2A2A : 0xFF4A4A4A;
        g.fill(x, y, x + width, y + height, border);
        g.fill(x + 1, y + 1, x + width - 1, y + height - 1, bg);
        g.fill(x + 1, y + 1, x + width - 1, y + 2, hi);
        g.fill(x + 1, y + 1, x + 2, y + height - 1, hi);
        g.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, lo);
        g.fill(x + width - 2, y + 1, x + width - 1, y + height - 1, lo);
        int dy = down ? 1 : 0;
        for (int r = 0; r < ICON.length; r++) {
            String row = ICON[r];
            for (int c = 0; c < row.length(); c++) {
                char ch = row.charAt(c);
                if (ch == '.') {
                    continue;
                }
                int color;
                if (ch == '=') {
                    color = active ? (hover ? 0xFF8CFFC8 : 0xFF65D39A) : 0xFF557766;
                } else {
                    color = active ? 0xFFF2F2F2 : 0xFF8A8A8A;
                }
                g.fill(x + 2 + c, y + 2 + r + dy, x + 3 + c, y + 3 + r + dy, color);
            }
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (!active) {
            return;
        }
        pressed = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            playDownSound(mc.getSoundManager());
        }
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
