package dev.chatvoice.fabric.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/** Small OS helpers that avoid AWT/Swing (which may be headless inside Minecraft). */
public final class DesktopActions {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");

    private DesktopActions() {}

    public static boolean openFolder(Path path) {
        if (path == null) {
            return false;
        }
        try {
            Path dir = path.toAbsolutePath().normalize();
            Files.createDirectories(dir);
            new ProcessBuilder("explorer.exe", dir.toString()).start();
            return true;
        } catch (Throwable t) {
            LOGGER.warn("ChatVoice: failed to open folder {}: {}", path, t.toString());
            return false;
        }
    }
}
