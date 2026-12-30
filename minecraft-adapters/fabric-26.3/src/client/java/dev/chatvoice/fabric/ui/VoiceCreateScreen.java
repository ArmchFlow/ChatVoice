package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.ui.design.BaseChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiContext;
import dev.chatvoice.fabric.ui.design.UiSection;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Advanced Voice Studio page: validate a WAV recording, transcribe, extract a custom voice. */
public final class VoiceCreateScreen extends BaseChatVoiceScreen {
    private final StudioCreatePanel panel;

    public VoiceCreateScreen(UiContext ctx, Screen parent) {
        super(ctx, parent, UiSection.STUDIO, Component.translatable("chatvoice.studio.title"));
        this.panel = new StudioCreatePanel(ctx);
    }

    @Override
    protected void buildLayout() {
        panel.build(this, 0, 0, contentW());
        setContentHeight(panel.height() + 4);
    }

    @Override
    protected void onTick() {
        if (panel.tick()) {
            rebuildWidgets();
        }
    }

    @Override
    protected void renderContent(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Font font = this.font;
        if (font == null) {
            return;
        }
        panel.render(g, font, cx(0), cy(0), mouseX, mouseY);
    }
}
