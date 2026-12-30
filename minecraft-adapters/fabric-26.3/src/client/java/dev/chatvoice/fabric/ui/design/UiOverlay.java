package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;

/**
 * Widget that owns a popup layer rendered above the normal content area (dropdowns, menus).
 * Implementations are registered with the screen through the content list; the screen draws the
 * overlay after all widgets and routes clicks/keys to it while it is open.
 */
public interface UiOverlay {
    boolean isOpen();

    void closeOverlay();

    void extractOverlay(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick);

    /** Returns true when the click was consumed; false lets the screen dispatch it normally. */
    boolean mouseClickedOverlay(MouseButtonEvent event, boolean doubleClick);

    /** Returns true when the key was consumed. Escape is handled by the screen. */
    boolean keyPressedOverlay(KeyEvent event);

    /** Returns true when the wheel was consumed. */
    default boolean scrollOverlay(double mouseX, double mouseY, double scrollY) {
        return false;
    }
}
