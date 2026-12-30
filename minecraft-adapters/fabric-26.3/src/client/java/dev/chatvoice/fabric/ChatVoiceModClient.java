package dev.chatvoice.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.chatvoice.fabric.chat.ChatInterceptor;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.model.HardwareProbe;
import dev.chatvoice.fabric.model.ModelManager;
import dev.chatvoice.fabric.profile.PlayerProfileService;
import dev.chatvoice.fabric.speech.SpeechController;
import dev.chatvoice.fabric.studio.VoiceStudioService;
import dev.chatvoice.fabric.ui.ChatVoiceScreen;
import dev.chatvoice.fabric.ui.SetupWizardScreen;
import dev.chatvoice.fabric.ui.design.ChatVoiceMenuButtons;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client entrypoint for ChatVoice on Minecraft 26.3 (Fabric). */
public final class ChatVoiceModClient implements ClientModInitializer {
    public static final String MOD_ID = "chatvoice";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static ChatVoiceConfig config;
    private static CustomVoiceLibrary customVoices;
    private static SpeechController controller;
    private static PlayerProfileService profiles;
    private static VoiceStudioService voiceStudio;
    private static ModelManager modelManager;
    private static HardwareProbe hardwareProbe;
    private static KeyMapping openSettingsKey;
    private static Screen wizardPendingParent;
    private static boolean wizardAutoOpened;
    private static dev.chatvoice.fabric.ui.design.UiTour uiTour;

    @Override
    public void onInitializeClient() {
        config = ChatVoiceConfig.load();
        customVoices = new CustomVoiceLibrary(config.customVoicesDir());
        controller = new SpeechController(config, customVoices);
        profiles = new PlayerProfileService(config);
        config.setDataDirListener(() -> {
            customVoices.rebind(config.customVoicesDir());
            profiles.rebindStore();
        });
        voiceStudio = new VoiceStudioService(config, controller, customVoices, profiles);
        modelManager = new ModelManager(config);
        hardwareProbe = new HardwareProbe(config);

        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        openSettingsKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("chatvoice.key.open", InputConstants.Type.KEYBOARD, InputConstants.KEY_J, category));

        ChatInterceptor.register(controller, profiles, config);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            profiles.onJoin(client);
            controller.onWorldJoin();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            controller.onWorldDisconnect();
            profiles.onDisconnect();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            profiles.onDisconnect();
            voiceStudio.shutdown();
            modelManager.shutdown();
            hardwareProbe.shutdown();
            controller.onClientStopping();
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            controller.onClientTick(client);
            ChatVoiceMenuButtons.tick(client);
            if (uiTour == null && dev.chatvoice.fabric.ui.design.UiTour.enabled()) {
                uiTour = dev.chatvoice.fabric.ui.design.UiTour.start();
            }
            if (uiTour != null) {
                uiTour.tick(client);
            }
            while (openSettingsKey.consumeClick()) {
                if (System.getProperty("chatvoice.uiPreview") != null) {
                    client.setScreenAndShow(new dev.chatvoice.fabric.ui.UiPreviewScreen(
                            dev.chatvoice.fabric.ui.design.UiContext.fromClient(client.gui.screen()), null));
                } else {
                    client.setScreenAndShow(new ChatVoiceScreen(
                            dev.chatvoice.fabric.ui.design.UiContext.fromClient(null)));
                }
            }
            if (wizardPendingParent != null && !wizardAutoOpened && config.needsWizard()
                    && !dev.chatvoice.fabric.ui.design.UiTour.enabled()) {
                wizardAutoOpened = true;
                Screen parent = wizardPendingParent;
                wizardPendingParent = null;
                if (client.player == null) {
                    LOGGER.info("ChatVoice: opening setup wizard");
                    client.setScreenAndShow(new SetupWizardScreen(
                            dev.chatvoice.fabric.ui.design.UiContext.fromClient(parent), parent));
                }
            }
        });
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (config.needsWizard() && !wizardAutoOpened && wizardPendingParent == null
                    && !dev.chatvoice.fabric.ui.design.UiTour.enabled() && screen instanceof TitleScreen) {
                wizardPendingParent = screen;
            }
            ChatVoiceMenuButtons.schedule(screen);
        });

        LOGGER.info("ChatVoice initialized (speechEnabled={}, device={}, hostFound={}, modelFound={}, wizardDone={})",
                Boolean.valueOf(config.speechEnabled), config.device, Boolean.valueOf(config.hasHostPaths()),
                Boolean.valueOf(config.hasModelPaths()), Boolean.valueOf(config.wizardDone));
    }

    public static ChatVoiceConfig config() {
        return config;
    }

    public static SpeechController controller() {
        return controller;
    }

    public static PlayerProfileService profiles() {
        return profiles;
    }

    public static CustomVoiceLibrary customVoices() {
        return customVoices;
    }

    public static VoiceStudioService voiceStudio() {
        return voiceStudio;
    }

    public static ModelManager modelManager() {
        return modelManager;
    }

    public static HardwareProbe hardwareProbe() {
        return hardwareProbe;
    }
}
