package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.studio.VoiceStudioService;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.FolderPicker;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiErrorPanel;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Server profile ZIP export/import: settings only or with referenced custom voices. */
public final class ProfileBundleScreen extends BaseChatVoiceScreen {
    private static final int HEADER_H = 14;

    private String bundlePath;
    private boolean replaceProfile = true;
    private boolean overwriteVoices;
    private String lastSig = "";
    private int exportX;
    private int exportY;
    private int exportW;
    private int exportH;
    private int importX;
    private int importY;
    private int importW;
    private int importH;
    private int eHint1Y;
    private int eHint2Y;
    private int iPreviewY;
    private int statusY;
    private int statusH;
    private int statusKind;
    private String statusText = "";
    private UiTextBox pathBox;
    private UiButton exportSettingsButton;
    private UiButton exportVoicesButton;
    private UiButton browseButton;
    private UiButton previewButton;
    private UiButton importButton;
    private UiToggle replaceToggle;
    private UiToggle overwriteToggle;

    public ProfileBundleScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.PROFILES, Component.translatable("chatvoice.profiles.title"));
        this.bundlePath = ctx.voiceStudio.defaultBundlePath(true);
    }

    private VoiceStudioService studio() {
        return ctx.voiceStudio;
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private String pathOr(String typed, boolean withVoices) {
        String t = typed == null ? "" : typed.trim();
        return t.isEmpty() ? studio().defaultBundlePath(withVoices) : t;
    }

    private int linesH(Font font, String text, int maxW, int maxLines) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(maxLines, font.split(Component.literal(text), Math.max(16, maxW)).size()) * 10;
    }

    private String previewLine1(VoiceStudioService.BundleSnapshot b) {
        String dl = b.displayName.isEmpty() ? b.serverKey : b.displayName;
        return tr("chatvoice.profiles.preview_line1", dl + " (" + b.kind + ")", String.valueOf(b.playerCount),
                b.voiceIds.isEmpty() ? "-" : b.voiceIds.toString());
    }

    private String previewLine2(VoiceStudioService.BundleSnapshot b) {
        return tr("chatvoice.profiles.preview_line2", tr(b.serverExists ? "chatvoice.common.yes"
                : "chatvoice.common.no"), b.voiceConflicts.isEmpty() ? "-" : b.voiceConflicts.toString());
    }

    @Override
    protected void buildLayout() {
        VoiceStudioService.BundleSnapshot b = studio().bundle();
        Font font = this.font;
        int cw = contentW();
        boolean wide = layout.twoColumns();
        int colW = (cw - 8) / 2;
        int wE = wide ? colW : cw;
        int wI = wide ? colW : cw;
        int innerE = wE - 16;
        int innerI = wI - 16;

        // Export card geometry
        exportX = 0;
        exportY = HEADER_H;
        exportW = wE;
        String h1 = tr("chatvoice.profiles.hint1");
        String h2 = tr("chatvoice.profiles.hint2");
        int hh1 = linesH(font, h1, innerE, 2);
        int hh2 = linesH(font, h2, innerE, 2);
        eHint1Y = exportY + 20;
        eHint2Y = eHint1Y + hh1 + 2;
        int ePathY = eHint2Y + hh2 + 2;
        int eBtn1Y = ePathY + 18 + 4;
        int eBtn2Y = eBtn1Y + 18 + 4;
        exportH = eBtn2Y + 18 + 6 - exportY;

        // Import card geometry
        importX = wide ? colW + 8 : 0;
        importY = wide ? HEADER_H : exportY + exportH + 8;
        importW = wI;
        int iTog1Y = importY + 20;
        int iTog2Y = importY + 46;
        int iBtnY = importY + 74;
        iPreviewY = importY + 96;
        int previewH = 0;
        if (b.previewOk) {
            previewH += linesH(font, previewLine1(b), innerI, 2) + 2;
            previewH += linesH(font, previewLine2(b), innerI, 2);
            if (!b.voiceConflicts.isEmpty()) {
                previewH += 2 + linesH(font, tr("chatvoice.profiles.conflicts_warn", b.voiceConflicts.toString()),
                        innerI, 2);
            }
        }
        importH = iPreviewY + previewH + 6 - importY;

        int cardsBottom = wide ? HEADER_H + Math.max(exportH, importH) : importY + importH;

        // Status strip geometry
        if (b.busy) {
            statusText = tr("chatvoice.profiles.busy");
            statusKind = 1;
        } else if (!b.error.isEmpty()) {
            statusText = b.error;
            statusKind = 3;
        } else if (!b.message.isEmpty()) {
            statusText = b.message;
            statusKind = 2;
        } else {
            statusText = "";
            statusKind = 0;
        }
        if (statusKind == 3) {
            statusH = UiErrorPanel.height(font, statusText, cw);
        } else if (statusKind == 1 || statusKind == 2) {
            statusH = linesH(font, statusText, cw, 2);
        } else {
            statusH = 0;
        }
        statusY = cardsBottom + (statusH > 0 ? 8 : 0);
        setContentHeight(statusY + statusH + 4);

        // Export widgets
        int lx = exportX + 8;
        int browseW = Math.min(64, Math.max(42, innerE / 4));
        int fieldW = Math.max(40, innerE - browseW - 4);
        pathBox = new UiTextBox(font, 0, 0, fieldW, 18, Component.translatable("chatvoice.profiles.path"));
        pathBox.setMaxLength(512);
        pathBox.setHint(Component.translatable("chatvoice.profiles.path_hint"));
        pathBox.setValue(bundlePath);
        pathBox.setResponder(v -> bundlePath = v);
        addContent(pathBox, lx, ePathY);
        browseButton = addContent(new UiButton(0, 0, browseW, 18,
                Component.translatable("chatvoice.common.browse"), UiIcons.Icon.FOLDER, UiButton.Style.SECONDARY,
                () -> FolderPicker.openFile(tr("chatvoice.profiles.path"),
                        pathBox == null ? bundlePath : pathBox.getValue(), "zip")), lx + fieldW + 4, ePathY);
        exportSettingsButton = addContent(new UiButton(0, 0, innerE, 18,
                Component.translatable("chatvoice.profiles.export_settings"), UiIcons.Icon.EXPORT,
                UiButton.Style.SECONDARY, () -> studio().exportBundle(
                        pathOr(pathBox == null ? bundlePath : pathBox.getValue(), false), false)), lx, eBtn1Y);
        exportVoicesButton = addContent(new UiButton(0, 0, innerE, 18,
                Component.translatable("chatvoice.profiles.export_with_voices"), UiIcons.Icon.EXPORT,
                UiButton.Style.PRIMARY, () -> studio().exportBundle(
                        pathOr(pathBox == null ? bundlePath : pathBox.getValue(), true), true)), lx, eBtn2Y);

        // Import widgets
        int ix = importX + 8;
        replaceToggle = addContent(new UiToggle(0, 0, innerI, 24,
                Component.translatable(replaceProfile ? "chatvoice.profiles.replace_on"
                        : "chatvoice.profiles.replace_off"), null, () -> replaceProfile, () -> {
                    replaceProfile = !replaceProfile;
                    rebuildWidgets();
                }), ix, iTog1Y);
        overwriteToggle = addContent(new UiToggle(0, 0, innerI, 24,
                Component.translatable(overwriteVoices ? "chatvoice.profiles.overwrite_on"
                        : "chatvoice.profiles.overwrite_off"), null, () -> overwriteVoices, () -> {
                    overwriteVoices = !overwriteVoices;
                    rebuildWidgets();
                }), ix, iTog2Y);
        int bw = (innerI - 6) / 2;
        previewButton = addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.profiles.preview"),
                UiIcons.Icon.FOLDER, UiButton.Style.SECONDARY, () -> studio().previewBundle(
                        pathOr(pathBox == null ? bundlePath : pathBox.getValue(), true))), ix, iBtnY);
        importButton = addContent(new UiButton(0, 0, innerI - bw - 6, 18,
                Component.translatable("chatvoice.profiles.import"), UiIcons.Icon.IMPORT, UiButton.Style.PRIMARY,
                () -> studio().importBundle(pathOr(pathBox == null ? bundlePath : pathBox.getValue(), true),
                        replaceProfile, overwriteVoices)), ix + bw + 6, iBtnY);

        lastSig = signature();
        sync();
    }

    private String signature() {
        VoiceStudioService.BundleSnapshot b = studio().bundle();
        return replaceProfile + "|" + overwriteVoices + "|" + b.busy + "|" + b.message + "|"
                + b.error + "|" + b.previewPath + "|" + b.previewOk + "|" + b.serverKey + "|" + b.displayName + "|"
                + b.kind + "|" + b.playerCount + "|" + b.voiceIds + "|" + b.includesVoices + "|" + b.serverExists
                + "|" + b.voiceConflicts + "|" + b.lastExportedPath;
    }

    private void sync() {
        VoiceStudioService.BundleSnapshot b = studio().bundle();
        boolean busy = b.busy;
        boolean hasServer = !ctx.profiles.serverKey().isEmpty();
        if (exportSettingsButton != null) {
            exportSettingsButton.active = !busy && hasServer;
        }
        if (exportVoicesButton != null) {
            exportVoicesButton.active = !busy && hasServer;
        }
        if (browseButton != null) {
            browseButton.active = !busy;
        }
        if (previewButton != null) {
            previewButton.active = !busy;
        }
        if (importButton != null) {
            importButton.active = !busy;
        }
        if (replaceToggle != null) {
            replaceToggle.active = !busy;
        }
        if (overwriteToggle != null) {
            overwriteToggle.active = !busy;
        }
        if (pathBox != null) {
            pathBox.setEditable(!busy);
        }
    }

    @Override
    protected void onTick() {
        String picked = FolderPicker.takeResult();
        if (picked != null) {
            bundlePath = picked;
            if (pathBox != null) {
                pathBox.setValue(picked);
            }
        }
        if (!signature().equals(lastSig)) {
            rebuildWidgets();
            return;
        }
        sync();
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        int cw = contentW();
        String server = ctx.profiles.serverDisplayName();
        String header = tr("chatvoice.profiles.active", server == null || server.isEmpty() ? "-" : server);
        UiDraw.text(g, font, header, cx(0), cy(0), UiTheme.TEXT2, cw);
        if (font.width(header) > cw && mouseX >= cx(0) && mouseX < cx(cw) && mouseY >= cy(0) && mouseY < cy(0) + 11) {
            g.setTooltipForNextFrame(font, Component.literal(header), mouseX, mouseY);
        }

        // Export card
        UiCard.draw(g, cx(exportX), cy(exportY), exportW, exportH);
        UiDraw.text(g, font, tr("chatvoice.profiles.card.export"), cx(exportX) + 8, cy(exportY) + 4, UiTheme.TEXT,
                exportW - 16);
        g.fill(cx(exportX) + 8, cy(exportY) + 16, cx(exportX) + exportW - 8, cy(exportY) + 17, UiTheme.BORDER_SOFT);
        drawWrappedTooltip(g, font, tr("chatvoice.profiles.hint1"), cx(exportX + 8), cy(eHint1Y), UiTheme.TEXT2,
                exportW - 16, 2, mouseX, mouseY);
        drawWrappedTooltip(g, font, tr("chatvoice.profiles.hint2"), cx(exportX + 8), cy(eHint2Y), UiTheme.TEXT2,
                exportW - 16, 2, mouseX, mouseY);

        // Import card
        UiCard.draw(g, cx(importX), cy(importY), importW, importH);
        UiDraw.text(g, font, tr("chatvoice.profiles.card.import"), cx(importX) + 8, cy(importY) + 4, UiTheme.TEXT,
                importW - 16);
        g.fill(cx(importX) + 8, cy(importY) + 16, cx(importX) + importW - 8, cy(importY) + 17, UiTheme.BORDER_SOFT);
        VoiceStudioService.BundleSnapshot b = studio().bundle();
        if (b.previewOk) {
            int innerI = importW - 16;
            int py = iPreviewY;
            int h = drawWrappedTooltip(g, font, previewLine1(b), cx(importX + 8), cy(py), UiTheme.TEXT2, innerI, 2,
                    mouseX, mouseY);
            py += h + 2;
            h = drawWrappedTooltip(g, font, previewLine2(b), cx(importX + 8), cy(py), UiTheme.TEXT2, innerI, 2,
                    mouseX, mouseY);
            py += h;
            if (!b.voiceConflicts.isEmpty()) {
                py += 2;
                drawWrappedTooltip(g, font, tr("chatvoice.profiles.conflicts_warn", b.voiceConflicts.toString()),
                        cx(importX + 8), cy(py), UiTheme.WARN, innerI, 2, mouseX, mouseY);
            }
        }

        // Status strip
        if (statusH > 0) {
            if (statusKind == 3) {
                UiErrorPanel.draw(g, font, statusText, cx(0), cy(statusY), cw);
            } else {
                int color = statusKind == 1 ? UiTheme.INFO : UiTheme.ACCENT;
                drawWrappedTooltip(g, font, statusText, cx(0), cy(statusY), color, cw, 2, mouseX, mouseY);
            }
        }
    }

    private int drawWrappedTooltip(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color,
                                  int maxW, int maxLines, int mouseX, int mouseY) {
        int h = UiDraw.wrapped(g, font, text, x, y, color, maxW, maxLines);
        if (text != null && !text.isEmpty() && font.split(Component.literal(text), Math.max(16, maxW)).size() > maxLines
                && mouseX >= x && mouseX < x + maxW && mouseY >= y && mouseY < y + Math.max(h, 10)) {
            g.setTooltipForNextFrame(font, Component.literal(text), mouseX, mouseY);
        }
        return h;
    }
}
