package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.runtime.GpuPolicy;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiDropdown;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiInfoMarker;
import dev.chatvoice.fabric.ui.design.UiKeyValueRow;
import dev.chatvoice.fabric.ui.design.UiSection;
import dev.chatvoice.fabric.ui.design.UiSegmented;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTheme;
import dev.chatvoice.fabric.ui.design.UiToggle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Engine page: backend/device choice, engine state, paths and test controls. */
public final class EngineScreen extends BaseChatVoiceScreen {
    private static final String[] DEVICES = new String[] {"auto", "cuda", "vulkan", "cpu"};
    private static final int CARD1_H = 140;
    private static final int ROW_STEP = 12;

    private UiButton testButton;
    private UiButton startButton;
    private UiButton openDataButton;
    private UiButton exportButton;
    private UiDropdown<String> gpuDropdown;
    private int card2Y;
    private int card2H;
    private volatile String diagMessage = "";

    public EngineScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.ENGINE, Component.translatable("chatvoice.engine.title"));
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private int wrappedHeight(Font font, String text, int maxW) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(2, font.split(Component.literal(text), Math.max(16, maxW)).size()) * 10;
    }

    private static String[] availableDevices() {
        return GpuPolicy.cudaAllowed() ? DEVICES : new String[] {"auto", "vulkan", "cpu"};
    }

    private static String currentDevice(UiContext ctx) {
        String cur = ctx.config.device == null ? "" : ctx.config.device.trim();
        for (String d : availableDevices()) {
            if (d.equalsIgnoreCase(cur)) {
                return d;
            }
        }
        return "auto";
    }

    private int diagnosticsHeight(Font font, int innerW) {
        int hintH = wrappedHeight(font, tr("chatvoice.engine.hint1"), innerW)
                + wrappedHeight(font, tr("chatvoice.engine.hint2"), innerW);
        return 71 + 70 + hintH + 10 + 6;
    }

    private static String fmtBytes(long bytes) {
        if (bytes < 0L) {
            return "-";
        }
        if (bytes >= 1073741824L) {
            return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0D);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0D);
    }

    private GpuPolicy.GpuDevice activeGpu() {
        String selected = ctx.config.gpu == null ? "" : ctx.config.gpu.trim();
        if (!selected.isEmpty()) {
            GpuPolicy.GpuDevice d = GpuPolicy.findDevice(selected);
            if (d != null && d.supportedForGpu()) {
                return d;
            }
        }
        String preferred = GpuPolicy.preferredVulkanDevice();
        GpuPolicy.GpuDevice d = GpuPolicy.findDevice(preferred);
        if (d != null && d.supportedForGpu()) {
            return d;
        }
        List<GpuPolicy.GpuDevice> list = GpuPolicy.eligibleGpuDevices();
        return list.isEmpty() ? null : list.get(0);
    }

    private GpuPolicy.GpuDevice blockedGpu() {
        for (GpuPolicy.GpuDevice d : GpuPolicy.gpuDevices()) {
            if (!d.supportedForGpu()) {
                return d;
            }
        }
        return null;
    }

    private String gpuSummary() {
        GpuPolicy.GpuDevice d = activeGpu();
        String value;
        if (d == null) {
            GpuPolicy.GpuDevice blocked = blockedGpu();
            if (blocked != null) {
                String label = blocked.description.isEmpty() ? blocked.name : blocked.description;
                return tr("chatvoice.engine.gpu_blocked", label, Long.toString(Math.round(blocked.totalMB)));
            }
            value = tr("chatvoice.engine.gpu_none");
        } else {
            value = d.description.isEmpty() ? d.name : d.description;
            if (d.totalMB > 0.0D) {
                value += " (" + d.name + ", " + Math.round(d.freeMB) + "/" + Math.round(d.totalMB) + " MB)";
            } else {
                value += " (" + d.name + ")";
            }
        }
        return tr("chatvoice.engine.gpu_summary", value);
    }

    private String diskSummary() {
        long free = -1L;
        try {
            Path dir = ctx.config.storage().dataDir();
            Files.createDirectories(dir);
            free = Files.getFileStore(dir).getUsableSpace();
        } catch (Throwable ignored) {
            // shown as unknown
        }
        long need = ctx.modelManager.manifestTotalBytes();
        return tr("chatvoice.engine.disk_summary", fmtBytes(free), fmtBytes(need));
    }

    private String gpuWarning() {
        GpuPolicy.GpuDevice d = activeGpu();
        if (d == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (d.lowFreeVram()) {
            sb.append(tr("chatvoice.engine.warn_low_vram", d.description.isEmpty() ? d.name : d.description,
                    Long.toString(Math.round(d.freeMB)), Long.toString(Math.round(d.totalMB))));
        }
        if (d.integrated()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(tr("chatvoice.engine.warn_integrated"));
        }
        return sb.toString();
    }

    private String engineErrorSummary() {
        String detail = ctx.controller.lastErrorDetail();
        return detail == null || detail.isEmpty() ? "" : tr("chatvoice.engine.last_error", detail);
    }

    @Override
    protected void buildLayout() {
        int cw = contentW();
        Font font = this.font;
        card2Y = CARD1_H + 8;
        card2H = diagnosticsHeight(font, cw - 16);
        setContentHeight(card2Y + card2H + 8 + 18 + 4);
        int x = 8;
        int w = cw - 16;
        List<UiSegmented.Option<String>> devOpts = new ArrayList<UiSegmented.Option<String>>();
        for (String d : availableDevices()) {
            devOpts.add(new UiSegmented.Option<String>(d, "auto".equals(d)
                    ? Component.translatable("chatvoice.engine.device_auto")
                    : Component.literal(d.toUpperCase(java.util.Locale.ROOT))));
        }
        addContent(new UiSegmented<String>(0, 0, w, 18, devOpts, () -> currentDevice(ctx), v -> {
            ctx.config.device = v;
            ctx.config.gpu = "";
            ctx.config.save();
            ctx.controller.clearSessionDeviceOverride();
            ctx.controller.applyDeviceChange();
            rebuildWidgets();
        }), x, 30);
        int labelW = this.font == null ? 84 : this.font.width(tr("chatvoice.engine.device_label"));
        addContent(new UiInfoMarker(0, 0, Component.translatable("chatvoice.engine.device_hint")),
                Math.min(x + labelW + 4, x + w - 10), 19);
        List<UiDropdown.Option<String>> gpuOpts = new ArrayList<UiDropdown.Option<String>>();
        gpuOpts.add(new UiDropdown.Option<String>("", Component.translatable("chatvoice.engine.gpu_auto")));
        for (GpuPolicy.GpuDevice gd : GpuPolicy.eligibleGpuDevices()) {
            gpuOpts.add(new UiDropdown.Option<String>(gd.name, Component.literal(gd.label())));
        }
        gpuDropdown = addContent(new UiDropdown<String>(0, 0, w, 18, gpuOpts,
                () -> ctx.config.gpu == null ? "" : ctx.config.gpu.trim(), v -> {
                    ctx.config.gpu = v == null ? "" : v.trim();
                    if (ctx.config.gpu.isEmpty()) {
                        ctx.config.device = "auto";
                    } else {
                        String l = ctx.config.gpu.toLowerCase(java.util.Locale.ROOT);
                        ctx.config.device = l.startsWith("vulkan") ? "vulkan"
                                : (l.startsWith("cuda") ? "cuda" : "cpu");
                    }
                    ctx.config.save();
                    ctx.controller.clearSessionDeviceOverride();
                    ctx.controller.applyDeviceChange();
                    rebuildWidgets();
                }), x, 62);
        int gpuLabelW = this.font == null ? 130 : this.font.width(tr("chatvoice.engine.gpu_label"));
        addContent(new UiInfoMarker(0, 0, Component.translatable("chatvoice.engine.gpu_hint")),
                Math.min(x + gpuLabelW + 4, x + w - 10), 51);
        addContent(new UiToggle(0, 0, w, 26,
                Component.translatable(ctx.config.speechEnabled ? "chatvoice.button.speech_on"
                        : "chatvoice.button.speech_off"),
                Component.translatable("chatvoice.overview.speech_desc"),
                () -> ctx.config.speechEnabled, () -> {
                    ctx.controller.toggleSpeech();
                    rebuildWidgets();
                }), x, 86);
        int bw = (w - 6) / 2;
        testButton = addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.button.test"),
                UiIcons.Icon.AUDIO, UiButton.Style.SECONDARY, () -> ctx.controller.playTestPhrase()), x, 116);
        startButton = addContent(new UiButton(0, 0, w - bw - 6, 18, Component.translatable("chatvoice.engine.start"),
                UiIcons.Icon.PLAY, UiButton.Style.PRIMARY, () -> {
                    ctx.controller.startEngine();
                    rebuildWidgets();
                }), x + bw + 6, 116);
        int btnW = (w - 6) / 2;
        openDataButton = addContent(new UiButton(0, 0, btnW, 18,
                Component.translatable("chatvoice.engine.open_data"), UiIcons.Icon.FOLDER,
                UiButton.Style.SECONDARY, () -> dev.chatvoice.fabric.runtime.DesktopActions.openFolder(
                        ctx.config.storage().dataDir())), x, card2Y + card2H + 8);
        exportButton = addContent(new UiButton(0, 0, w - btnW - 6, 18,
                Component.translatable("chatvoice.engine.export_diag"), UiIcons.Icon.EXPORT,
                UiButton.Style.SECONDARY, this::exportDiagnostics), x + btnW + 6, card2Y + card2H + 8);
        sync();
    }

    private void exportDiagnostics() {
        diagMessage = tr("chatvoice.engine.exporting");
        final UiContext c = ctx;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Path z = dev.chatvoice.fabric.runtime.DiagnosticsExporter.export(c.config, c.hardwareProbe,
                            c.controller);
                    diagMessage = tr("chatvoice.engine.exported", z.getFileName().toString());
                    dev.chatvoice.fabric.runtime.DesktopActions.openFolder(z.getParent());
                } catch (Throwable e) {
                    String m = e.getMessage() == null ? e.toString() : e.getMessage();
                    diagMessage = tr("chatvoice.engine.export_failed", m);
                }
            }
        }, "ChatVoice-Diagnostics");
        t.setDaemon(true);
        t.start();
    }

    private void sync() {
        if (startButton != null) {
            String state = ctx.controller.engineStateLabel();
            startButton.active = "stopped".equals(state) || "error".equals(state);
        }
    }

    @Override
    protected void onTick() {
        sync();
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        int cw = contentW();
        // Card 1: engine control
        int x = cx(0);
        int y = cy(0);
        UiCard.draw(g, x, y, cw, CARD1_H);
        String state = ctx.controller.engineStateLabel();
        String pill = Component.translatable("chatvoice.engine.state." + state).getString();
        int maxPill = Math.max(40, cw - 16 - 100);
        int pillW = Math.min(maxPill, UiStatusPill.width(font, pill, true));
        UiStatusPill.draw(g, font, pill, x + cw - 8 - pillW, y + 3, engineStateColor(state), true, maxPill);
        UiDraw.text(g, font, tr("chatvoice.engine.title"), x + 8, y + 4, UiTheme.TEXT, cw - 16 - pillW - 8);
        g.fill(x + 8, y + 16, x + cw - 8, y + 17, UiTheme.BORDER_SOFT);
        UiDraw.text(g, font, tr("chatvoice.engine.device_label"), x + 8, y + 20, UiTheme.TEXT2, cw - 16);
        UiDraw.text(g, font, tr("chatvoice.engine.gpu_label"), x + 8, y + 52, UiTheme.TEXT2, cw - 16);

        // Card 2: diagnostics
        int x2 = cx(0);
        int y2 = cy(card2Y);
        UiCard.draw(g, x2, y2, cw, card2H);
        UiDraw.text(g, font, tr("chatvoice.engine.card.diag"), x2 + 8, y2 + 4, UiTheme.TEXT, cw - 16);
        g.fill(x2 + 8, y2 + 16, x2 + cw - 8, y2 + 17, UiTheme.BORDER_SOFT);
        int innerX = x2 + 8;
        int innerW = cw - 16;
        String host = ctx.config.hostExe == null || ctx.config.hostExe.isEmpty() ? "-" : ctx.config.hostExe;
        String ipc = ctx.config.ipcDll == null || ctx.config.ipcDll.isEmpty() ? "-" : ctx.config.ipcDll;
        String logs = ctx.config.logDir == null || ctx.config.logDir.isEmpty() ? "-" : ctx.config.logDir;
        String model = ctx.config.talker == null || ctx.config.talker.isEmpty() ? "-" : ctx.config.talker;
        String[] labels = new String[] {
                tr("chatvoice.engine.host_label"), tr("chatvoice.engine.ipc_label"),
                tr("chatvoice.engine.logs_label"), tr("chatvoice.engine.model_label")
        };
        String[] values = new String[] {host, ipc, logs, model};
        for (int i = 0; i < labels.length; i++) {
            UiKeyValueRow.draw(g, font, labels[i], values[i], innerX, y2 + 21 + i * ROW_STEP, innerW, mouseX, mouseY);
        }
        int hy = y2 + 71;
        hy += UiDraw.wrapped(g, font, gpuSummary(), innerX, hy, UiTheme.TEXT2, innerW, 2);
        hy += UiDraw.wrapped(g, font, diskSummary(), innerX, hy, UiTheme.TEXT2, innerW, 1);
        String memWarning = gpuWarning();
        if (!memWarning.isEmpty()) {
            hy += UiDraw.wrapped(g, font, memWarning, innerX, hy, UiTheme.WARN, innerW, 2);
        }
        String engineErr = engineErrorSummary();
        if (!engineErr.isEmpty()) {
            hy += UiDraw.wrapped(g, font, engineErr, innerX, hy, UiTheme.ERROR, innerW, 2);
        }
        hy += UiDraw.wrapped(g, font, tr("chatvoice.engine.hint1"), innerX, hy, UiTheme.MUTED, innerW, 2);
        hy += UiDraw.wrapped(g, font, tr("chatvoice.engine.hint2"), innerX, hy, UiTheme.MUTED, innerW, 2);
        String dm = diagMessage;
        if (dm != null && !dm.isEmpty()) {
            int color = dm.endsWith(".zip") ? UiTheme.ACCENT : UiTheme.TEXT2;
            UiDraw.wrapped(g, font, dm, innerX, hy, color, innerW, 1);
        }
    }
}
