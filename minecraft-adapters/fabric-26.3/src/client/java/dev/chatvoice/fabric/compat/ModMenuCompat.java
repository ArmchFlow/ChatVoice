package dev.chatvoice.fabric.compat;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.chatvoice.fabric.ui.ChatVoiceScreen;
import dev.chatvoice.fabric.ui.design.UiContext;
import net.minecraft.client.gui.screens.Screen;

/** Optional Mod Menu integration; ChatVoice also opens with its own key binding. */
public final class ModMenuCompat implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return new ConfigScreenFactory<Screen>() {
            @Override
            public Screen create(Screen parent) {
                return new ChatVoiceScreen(UiContext.fromClient(parent));
            }
        };
    }
}
