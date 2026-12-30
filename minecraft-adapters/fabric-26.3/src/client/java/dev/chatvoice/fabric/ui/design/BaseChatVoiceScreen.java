package dev.chatvoice.fabric.ui.design;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared shell for the redesigned ChatVoice screens: dimmed backdrop, centered panel, top bar
 * (logo, section title, engine status, close/back), sidebar navigation and a scissored,
 * scrollable content area with manually rendered content widgets and popup overlays.
 */
public abstract class BaseChatVoiceScreen extends Screen {
    protected static final int SCROLL_STEP = 28;

    private static final class NavGroup {
        final String key;
        final UiSection[] sections;

        NavGroup(String key, UiSection... sections) {
            this.key = key;
            this.sections = sections;
        }
    }

    private static final NavGroup[] NAV_GROUPS = new NavGroup[] {
            new NavGroup("chatvoice.nav.group.main", UiSection.OVERVIEW),
            new NavGroup("chatvoice.nav.group.voice", UiSection.PLAYERS, UiSection.VOICES, UiSection.MY_VOICES,
                    UiSection.STUDIO),
            new NavGroup("chatvoice.nav.group.system", UiSection.MODELS, UiSection.ENGINE, UiSection.FILTERS),
            new NavGroup("chatvoice.nav.group.config", UiSection.SETTINGS, UiSection.PROFILES, UiSection.WIZARD)
    };

    protected static final class ContentItem {
        public final AbstractWidget widget;
        public final int localX;
        public final int localY;

        ContentItem(AbstractWidget widget, int localX, int localY) {
            this.widget = widget;
            this.localX = localX;
            this.localY = localY;
        }
    }

    public Font getFontForLayout() {
        return this.font;
    }

    private static final class GroupHeader {
        final int y;
        final String key;

        GroupHeader(int y, String key) {
            this.y = y;
            this.key = key;
        }
    }

    protected final UiContext ctx;
    protected final Screen parent;
    protected final UiSection section;
    protected UiLayout layout;
    protected final List<ContentItem> contentItems = new ArrayList<ContentItem>();
    protected final List<UiOverlay> overlays = new ArrayList<UiOverlay>();
    private final List<GroupHeader> groupHeaders = new ArrayList<GroupHeader>();
    protected int scroll;
    protected int contentHeight;
    protected AbstractWidget initialFocus;
    protected int layoutGen;
    private boolean draggingScrollbar;
    private int fittedPanelH = -1;
    private boolean fittingPanelPass;

    protected BaseChatVoiceScreen(UiContext ctx, Screen parent, UiSection section, Component title) {
        super(title == null ? Component.empty() : title);
        this.ctx = ctx;
        this.parent = parent;
        this.section = section;
    }

    /** Whether the sidebar navigation is shown (disabled for the setup wizard shell). */
    protected boolean showSidebar() {
        return true;
    }

    /** When true, panel height fits the scrollable content and is centered vertically. */
    protected boolean fitPanelToContent() {
        return false;
    }

    @Override
    protected final void init() {
        layoutGen++;
        if (!fittingPanelPass) {
            fittedPanelH = -1;
        }
        this.layout = new UiLayout(this.width, this.height, showSidebar(), fittedPanelH);
        contentItems.clear();
        overlays.clear();
        groupHeaders.clear();
        initialFocus = null;
        contentHeight = 0;
        draggingScrollbar = false;
        buildChrome();
        buildLayout();
        applyScroll();
        if (fitPanelToContent() && !fittingPanelPass) {
            int desired = Math.max(120, contentHeight + UiLayout.TOPBAR_H + UiLayout.PAD * 2);
            desired = Math.min(Math.max(120, this.height - UiLayout.PAD), desired);
            if (desired != layout.panelH) {
                fittedPanelH = desired;
                fittingPanelPass = true;
                try {
                    clearWidgets();
                    init();
                } finally {
                    fittingPanelPass = false;
                }
            }
        }
    }

    /** Screen-specific widget creation; called again on every rebuild/resize. */
    protected abstract void buildLayout();

    /** Screen-specific painting inside the scissored content area (use cx()/cy() + local coordinates). */
    protected abstract void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick);

    /** Optional per-frame tick hook for screens (called from Screen.tick). */
    protected void onTick() {}

    /** Optional hook after the content scroll offset changed. */
    protected void onScroll() {}

    /** Optional replacement for the default section navigation in the left sidebar. */
    protected boolean buildCustomSidebar(int x, int y, int w, int itemH, int gap, int headerH, int padTop) {
        return false;
    }

    private void buildChrome() {
        if (showSidebar()) {
            boolean tight = layout.compact || layout.sidebarH < 280;
            int itemH = tight ? 15 : 17;
            int gap = tight ? 0 : 2;
            int headerH = tight ? 9 : 11;
            int padTop = tight ? 3 : 6;
            int x = layout.sidebarX + (layout.compact ? 4 : 8);
            int w = layout.sidebarW - (layout.compact ? 8 : 16);
            int y = layout.sidebarY + padTop;
            if (!buildCustomSidebar(x, y, w, itemH, gap, headerH, padTop)) {
                for (NavGroup group : NAV_GROUPS) {
                    groupHeaders.add(new GroupHeader(y, group.key));
                    y += headerH;
                    for (final UiSection sec : group.sections) {
                        UiNavItem item = new UiNavItem(x, y, w, itemH, sec.label(), sec.icon, sec == section,
                                () -> navigate(sec));
                        addRenderableWidget(item);
                        y += itemH + gap;
                    }
                }
            }
        }
        int size = 16;
        int bx = layout.panelX + layout.panelW - size - 5;
        int by = layout.panelY + (UiLayout.TOPBAR_H - size) / 2;
        boolean overview = section == UiSection.OVERVIEW;
        boolean wizard = section == UiSection.WIZARD;
        UiButton close = new UiButton(bx, by, size, size, Component.empty(),
                (overview || wizard) ? UiIcons.Icon.CLOSE : UiIcons.Icon.BACK, UiButton.Style.GHOST, this::onClose);
        close.setTooltip(Tooltip.create(Component.translatable(wizard ? "chatvoice.wizard.close"
                : (overview ? "chatvoice.button.close" : "chatvoice.button.back"))));
        addRenderableWidget(close);
    }

    protected void navigate(UiSection target) {
        if (target == section || ctx == null) {
            return;
        }
        ctx.openSection(target, this);
    }

    protected void openScreen(Screen screen) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && screen != null) {
            mc.setScreenAndShow(screen);
        }
    }

    // ---------------------------------------------------------------- content layout

    public <T extends AbstractWidget> T addContent(T widget, int localX, int localY) {
        contentItems.add(new ContentItem(widget, localX, localY));
        if (widget instanceof UiOverlay) {
            overlays.add((UiOverlay) widget);
        }
        widget.setX(layout.contentX + localX);
        widget.setY(layout.contentY + localY - scroll);
        return widget;
    }

    protected void setContentHeight(int height) {
        contentHeight = Math.max(0, height);
        applyScroll();
    }

    protected void applyScroll() {
        int max = maxScroll();
        if (scroll > max) {
            scroll = max;
        }
        if (scroll < 0) {
            scroll = 0;
        }
        for (ContentItem it : contentItems) {
            it.widget.setX(layout.contentX + it.localX);
            it.widget.setY(layout.contentY + it.localY - scroll);
        }
    }

    protected int maxScroll() {
        return Math.max(0, contentHeight - layout.contentH);
    }

    protected boolean canScroll() {
        return maxScroll() > 0;
    }

    protected void scrollBy(int dy) {
        if (!canScroll()) {
            return;
        }
        scroll += dy;
        applyScroll();
        onScroll();
    }

    protected int contentX() {
        return layout.contentX;
    }

    protected int contentY() {
        return layout.contentY;
    }

    protected int contentW() {
        return layout.contentW;
    }

    protected int contentH() {
        return layout.contentH;
    }

    /** Absolute X of a content-local X coordinate. */
    protected int cx(int localX) {
        return layout.contentX + localX;
    }

    /** Absolute Y of a content-local Y coordinate (with scroll applied). */
    protected int cy(int localY) {
        return layout.contentY + localY - scroll;
    }

    protected int viewX(int localX) {
        return layout.contentX + localX;
    }

    protected int viewY(int localY) {
        return layout.contentY + localY - scroll;
    }

    protected boolean inContent(double mouseX, double mouseY) {
        return mouseX >= layout.contentX && mouseX < layout.contentX + layout.contentW
                && mouseY >= layout.contentY && mouseY < layout.contentY + layout.contentH;
    }

    protected UiOverlay openOverlay() {
        for (int i = overlays.size() - 1; i >= 0; i--) {
            if (overlays.get(i).isOpen()) {
                return overlays.get(i);
            }
        }
        return null;
    }

    private boolean scrollable() {
        return contentHeight > layout.contentH;
    }

    private int scrollbarX() {
        return layout.contentX + layout.contentW + 3;
    }

    private void drawScrollbar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        if (!scrollable()) {
            return;
        }
        int x = scrollbarX();
        int y = layout.contentY;
        int h = layout.contentH;
        g.fill(x, y, x + 3, y + h, UiTheme.BORDER_SOFT);
        int thumbH = Math.max(14, h * h / Math.max(1, contentHeight));
        int max = maxScroll();
        int thumbY = y + (h - thumbH) * scroll / Math.max(1, max);
        boolean hover = mouseX >= x - 2 && mouseX < x + 5 && mouseY >= y && mouseY < y + h;
        g.fill(x, thumbY, x + 3, thumbY + thumbH,
                hover || draggingScrollbar ? UiTheme.ACCENT : UiTheme.alpha(UiTheme.ACCENT, 0x99));
    }

    private void updateScrollFromMouse(double mouseY) {
        int max = maxScroll();
        if (max <= 0) {
            return;
        }
        double frac = (mouseY - layout.contentY) / Math.max(1, layout.contentH);
        frac = Math.max(0.0D, Math.min(1.0D, frac));
        scroll = (int) Math.round(frac * max);
        applyScroll();
        onScroll();
    }

    private boolean isContentWidget(GuiEventListener listener) {
        if (listener == null) {
            return false;
        }
        for (int i = 0; i < contentItems.size(); i++) {
            if (contentItems.get(i).widget == listener) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- rendering

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xD10A0F12);
        int band = Math.min(36, Math.max(12, this.height / 5));
        g.fillGradient(0, 0, this.width, band, 0x77000000, 0x00000000);
        g.fillGradient(0, this.height - band, this.width, this.height, 0x00000000, 0x77000000);
    }

    private void drawPanel(GuiGraphicsExtractor g) {
        g.fill(layout.panelX + 2, layout.panelY + 3, layout.panelX + layout.panelW + 2,
                layout.panelY + layout.panelH + 3, UiTheme.SHADOW);
        g.fill(layout.panelX, layout.panelY, layout.panelX + layout.panelW, layout.panelY + layout.panelH,
                UiTheme.PANEL);
        if (showSidebar()) {
            g.fill(layout.panelX + 1, layout.panelY + UiLayout.TOPBAR_H + 1, layout.panelX + layout.sidebarW,
                    layout.panelY + layout.panelH - 1, UiTheme.BG);
            g.fill(layout.panelX + layout.sidebarW, layout.panelY + UiLayout.TOPBAR_H + 1,
                    layout.panelX + layout.sidebarW + 1, layout.panelY + layout.panelH - 1, UiTheme.BORDER_SOFT);
        }
        g.fill(layout.panelX + 1, layout.panelY + 1, layout.panelX + layout.panelW - 1,
                layout.panelY + UiLayout.TOPBAR_H, UiTheme.CARD);
        g.fill(layout.panelX + 1, layout.panelY + UiLayout.TOPBAR_H, layout.panelX + layout.panelW - 1,
                layout.panelY + UiLayout.TOPBAR_H + 1, UiTheme.BORDER_SOFT);
        UiDraw.border(g, layout.panelX, layout.panelY, layout.panelW, layout.panelH, UiTheme.BORDER);

        Font font = this.font;
        if (font != null) {
            int topH = UiLayout.TOPBAR_H;
            int ty = layout.panelY + (topH - font.lineHeight) / 2 + 1;
            int tx = layout.panelX + 8;
            UiIcons.draw(g, UiIcons.Icon.LOGO, tx, layout.panelY + (topH - UiIcons.SIZE) / 2, UiTheme.ACCENT);
            tx += 12;
            g.text(font, "ChatVoice", tx, ty, UiTheme.TEXT, false);
            tx += font.width("ChatVoice") + 8;
            g.fill(tx, layout.panelY + 6, tx + 1, layout.panelY + topH - 6, UiTheme.BORDER);
            tx += 6;

            int right = layout.panelX + layout.panelW - 28;
            if (ctx != null && ctx.controller != null) {
                String state = ctx.controller.engineStateLabel();
                String stateLabel = Component.translatable("chatvoice.engine.state." + state).getString();
                String pillLabel = Component.translatable("chatvoice.status.engine", stateLabel).getString();
                int pw = UiStatusPill.width(font, pillLabel, true);
                if (pw <= 150) {
                    int px = right - pw;
                    UiStatusPill.draw(g, font, pillLabel, px, layout.panelY + (topH - UiStatusPill.HEIGHT) / 2,
                            engineStateColor(state), true);
                    right = px - 6;
                }
            }
            String sectionTitle = section.label().getString();
            UiDraw.text(g, font, sectionTitle, tx, ty, UiTheme.TEXT2, Math.max(0, right - tx));
        }
        if (showSidebar() && font != null) {
            int hx = layout.sidebarX + (layout.compact ? 8 : 12);
            int maxW = layout.sidebarW - (layout.compact ? 14 : 20);
            for (GroupHeader header : groupHeaders) {
                String text = Component.translatable(header.key).getString().toUpperCase(Locale.ROOT);
                UiDraw.text(g, font, text, hx, header.y, UiTheme.MUTED, maxW);
            }
        }
    }

    public static int engineStateColor(String state) {
        if ("ready".equals(state)) {
            return UiTheme.ACCENT;
        }
        if ("starting".equals(state)) {
            return UiTheme.INFO;
        }
        if ("error".equals(state)) {
            return UiTheme.ERROR;
        }
        return UiTheme.MUTED;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        drawPanel(g);
        g.enableScissor(layout.contentX, layout.contentY, layout.contentX + layout.contentW,
                layout.contentY + layout.contentH);
        renderContent(g, mouseX, mouseY, partialTick);
        for (int i = 0; i < contentItems.size(); i++) {
            AbstractWidget w = contentItems.get(i).widget;
            if (w.visible) {
                w.extractRenderState(g, mouseX, mouseY, partialTick);
            }
        }
        g.disableScissor();
        // Chrome widgets (sidebar items, top bar close/back)
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        // Popup overlays above everything
        for (int i = 0; i < overlays.size(); i++) {
            UiOverlay o = overlays.get(i);
            if (o.isOpen()) {
                o.extractOverlay(g, mouseX, mouseY, partialTick);
            }
        }
        drawScrollbar(g, mouseX, mouseY);
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x();
        double my = event.y();
        boolean primary = event.button() == 1;
        if (primary && scrollable() && mx >= scrollbarX() - 2 && mx < scrollbarX() + 6
                && my >= layout.contentY && my < layout.contentY + layout.contentH) {
            draggingScrollbar = true;
            updateScrollFromMouse(my);
            return true;
        }
        UiOverlay open = openOverlay();
        if (open != null) {
            if (open.mouseClickedOverlay(event, doubleClick)) {
                return true;
            }
            open.closeOverlay();
        }
        if (inContent(mx, my)) {
            int gen = layoutGen;
            for (int i = contentItems.size() - 1; i >= 0; i--) {
                ContentItem it = contentItems.get(i);
                AbstractWidget w = it.widget;
                if (!w.visible) {
                    continue;
                }
                if (w.isMouseOver(mx, my)) {
                    boolean handled = w.mouseClicked(event, doubleClick);
                    if (layoutGen != gen) {
                        return true;
                    }
                    if (handled && w.shouldTakeFocusAfterInteraction()) {
                        setFocused(w);
                        if (primary) {
                            setDragging(true);
                        }
                    }
                    return true;
                }
            }
            setFocused(null);
            return true;
        }
        boolean handled = super.mouseClicked(event, doubleClick);
        if (!handled) {
            setFocused(null);
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingScrollbar = false;
        super.mouseReleased(event);
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingScrollbar) {
            updateScrollFromMouse(event.y());
            return true;
        }
        super.mouseDragged(event, dragX, dragY);
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        UiOverlay open = openOverlay();
        if (open != null) {
            open.scrollOverlay(mouseX, mouseY, scrollY);
            return true;
        }
        if (inContent(mouseX, mouseY)) {
            for (int i = contentItems.size() - 1; i >= 0; i--) {
                AbstractWidget w = contentItems.get(i).widget;
                if (w.visible && w.isMouseOver(mouseX, mouseY)
                        && w.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
                    return true;
                }
            }
            if (canScroll()) {
                scrollBy((int) Math.round(scrollY * -SCROLL_STEP));
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private static boolean isKey(KeyEvent event, int key, int keycode) {
        return event.key() == key || event.keycode() == keycode || event.input() == key
                || event.shortcutKey() == keycode;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        UiOverlay open = openOverlay();
        if (open != null) {
            if (event.isEscape()) {
                open.closeOverlay();
                return true;
            }
            if (open.keyPressedOverlay(event)) {
                return true;
            }
            if (event.isSelection()) {
                return true;
            }
            return false;
        }
        GuiEventListener focused = getFocused();
        boolean contentFocused = isContentWidget(focused);
        if (contentFocused && focused.keyPressed(event)) {
            return true;
        }
        if (event.isEscape()) {
            onClose();
            return true;
        }
        if (isKey(event, InputConstants.KEY_PAGEUP, InputConstants.KEYCODE_PAGEUP)) {
            scrollBy(-Math.max(24, layout.contentH - 16));
            return true;
        }
        if (isKey(event, InputConstants.KEY_PAGEDOWN, InputConstants.KEYCODE_PAGEDOWN)) {
            scrollBy(Math.max(24, layout.contentH - 16));
            return true;
        }
        if (isKey(event, InputConstants.KEY_HOME, InputConstants.KEYCODE_HOME) && contentFocused) {
            scrollBy(-contentHeight);
            return true;
        }
        if (isKey(event, InputConstants.KEY_END, InputConstants.KEYCODE_END) && contentFocused) {
            scrollBy(contentHeight);
            return true;
        }
        if (contentFocused && (event.isLeft() || event.isRight() || event.isUp() || event.isDown())) {
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        GuiEventListener focused = getFocused();
        if (isContentWidget(focused) && focused.keyReleased(event)) {
            return true;
        }
        return super.keyReleased(event);
    }

    @Override
    public void tick() {
        super.tick();
        onTick();
    }

    @Override
    protected void setInitialFocus() {
        if (initialFocus != null) {
            setFocused(initialFocus);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return parent != null && parent.isPauseScreen();
    }

    @Override
    public void onClose() {
        if (parent != null && minecraft != null) {
            minecraft.setScreenAndShow(parent);
        } else {
            super.onClose();
        }
    }
}
