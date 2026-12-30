package dev.chatvoice.fabric.ui.design;

/** Two-step inline confirmation helper (arm on first press, confirm within the window). */
public final class UiConfirm {
    private static final long WINDOW_MS = 4000L;
    private String armedKey = "";
    private long armedAt;

    public boolean isArmed(String key) {
        if (key == null || !key.equals(armedKey)) {
            return false;
        }
        if (System.currentTimeMillis() - armedAt > WINDOW_MS) {
            armedKey = "";
            return false;
        }
        return true;
    }

    /** First call arms the key and returns false; a second call within the window confirms and returns true. */
    public boolean confirm(String key) {
        if (isArmed(key)) {
            armedKey = "";
            return true;
        }
        armedKey = key == null ? "" : key;
        armedAt = System.currentTimeMillis();
        return false;
    }

    public void clear() {
        armedKey = "";
    }

    public String armedKey() {
        return isArmed(armedKey) ? armedKey : "";
    }
}
