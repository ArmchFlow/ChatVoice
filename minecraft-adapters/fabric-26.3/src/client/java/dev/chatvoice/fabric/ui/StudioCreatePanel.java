package dev.chatvoice.fabric.ui;

import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.fabric.studio.VoiceStudioService;
import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.FolderPicker;
import dev.chatvoice.fabric.ui.design.UiButton;
import dev.chatvoice.fabric.ui.design.UiCard;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiDraw;
import dev.chatvoice.fabric.ui.design.UiIcons;
import dev.chatvoice.fabric.ui.design.UiProgressBar;
import dev.chatvoice.fabric.ui.design.UiStatusPill;
import dev.chatvoice.fabric.ui.design.UiTextBox;
import dev.chatvoice.fabric.ui.design.UiTextArea;
import dev.chatvoice.fabric.ui.design.UiTheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * Reusable Voice Studio creation flow: source WAV + metrics, voice profile (name + multiline
 * transcript + ASR) and create/result cards. Rights are auto-confirmed and the source WAV is
 * never kept, so there are no extra toggles. Used by VoiceCreateScreen.
 */
public final class StudioCreatePanel {
    private static final int PROFILE_H = 170;
    private static final int GAP = 8;

    private static final class Card {
        final int x;
        final int y;
        final int w;
        final int h;

        Card(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    private final UiContext ctx;
    private Card cardA;
    private Card cardB;
    private Card cardD;
    private int totalH;
    private UiTextBox pathBox;
    private UiTextBox nameBox;
    private UiTextArea transcriptBox;
    private UiButton browseButton;
    private UiButton checkButton;
    private UiButton resetButton;
    private UiButton asrButton;
    private UiButton createButton;
    private UiButton testButton;
    private String pathText = "";
    private String nameText = "";
    private String transcriptText = "";
    private boolean awaitingAsr;
    private String lastAsrSuggestion = "";
    private String lastSig = "";

    public StudioCreatePanel(UiContext ctx) {
        this.ctx = ctx;
    }

    public int height() {
        return totalH;
    }

    public int cardCount() {
        return 3;
    }

    private VoiceStudioService studio() {
        return ctx.voiceStudio;
    }

    private String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private static String fmt(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }

    private static String pct(double ratio) {
        return String.valueOf(Math.round(ratio * 100.0D));
    }

    private int lines(Font font, String text, int maxW) {
        if (font == null || text == null || text.isEmpty()) {
            return 0;
        }
        return Math.min(2, font.split(Component.literal(text), Math.max(16, maxW)).size());
    }

    private String metricsLine1(VoiceStudioService.StudioSnapshot s) {
        return tr("chatvoice.studio.metrics1", fmt(s.durationSec, 2), String.valueOf(Math.round(s.sampleRate)),
                fmt(s.peak, 2), fmt(s.rms, 3));
    }

    private String metricsLine2(VoiceStudioService.StudioSnapshot s) {
        return tr("chatvoice.studio.metrics2", pct(s.silenceRatio) + "%", pct(s.clippingRatio) + "%",
                tr(s.validationOk ? "chatvoice.studio.metrics_ok" : "chatvoice.studio.metrics_bad"));
    }

    private String issuesText(VoiceStudioService.StudioSnapshot s) {
        if (s.issues.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.issues.get(0));
        if (s.issues.size() > 1) {
            sb.append(" (+").append(s.issues.size() - 1).append(')');
        }
        return sb.toString();
    }

    private int sourceCardHeight(VoiceStudioService.StudioSnapshot s, Font font, int innerW) {
        int h = 65;
        if (s.durationSec > 0.0D) {
            h += lines(font, metricsLine1(s), innerW) * 10;
            h += lines(font, metricsLine2(s), innerW) * 10;
            h += lines(font, issuesText(s), innerW) * 10;
        } else {
            h += lines(font, tr("chatvoice.studio.status_idle"), innerW) * 10;
        }
        if (s.trimmed) {
            h += lines(font, tr("chatvoice.studio.trimmed"), innerW) * 10;
        }
        h += lines(font, tr("chatvoice.studio.record_hint"), innerW) * 10;
        return h + 6;
    }

    private String status1(VoiceStudioService.StudioSnapshot s) {
        if (s.busy()) {
            if (s.phase == VoiceStudioService.Phase.CONVERTING) {
                return tr("chatvoice.studio.converting");
            }
            if (s.phase == VoiceStudioService.Phase.VALIDATING) {
                return tr("chatvoice.studio.validating");
            }
            if (s.phase == VoiceStudioService.Phase.TRANSCRIBING) {
                return tr("chatvoice.studio.transcribing");
            }
            if (s.startingEngine) {
                return tr("chatvoice.studio.starting_engine");
            }
            return tr("chatvoice.studio.extracting");
        }
        if (!s.errorMessage.isEmpty()) {
            String code = s.errorCode == null || s.errorCode.isEmpty() ? ""
                    : tr("chatvoice.studio.error_code", s.errorCode);
            return tr("chatvoice.studio.error", code, s.errorMessage);
        }
        if (s.phase == VoiceStudioService.Phase.CREATED) {
            return tr("chatvoice.studio.created", s.createdDisplayName, s.createdVoiceId,
                    String.valueOf(s.createdFrames), fmt(s.extractMs, 0));
        }
        if (s.phase == VoiceStudioService.Phase.VALIDATED) {
            return tr("chatvoice.studio.status_validated");
        }
        return tr("chatvoice.studio.inbox", studio().inboxPath());
    }

    private String status2(VoiceStudioService.StudioSnapshot s) {
        if (s.busy() || !s.errorMessage.isEmpty()) {
            return "";
        }
        if (s.phase == VoiceStudioService.Phase.CREATED) {
            if (!s.message.isEmpty()) {
                return s.message;
            }
            return tr("chatvoice.studio.status_created");
        }
        if (s.phase == VoiceStudioService.Phase.VALIDATED) {
            return tr("chatvoice.studio.inbox", studio().inboxPath());
        }
        if (studio().asr().isAvailable()) {
            return "";
        }
        return tr("chatvoice.studio.asr_paths", studio().asr().expectedExePath(),
                studio().asr().expectedModelPath());
    }

    private int statusColor(VoiceStudioService.StudioSnapshot s) {
        if (s.busy()) {
            return UiTheme.INFO;
        }
        if (!s.errorMessage.isEmpty()) {
            return UiTheme.ERROR;
        }
        if (s.phase == VoiceStudioService.Phase.CREATED || s.phase == VoiceStudioService.Phase.VALIDATED) {
            return UiTheme.ACCENT;
        }
        return UiTheme.TEXT2;
    }

    private int createCardHeight(VoiceStudioService.StudioSnapshot s, Font font, int innerW) {
        int h = 67;
        h += lines(font, status1(s), innerW) * 10;
        h += lines(font, status2(s), innerW) * 10;
        if (s.busy()) {
            h += 8;
        }
        return h + 6;
    }

    private String signature(VoiceStudioService.StudioSnapshot s) {
        return s.phase + "|" + s.validationOk + "|" + s.trimmed + "|" + s.durationSec + "|" + s.sampleRate
                + "|" + s.peak + "|" + s.rms
                + "|" + s.silenceRatio + "|" + s.clippingRatio + "|" + s.issues + "|" + s.transcriptSuggestion + "|"
                + s.createdVoiceId + "|" + s.createdDisplayName + "|" + s.createdFrames + "|" + s.extractMs + "|"
                + s.message + "|" + s.errorCode + "|" + s.errorMessage + "|" + s.startingEngine + "|" + s.stagedPath;
    }

    public void build(BaseChatVoiceScreen host, int localX, int localY, int width) {
        VoiceStudioService.StudioSnapshot s = studio().studio();
        Font font = host.getFontForLayout();
        int innerW = (width >= 420 ? (width - GAP) / 2 : width) - 16;
        int hA = sourceCardHeight(s, font, innerW);
        int hB = PROFILE_H;
        int hD = createCardHeight(s, font, innerW);
        if (width >= 420) {
            int colW = (width - GAP) / 2;
            cardA = new Card(0, 0, colW, hA);
            cardD = new Card(0, hA + GAP, colW, hD);
            cardB = new Card(colW + GAP, 0, colW, hB);
            totalH = Math.max(cardD.y + cardD.h, cardB.y + cardB.h);
        } else {
            cardA = new Card(0, 0, width, hA);
            cardB = new Card(0, cardA.y + hA + GAP, width, hB);
            cardD = new Card(0, cardB.y + hB + GAP, width, hD);
            totalH = cardD.y + cardD.h;
        }
        pathBox = null;
        nameBox = null;
        transcriptBox = null;

        // Card A: source
        int ax = localX + cardA.x + 8;
        int aw = cardA.w - 16;
        int ay = localY + cardA.y;
        int browseW = Math.min(96, Math.max(72, aw / 4));
        int pathW = Math.max(40, aw - browseW - 4);
        pathBox = host.addContent(new UiTextBox(font, 0, 0, pathW, 18,
                Component.translatable("chatvoice.studio.path")), ax, ay + 21);
        pathBox.setMaxLength(512);
        pathBox.setHint(Component.translatable("chatvoice.studio.path_hint"));
        pathBox.setValue(pathText);
        pathBox.setResponder(v -> pathText = v);
        browseButton = host.addContent(new UiButton(0, 0, browseW, 18,
                Component.translatable("chatvoice.wizard.browse"), UiIcons.Icon.FOLDER,
                UiButton.Style.SECONDARY, () -> {
                    if (!studio().studio().busy() && !FolderPicker.isOpen()) {
                        FolderPicker.openAudio(tr("chatvoice.studio.path"),
                                pathBox == null ? pathText : pathBox.getValue());
                    }
                }), ax + pathW + 4, ay + 21);
        int bw = (aw - 6) / 2;
        checkButton = host.addContent(new UiButton(0, 0, bw, 18, Component.translatable("chatvoice.studio.check"),
                UiIcons.Icon.CHECK, UiButton.Style.PRIMARY, () -> {
                    if (pathBox != null) {
                        pathText = pathBox.getValue();
                    }
                    studio().validateSource(pathText);
                }), ax, ay + 43);
        resetButton = host.addContent(new UiButton(0, 0, aw - bw - 6, 18,
                Component.translatable("chatvoice.studio.reset"), UiIcons.Icon.REFRESH, UiButton.Style.SECONDARY,
                () -> {
                    studio().resetStudio();
                    awaitingAsr = false;
                    lastAsrSuggestion = "";
                    pathText = "";
                    nameText = "";
                    transcriptText = "";
                    if (pathBox != null) {
                        pathBox.setValue("");
                    }
                    if (nameBox != null) {
                        nameBox.setValue("");
                        nameBox.setError(false);
                    }
                    if (transcriptBox != null) {
                        transcriptBox.setValue("");
                        transcriptBox.setError(false);
                    }
                }), ax + bw + 6, ay + 43);

        // Card B: profile + ASR
        int bx = localX + cardB.x + 8;
        int bw2 = cardB.w - 16;
        int by = localY + cardB.y;
        nameBox = host.addContent(new UiTextBox(font, 0, 0, bw2, 18, Component.translatable("chatvoice.studio.name")),
                bx, by + 30);
        nameBox.setMaxLength(128);
        nameBox.setHint(Component.translatable("chatvoice.studio.name_hint"));
        nameBox.setValue(nameText);
        nameBox.setResponder(v -> {
            nameText = v;
            if (nameBox != null) {
                nameBox.setError(!v.trim().isEmpty() && CustomVoiceStore.normalizeDisplayName(v) == null);
            }
        });
        transcriptBox = host.addContent(new UiTextArea(font, 0, 0, bw2, 56,
                Component.translatable("chatvoice.studio.transcript")), bx, by + 62);
        transcriptBox.setMaxLength(1024);
        transcriptBox.setHint(Component.translatable("chatvoice.studio.transcript_hint"));
        transcriptBox.setValue(transcriptText);
        transcriptBox.setError(!transcriptText.trim().isEmpty() && !CustomVoiceStore.isValidRefText(transcriptText));
        transcriptBox.setResponder(v -> {
            transcriptText = v;
            if (transcriptBox != null) {
                transcriptBox.setError(!v.trim().isEmpty() && !CustomVoiceStore.isValidRefText(v));
            }
        });
        asrButton = host.addContent(new UiButton(0, 0, bw2, 18, Component.translatable("chatvoice.studio.asr"),
                UiIcons.Icon.MIC, UiButton.Style.SECONDARY, () -> {
                    awaitingAsr = true;
                    studio().transcribeStaged();
                }), bx, by + 122);

        // Card D: create + stages
        int dx = localX + cardD.x + 8;
        int dw = cardD.w - 16;
        int dy = localY + cardD.y;
        createButton = host.addContent(new UiButton(0, 0, dw, 20, Component.translatable("chatvoice.studio.create"),
                UiIcons.Icon.PLUS, UiButton.Style.PRIMARY, () -> studio().createVoice(
                        nameBox == null ? nameText : nameBox.getValue(),
                        transcriptBox == null ? transcriptText : transcriptBox.getValue(), true, false)), dx,
                dy + 21);
        testButton = host.addContent(new UiButton(0, 0, dw, 18,
                Component.translatable("chatvoice.studio.test_created"), UiIcons.Icon.PLAY,
                UiButton.Style.SECONDARY, () -> {
                    VoiceStudioService.StudioSnapshot cur = studio().studio();
                    if (!cur.createdVoiceId.isEmpty()) {
                        ctx.controller.playTestPhrase(cur.createdVoiceId);
                    }
                }), dx, dy + 45);

        lastSig = signature(s);
        syncButtons(s);
    }

    private void syncButtons(VoiceStudioService.StudioSnapshot s) {
        boolean busy = s.busy();
        if (browseButton != null) {
            browseButton.active = !busy && !FolderPicker.isOpen();
        }
        if (checkButton != null) {
            checkButton.active = !busy;
        }
        if (resetButton != null) {
            resetButton.active = !busy;
        }
        if (asrButton != null) {
            asrButton.active = !busy && s.validationOk && studio().asr().isAvailable();
        }
        if (createButton != null) {
            String nameVal = nameBox == null ? nameText : nameBox.getValue();
            String trVal = transcriptBox == null ? transcriptText : transcriptBox.getValue();
            boolean nameOk = CustomVoiceStore.normalizeDisplayName(nameVal) != null;
            boolean transcriptOk = CustomVoiceStore.isValidRefText(trVal);
            createButton.active = !busy && s.validationOk && !s.stagedPath.isEmpty() && nameOk && transcriptOk;
        }
        if (testButton != null) {
            testButton.active = !busy && !s.createdVoiceId.isEmpty();
        }
        if (pathBox != null) {
            pathBox.setEditable(!busy && !FolderPicker.isOpen());
        }
        if (nameBox != null) {
            nameBox.setEditable(!busy);
        }
        if (transcriptBox != null) {
            transcriptBox.setEditable(!busy);
        }
    }

    /** Advances ASR suggestion/state; returns true when the host screen should rebuild its layout. */
    public boolean tick() {
        VoiceStudioService.StudioSnapshot s = studio().studio();
        String picked = FolderPicker.takeResult();
        if (picked != null) {
            pathText = picked;
            if (pathBox != null) {
                pathBox.setValue(picked);
            }
        }
        if (awaitingAsr && !s.busy()) {
            if (!s.transcriptSuggestion.isEmpty() && !s.transcriptSuggestion.equals(lastAsrSuggestion)) {
                lastAsrSuggestion = s.transcriptSuggestion;
                transcriptText = s.transcriptSuggestion;
                if (transcriptBox != null) {
                    transcriptBox.setValue(s.transcriptSuggestion);
                }
            }
            awaitingAsr = false;
        }
        if (!signature(s).equals(lastSig)) {
            return true;
        }
        syncButtons(s);
        return false;
    }

    private void drawTitle(GuiGraphicsExtractor g, Font font, String title, int x, int y, Card card, Component pill,
                           int pillColor, int ox, int oy, int mouseX, int mouseY) {
        int cx0 = ox + card.x;
        int cy0 = oy + card.y;
        int pillW = 0;
        if (pill != null) {
            String label = pill.getString();
            int maxPill = Math.max(40, card.w - 16 - 80);
            int want = UiStatusPill.width(font, label, true);
            pillW = Math.min(maxPill, want);
            int px = cx0 + card.w - 8 - pillW;
            UiStatusPill.draw(g, font, label, px, cy0 + 3, pillColor, true, maxPill);
            if (want > maxPill && mouseX >= px && mouseX < px + pillW && mouseY >= cy0 + 3 && mouseY < cy0 + 15) {
                g.setTooltipForNextFrame(font, pill, mouseX, mouseY);
            }
        }
        UiDraw.text(g, font, title, x, y, UiTheme.TEXT, card.w - 16 - (pill == null ? 0 : pillW + 8));
        g.fill(cx0 + 8, cy0 + 16, cx0 + card.w - 8, cy0 + 17, UiTheme.BORDER_SOFT);
    }

    public void render(GuiGraphicsExtractor g, Font font, int ox, int oy, int mouseX, int mouseY) {
        if (font == null || cardA == null) {
            return;
        }
        VoiceStudioService.StudioSnapshot s = studio().studio();

        // Card A: source
        UiCard.draw(g, ox + cardA.x, oy + cardA.y, cardA.w, cardA.h);
        Component validity = s.durationSec > 0.0D
                ? Component.translatable(s.validationOk ? "chatvoice.studio.metrics_ok" : "chatvoice.studio.metrics_bad")
                : null;
        drawTitle(g, font, tr("chatvoice.studio.card.source"), ox + cardA.x + 8, oy + cardA.y + 4, cardA, validity,
                s.validationOk ? UiTheme.ACCENT : UiTheme.ERROR, ox, oy, mouseX, mouseY);
        int ax = ox + cardA.x + 8;
        int aw = cardA.w - 16;
        int y = oy + cardA.y + 65;
        if (s.durationSec > 0.0D) {
            String m1 = metricsLine1(s);
            String m2 = metricsLine2(s);
            String iss = issuesText(s);
            y += UiDraw.wrapped(g, font, m1, ax, y, UiTheme.TEXT2, aw, 2);
            y += UiDraw.wrapped(g, font, m2, ax, y, UiTheme.TEXT2, aw, 2);
            if (!iss.isEmpty()) {
                int issColor = iss.startsWith("warning:") ? UiTheme.WARN : UiTheme.ERROR;
                int h = UiDraw.wrapped(g, font, iss, ax, y, issColor, aw, 2);
                if (font.split(Component.literal(iss), aw).size() > 2 && mouseX >= ax && mouseX < ax + aw
                        && mouseY >= y - 2 && mouseY < y + h + 2) {
                    g.setTooltipForNextFrame(font, Component.literal(iss), mouseX, mouseY);
                }
                y += h;
            }
        } else {
            y += UiDraw.wrapped(g, font, tr("chatvoice.studio.status_idle"), ax, y, UiTheme.TEXT2, aw, 2);
        }
        if (s.trimmed) {
            y += UiDraw.wrapped(g, font, tr("chatvoice.studio.trimmed"), ax, y, UiTheme.WARN, aw, 2);
        }
        UiDraw.wrapped(g, font, tr("chatvoice.studio.record_hint"), ax, y, UiTheme.MUTED, aw, 2);

        // Card B: profile + ASR
        UiCard.draw(g, ox + cardB.x, oy + cardB.y, cardB.w, cardB.h);
        drawTitle(g, font, tr("chatvoice.studio.card.profile"), ox + cardB.x + 8, oy + cardB.y + 4, cardB, null, 0, ox,
                oy, mouseX, mouseY);
        int bx = ox + cardB.x + 8;
        int bw = cardB.w - 16;
        UiDraw.text(g, font, tr("chatvoice.studio.name"), bx, oy + cardB.y + 19, UiTheme.TEXT2, bw);
        UiDraw.text(g, font, tr("chatvoice.studio.transcript"), bx, oy + cardB.y + 52, UiTheme.TEXT2, bw);
        String asrInfo;
        int asrColor;
        if (studio().asr().isAvailable()) {
            asrInfo = tr("chatvoice.studio.asr_available", studio().asr().languageLabel());
            asrColor = UiTheme.TEXT2;
        } else {
            asrInfo = tr("chatvoice.studio.asr_unavailable");
            asrColor = UiTheme.MUTED;
        }
        int ah = UiDraw.wrapped(g, font, asrInfo, bx, oy + cardB.y + 144, asrColor, bw, 2);
        if (mouseX >= bx && mouseX < bx + bw && mouseY >= oy + cardB.y + 142
                && mouseY < oy + cardB.y + 142 + Math.max(ah, 10)) {
            StringBuilder tip = new StringBuilder(asrInfo);
            if (!studio().asr().isAvailable()) {
                tip.append('\n').append(tr("chatvoice.studio.asr_paths", studio().asr().expectedExePath(),
                        studio().asr().expectedModelPath()));
            }
            g.setTooltipForNextFrame(font, Component.literal(tip.toString()), mouseX, mouseY);
        }

        // Card D: create + stages + result
        UiCard.draw(g, ox + cardD.x, oy + cardD.y, cardD.w, cardD.h);
        drawTitle(g, font, tr("chatvoice.studio.card.create"), ox + cardD.x + 8, oy + cardD.y + 4, cardD, null, 0, ox,
                oy, mouseX, mouseY);
        int dx = ox + cardD.x + 8;
        int dw = cardD.w - 16;
        int sy = oy + cardD.y + 67;
        int color = statusColor(s);
        sy += UiDraw.wrapped(g, font, status1(s), dx, sy, color, dw, 2);
        sy += UiDraw.wrapped(g, font, status2(s), dx, sy, UiTheme.MUTED, dw, 2);
        if (s.busy()) {
            long ms = System.currentTimeMillis() % 1400L;
            float t = ms / 1400.0F;
            float frac = t < 0.5F ? t * 2.0F : 2.0F - t * 2.0F;
            UiProgressBar.draw(g, dx, sy + 1, dw, 4, 0.15D + 0.55D * frac, UiTheme.INFO);
        }
    }
}
