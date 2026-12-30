package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiConfirm;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDivider;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiDropdown;
import dev.chatvoice.fabric.ui.design.UiErrorPanel;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiKeyValueRow;
import dev.chatvoice.fabric.ui.design.UiListWidget;
import dev.chatvoice.fabric.ui.design.UiProgressBar;
import dev.chatvoice.fabric.ui.design.UiSavedIndicator;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Dev-only kitchen sink screen for the design system (-Dchatvoice.uiPreview=true). */
public final class UiPreviewScreen extends BaseChatVoiceScreen {
    private boolean speechOn = true;
    private boolean echoOn = false;
    private String device = "auto";
    private String language = "russian";
    private String selectedItem = "item-2";
    private String typed = "";
    private final UiConfirm confirm = new UiConfirm();
    private final UiSavedIndicator saved = new UiSavedIndicator();
    private final List<String> rows = new ArrayList<String>(Arrays.asList(
            "serena", "vivian", "uncle_fu", "ryan", "aiden", "ono_anna", "sohee", "eric", "dylan"));
    private UiTextBox nameBox;

    public UiPreviewScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.OVERVIEW, Component.literal("UI kit preview"));
    }

    private static final int CARD_INFO_Y = 0;
    private static final int CARD_INFO_H = 58;
    private static final int CARD_BUTTONS_Y = 66;
    private static final int CARD_BUTTONS_H = 50;
    private static final int CARD_TOGGLES_Y = 124;
    private static final int CARD_TOGGLES_H = 62;
    private static final int CARD_CONTROLS_Y = 194;
    private static final int CARD_CONTROLS_H = 96;
    private static final int CARD_LIST_Y = 298;
    private static final int CARD_LIST_H = 76;
    private static final int CARD_MISC_Y = 382;
    private static final int CARD_MISC_H = 72;
    private static final int TOTAL_H = 462;

    @Override
    protected void buildLayout() {
        int w = contentW();
        int inner = w - 16;

        int y = CARD_BUTTONS_Y + 13;
        int bw = Math.min(68, (inner - 3 * 4) / 4);
        addContent(new UiButton(0, 0, bw, 16, Component.literal("Primary"), UiIcons.Icon.PLAY, UiButton.Style.PRIMARY,
                () -> typed = "primary"), 8, y);
        addContent(new UiButton(0, 0, bw, 16, Component.literal("Secondary"), UiIcons.Icon.REFRESH,
                UiButton.Style.SECONDARY, () -> typed = "secondary"), 8 + bw + 4, y);
        addContent(new UiButton(0, 0, bw, 16, Component.literal("Danger"), UiIcons.Icon.TRASH,
                UiButton.Style.DESTRUCTIVE, () -> {
                    if (confirm.confirm("preview")) {
                        saved.markSaved();
                    }
                }), 8 + (bw + 4) * 2, y);
        addContent(new UiButton(0, 0, inner - (bw + 4) * 3, 16, Component.literal("Ghost"), UiIcons.Icon.INFO,
                UiButton.Style.GHOST, () -> confirm.clear()), 8 + (bw + 4) * 3, y);
        UiButton disabled = addContent(new UiButton(0, 0, bw, 16, Component.literal("Disabled"), null,
                UiButton.Style.SECONDARY, null), 8, y + 20);
        disabled.active = false;

        addContent(new UiToggle(0, 0, inner, 26, Component.literal("Speech enabled"),
                Component.literal("Speak incoming chat messages"), () -> speechOn, () -> speechOn = !speechOn), 8,
                CARD_TOGGLES_Y + 14);
        addContent(new UiToggle(0, 0, inner, 26, Component.literal("Hear own chat"),
                Component.literal("Also speak messages you send"), () -> echoOn, () -> echoOn = !echoOn), 8,
                CARD_TOGGLES_Y + 14 + 28);

        addContent(new UiSegmented<String>(0, 0, inner, 18, Arrays.asList(
                new UiSegmented.Option<String>("auto", Component.literal("Auto")),
                new UiSegmented.Option<String>("cuda", Component.literal("CUDA")),
                new UiSegmented.Option<String>("cpu", Component.literal("CPU"))),
                () -> device, v -> device = v), 8, CARD_CONTROLS_Y + 13);

        addContent(new UiDropdown<String>(0, 0, inner, 18, Arrays.asList(
                new UiDropdown.Option<String>("russian", Component.literal("Russian")),
                new UiDropdown.Option<String>("english", Component.literal("English")),
                new UiDropdown.Option<String>("auto", Component.literal("Auto")),
                new UiDropdown.Option<String>("german", Component.literal("German")),
                new UiDropdown.Option<String>("french", Component.literal("French")),
                new UiDropdown.Option<String>("spanish", Component.literal("Spanish")),
                new UiDropdown.Option<String>("italian", Component.literal("Italian")),
                new UiDropdown.Option<String>("portuguese", Component.literal("Portuguese")),
                new UiDropdown.Option<String>("japanese", Component.literal("Japanese")),
                new UiDropdown.Option<String>("korean", Component.literal("Korean")),
                new UiDropdown.Option<String>("chinese", Component.literal("Chinese"))),
                () -> language, v -> language = v), 8, CARD_CONTROLS_Y + 35);

        nameBox = new UiTextBox(this.font, 0, 0, inner, 18, Component.literal("Name"));
        nameBox.setMaxLength(64);
        nameBox.setHint(Component.literal("Type a name..."));
        nameBox.setValue(typed);
        nameBox.setResponder(s -> typed = s);
        addContent(nameBox, 8, CARD_CONTROLS_Y + 57);
        initialFocus = null;

        addContent(new UiListWidget<String>(0, 0, inner, CARD_LIST_H - 16, 14, () -> rows,
                item -> item.equals(selectedItem), item -> {
                    selectedItem = item;
                    rebuildWidgets();
                }, (g, font, item, rx, ry, rowW, rowH, selected, hovered) -> {
                    if (font == null) {
                        return;
                    }
                    g.text(font, item, rx, ry + (rowH - font.lineHeight) / 2 + 1,
                            selected ? UiTheme.TEXT : UiTheme.TEXT2, false);
                    if (item.equals("serena")) {
                        int pw = UiStatusPill.width(font, "default", false);
                        UiStatusPill.draw(g, font, "default", rx + rowW - pw - 2, ry + (rowH - 12) / 2,
                                UiTheme.ACCENT, false);
                    }
                }, Component.literal("No items")), 8, CARD_LIST_Y + 13);

        setContentHeight(TOTAL_H);
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int w = contentW();
        int inner = w - 16;
        var font = this.font;
        if (font == null) {
            return;
        }

        UiCard.draw(g, cx(0), cy(CARD_INFO_Y), w, CARD_INFO_H);
        UiCard.header(g, font, Component.literal("Overview card"), cx(8), cy(CARD_INFO_Y + 5), inner);
        UiDraw.text(g, font, "UiTheme + UiIcons + pills + key/value rows", cx(8), cy(CARD_INFO_Y + 18),
                UiTheme.TEXT2, inner);
        int px = cx(8);
        int py = cy(CARD_INFO_Y + 30);
        px += UiStatusPill.draw(g, font, "ready", px, py, UiTheme.ACCENT, true) + 4;
        px += UiStatusPill.draw(g, font, "starting", px, py, UiTheme.INFO, true) + 4;
        px += UiStatusPill.draw(g, font, "error", px, py, UiTheme.ERROR, true) + 4;
        px += UiStatusPill.draw(g, font, "paused", px, py, UiTheme.TEXT2, true) + 4;
        boolean savedVisible = saved.visible();
        if (!savedVisible && px + 46 < cx(w - 8)) {
            UiStatusPill.draw(g, font, "saved", px, py, UiTheme.ACCENT, false);
        }
        UiKeyValueRow.draw(g, font, "Engine: state", "ready | CUDA0 | 27 voices", cx(8), cy(CARD_INFO_Y + 45),
                inner, mouseX, mouseY);

        UiCard.draw(g, cx(0), cy(CARD_BUTTONS_Y), w, CARD_BUTTONS_H);
        UiCard.header(g, font, Component.literal("Buttons"), cx(8), cy(CARD_BUTTONS_Y + 5), inner);
        if (confirm.isArmed("preview")) {
            UiDraw.text(g, font, "Press Danger again to confirm (4s window)", cx(8), cy(CARD_BUTTONS_Y + 39),
                    UiTheme.ERROR, inner);
        } else if (saved.draw(g, font, cx(w - 8), cy(CARD_BUTTONS_Y + 5), "Saved")) {
            // drawn in the card header row while fading out
        }

        UiCard.draw(g, cx(0), cy(CARD_TOGGLES_Y), w, CARD_TOGGLES_H);
        UiCard.header(g, font, Component.literal("Toggles"), cx(8), cy(CARD_TOGGLES_Y + 5), inner);

        UiCard.draw(g, cx(0), cy(CARD_CONTROLS_Y), w, CARD_CONTROLS_H);
        UiCard.header(g, font, Component.literal("Segmented + dropdown + text box"), cx(8), cy(CARD_CONTROLS_Y + 5),
                inner);
        UiDraw.text(g, font, "device = " + device + ", language = " + language + ", typed = \"" + typed + "\"",
                cx(8), cy(CARD_CONTROLS_Y + 80), UiTheme.MUTED, inner);

        UiCard.draw(g, cx(0), cy(CARD_LIST_Y), w, CARD_LIST_H);
        UiCard.header(g, font, Component.literal("List (wheel + arrows)"), cx(8), cy(CARD_LIST_Y + 1), inner);
        UiDivider.draw(g, cx(8), cy(CARD_LIST_Y + CARD_LIST_H - 2), inner);

        UiCard.draw(g, cx(0), cy(CARD_MISC_Y), w, CARD_MISC_H);
        UiCard.header(g, font, Component.literal("Progress + error + empty"), cx(8), cy(CARD_MISC_Y + 5), inner);
        UiProgressBar.draw(g, cx(8), cy(CARD_MISC_Y + 18), inner, 6, 0.63D, UiTheme.INFO);
        UiDraw.text(g, font, "SHA-256: 63% (674.1 / 1068.0 MB)", cx(8), cy(CARD_MISC_Y + 27), UiTheme.TEXT2, inner);
        UiErrorPanel.draw(g, font, "Example error panel: Host did not respond in 5 s.", cx(8),
                cy(CARD_MISC_Y + 40), inner);
    }
}
