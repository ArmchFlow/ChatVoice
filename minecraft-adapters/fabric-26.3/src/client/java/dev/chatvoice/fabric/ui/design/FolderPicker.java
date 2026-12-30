package dev.chatvoice.fabric.ui.design;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * In-game picker bridge: replaces Swing/AWT choosers with {@link PathPickerScreen} rendered inside
 * Minecraft. Existing screens keep polling {@link #isOpen()} and {@link #takeResult()} from tick().
 */
public final class FolderPicker {
    private static volatile boolean open;
    private static volatile String pending;

    private FolderPicker() {}

    public static boolean isOpen() {
        return open;
    }

    public static String takeResult() {
        String r = pending;
        pending = null;
        return r;
    }

    /** Directory picker. */
    public static void open(final String title, final String initialPath) {
        openScreen(title, initialPath, null);
    }

    /** File picker restricted to .wav recordings. */
    public static void openWav(final String title, final String initialPath) {
        openScreen(title, initialPath, new String[]{"wav"});
    }

    /** File picker for audio formats supported by the lightweight Voice Studio converter. */
    public static void openAudio(final String title, final String initialPath) {
        openScreen(title, initialPath, new String[]{"wav", "aif", "aiff", "mp3", "ogg", "oga", "flac", "opus"});
    }

    /** Generic file picker filtered by extensions (e.g. zip). */
    public static void openFile(final String title, final String initialPath, final String... extensions) {
        openScreen(title, initialPath, extensions == null ? new String[0] : extensions);
    }

    private static void openScreen(String title, String initialPath, String[] extensions) {
        if (open) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        Screen parent = mc.gui.screen();
        if (parent == null) {
            return;
        }
        open = true;
        mc.setScreenAndShow(new PathPickerScreen(parent, title, initialPath, extensions));
    }

    static void complete(String path) {
        pending = path;
        open = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui.screen() instanceof PathPickerScreen) {
            mc.setScreenAndShow(((PathPickerScreen) mc.gui.screen()).parent());
        }
    }

    static void cancel() {
        open = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui.screen() instanceof PathPickerScreen) {
            mc.setScreenAndShow(((PathPickerScreen) mc.gui.screen()).parent());
        }
    }
}
