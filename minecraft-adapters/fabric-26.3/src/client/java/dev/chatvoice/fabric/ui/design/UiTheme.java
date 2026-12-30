package dev.chatvoice.fabric.ui.design;

/** Dark "Minecraft-native premium dashboard" palette for all ChatVoice screens. */
public final class UiTheme {
    public static final int BG = 0xFF11171B;
    public static final int PANEL = 0xFF192329;
    public static final int CARD = 0xFF222F35;
    public static final int SURFACE2 = 0xFF29383E;
    public static final int BORDER = 0xFF394A50;
    public static final int BORDER_SOFT = 0xFF2C3B41;
    public static final int BORDER_HI = 0xFF4C6168;
    public static final int TEXT = 0xFFF0F4F1;
    public static final int TEXT2 = 0xFFA3B1B0;
    public static final int MUTED = 0xFF708183;
    public static final int DISABLED_TEXT = 0xFF5E6C6E;
    public static final int DISABLED_BG = 0xFF1B252A;
    public static final int FIELD_BG = 0xFF141D21;
    public static final int ACCENT = 0xFF65D39A;
    public static final int ACCENT_DARK = 0xFF2E8B68;
    public static final int ACCENT_DARK_HOVER = 0xFF37A079;
    public static final int ACCENT_DARK_PRESSED = 0xFF256F54;
    public static final int INFO = 0xFF69C5D0;
    public static final int WARN = 0xFFE3B56C;
    public static final int ERROR = 0xFFE16F72;
    public static final int ERROR_BG = 0xFF3A2226;
    public static final int ERROR_BG_HOVER = 0xFF4A2A2F;
    public static final int SHADOW = 0x80000000;
    public static final int SCRIM = 0x9E070B0E;

    private UiTheme() {}

    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }

    public static int hoverBg(int base) {
        int r = Math.min(255, ((base >> 16) & 0xFF) + 10);
        int g = Math.min(255, ((base >> 8) & 0xFF) + 12);
        int b = Math.min(255, (base & 0xFF) + 13);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    public static int statusColor(String state) {
        if ("ready".equals(state) || "verified".equals(state) || "adopted".equals(state)
                || "installed".equals(state) || "VALID".equals(state)) {
            return ACCENT;
        }
        if ("starting".equals(state) || "verifying".equals(state)) {
            return INFO;
        }
        if ("downloading".equals(state)) {
            return INFO;
        }
        if ("error".equals(state) || "missing".equals(state)) {
            return ERROR;
        }
        if ("paused".equals(state)) {
            return TEXT2;
        }
        return TEXT2;
    }
}
