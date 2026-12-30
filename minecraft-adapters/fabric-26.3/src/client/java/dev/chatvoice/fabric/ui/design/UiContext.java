package dev.chatvoice.fabric.ui.design;

import dev.chatvoice.fabric.ChatVoiceModClient;
import dev.chatvoice.fabric.config.ChatVoiceConfig;
import dev.chatvoice.fabric.model.HardwareProbe;
import dev.chatvoice.fabric.model.ModelManager;
import dev.chatvoice.fabric.profile.PlayerProfileService;
import dev.chatvoice.fabric.speech.SpeechController;
import dev.chatvoice.fabric.studio.VoiceStudioService;
import dev.chatvoice.fabric.ui.ChatVoiceScreen;
import dev.chatvoice.fabric.ui.EngineScreen;
import dev.chatvoice.fabric.ui.FiltersScreen;
import dev.chatvoice.fabric.ui.ModelsScreen;
import dev.chatvoice.fabric.ui.PlayersScreen;
import dev.chatvoice.fabric.ui.ProfileBundleScreen;
import dev.chatvoice.fabric.ui.SettingsScreen;
import dev.chatvoice.fabric.ui.SetupWizardScreen;
import dev.chatvoice.fabric.ui.VoiceCreateScreen;
import dev.chatvoice.fabric.ui.VoiceLibraryScreen;
import dev.chatvoice.fabric.ui.VoiceManagerScreen;
import dev.chatvoice.fabric.voice.CustomVoiceLibrary;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/** Shared services + navigation helper passed to every ChatVoice screen. */
public final class UiContext {
    public final ChatVoiceConfig config;
    public final SpeechController controller;
    public final PlayerProfileService profiles;
    public final CustomVoiceLibrary customVoices;
    public final VoiceStudioService voiceStudio;
    public final ModelManager modelManager;
    public final HardwareProbe hardwareProbe;
    public final Screen rootParent;

    public UiContext(ChatVoiceConfig config, SpeechController controller, PlayerProfileService profiles,
                     CustomVoiceLibrary customVoices, VoiceStudioService voiceStudio, ModelManager modelManager,
                     HardwareProbe hardwareProbe, Screen rootParent) {
        this.config = config;
        this.controller = controller;
        this.profiles = profiles;
        this.customVoices = customVoices;
        this.voiceStudio = voiceStudio;
        this.modelManager = modelManager;
        this.hardwareProbe = hardwareProbe;
        this.rootParent = rootParent;
    }

    public static UiContext fromClient(Screen rootParent) {
        return new UiContext(ChatVoiceModClient.config(), ChatVoiceModClient.controller(),
                ChatVoiceModClient.profiles(), ChatVoiceModClient.customVoices(), ChatVoiceModClient.voiceStudio(),
                ChatVoiceModClient.modelManager(), ChatVoiceModClient.hardwareProbe(), rootParent);
    }

    public UiContext withRootParent(Screen newRootParent) {
        return new UiContext(config, controller, profiles, customVoices, voiceStudio, modelManager, hardwareProbe,
                newRootParent);
    }

    public Screen overview() {
        return new ChatVoiceScreen(this, rootParent);
    }

    public Screen create(UiSection target, Screen parent) {
        switch (target) {
            case PLAYERS:
                return new PlayersScreen(this, parent);
            case VOICES:
                return new VoiceLibraryScreen(this, parent);
            case STUDIO:
                return new VoiceCreateScreen(this, parent);
            case MY_VOICES:
                return new VoiceManagerScreen(this, parent);
            case MODELS:
                return new ModelsScreen(this, parent);
            case ENGINE:
                return new EngineScreen(this, parent);
            case FILTERS:
                return new FiltersScreen(this, parent);
            case SETTINGS:
                return new SettingsScreen(this, parent);
            case PROFILES:
                return new ProfileBundleScreen(this, parent);
            case WIZARD:
                return new SetupWizardScreen(this, parent);
            case OVERVIEW:
            default:
                return new ChatVoiceScreen(this, parent);
        }
    }

    public void openSection(UiSection target, Screen from) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || target == null) {
            return;
        }
        Screen targetParent = target == UiSection.OVERVIEW ? rootParent : overview();
        mc.setScreenAndShow(create(target, targetParent));
    }
}
