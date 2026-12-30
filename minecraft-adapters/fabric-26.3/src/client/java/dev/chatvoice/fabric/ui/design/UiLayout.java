package dev.chatvoice.fabric.ui.design;

/**
 * Layout metrics for the ChatVoice dashboard shell.
 * Panel is centered with max width 760; compact breakpoint is screen width < 560.
 */
public final class UiLayout {
    public static final int MAX_PANEL_W = 760;
    public static final int COMPACT_BREAKPOINT = 560;
    public static final int TOPBAR_H = 22;
    public static final int PAD = 8;
    public static final int SIDEBAR_COMPACT = 96;
    public static final int SIDEBAR_NORMAL = 132;
    public static final int TWO_COL_MIN_CONTENT = 420;

    public final int screenW;
    public final int screenH;
    public final boolean compact;
    public final boolean withSidebar;
    public final int panelX;
    public final int panelY;
    public final int panelW;
    public final int panelH;
    public final int sidebarX;
    public final int sidebarY;
    public final int sidebarW;
    public final int sidebarH;
    public final int contentX;
    public final int contentY;
    public final int contentW;
    public final int contentH;

    public UiLayout(int screenW, int screenH, boolean withSidebar) {
        this(screenW, screenH, withSidebar, -1);
    }

    /** @param requestedPanelH explicit panel height (<=0 means fill screenH-PAD); always centered. */
    public UiLayout(int screenW, int screenH, boolean withSidebar, int requestedPanelH) {
        this.screenW = screenW;
        this.screenH = screenH;
        this.compact = screenW < COMPACT_BREAKPOINT;
        this.withSidebar = withSidebar;
        this.panelW = Math.min(Math.max(200, screenW - PAD), MAX_PANEL_W);
        int maxH = Math.max(120, screenH - PAD);
        this.panelH = requestedPanelH > 0 ? Math.min(maxH, Math.max(120, requestedPanelH)) : maxH;
        this.panelX = (screenW - panelW) / 2;
        this.panelY = (screenH - panelH) / 2;
        if (withSidebar) {
            this.sidebarW = compact ? SIDEBAR_COMPACT : SIDEBAR_NORMAL;
            this.sidebarX = panelX;
            this.sidebarY = panelY + TOPBAR_H;
            this.sidebarH = panelH - TOPBAR_H;
            this.contentX = panelX + sidebarW + PAD;
            this.contentY = panelY + TOPBAR_H + PAD;
            this.contentW = panelW - sidebarW - PAD * 2;
            this.contentH = panelH - TOPBAR_H - PAD * 2;
        } else {
            this.sidebarW = 0;
            this.sidebarX = panelX;
            this.sidebarY = panelY + TOPBAR_H;
            this.sidebarH = 0;
            this.contentX = panelX + PAD + 2;
            this.contentY = panelY + TOPBAR_H + PAD;
            this.contentW = panelW - (PAD + 2) * 2;
            this.contentH = panelH - TOPBAR_H - PAD * 2;
        }
    }

    public boolean twoColumns() {
        return contentW >= TWO_COL_MIN_CONTENT;
    }

    /** Number of columns that fit with at least minColW per column. */
    public int columns(int desired, int minColW) {
        int n = Math.max(1, desired);
        while (n > 1 && (contentW - (n - 1) * PAD) / n < minColW) {
            n--;
        }
        return n;
    }

    public int colW(int cols) {
        int n = Math.max(1, cols);
        return (contentW - (n - 1) * PAD) / n;
    }

    public int colX(int col, int cols) {
        return contentX + col * (colW(cols) + PAD);
    }

    public int contentRight() {
        return contentX + contentW;
    }

    public int contentBottom() {
        return contentY + contentH;
    }
}
