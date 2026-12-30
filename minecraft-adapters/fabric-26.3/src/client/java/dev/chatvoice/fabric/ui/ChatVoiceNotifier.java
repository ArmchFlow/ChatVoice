package dev.chatvoice.fabric.ui;

import dev.chatvoice.fabric.config.ChatVoiceConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Toast notifications that can be disabled in ChatVoice settings. */
public final class ChatVoiceNotifier {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");
    private final ChatVoiceConfig config;

    public ChatVoiceNotifier(ChatVoiceConfig config) {
        this.config = config;
    }

    public void toast(final Component message) {
        if (!config.notifications) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        mc.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SystemToast.add(mc.gui.toastManager(), new SystemToast.SystemToastId(3500L),
                            Component.translatable("chatvoice.toast.title"), message);
                } catch (Throwable t) {
                    LOGGER.debug("ChatVoice toast failed: {}", t.toString());
                }
            }
        });
    }
}
