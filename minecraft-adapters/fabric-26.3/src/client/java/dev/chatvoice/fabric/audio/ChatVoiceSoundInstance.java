package dev.chatvoice.fabric.audio;

import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;

/** Unpositioned, non-looping streamed sound routed through Minecraft's SoundEngine. */
public final class ChatVoiceSoundInstance implements SoundInstance {
    private final Identifier identifier;
    private final Sound sound;
    private final WeighedSoundEvents soundEvent;
    private final float volume;

    public ChatVoiceSoundInstance(Identifier identifier, float volume) {
        this.identifier = identifier;
        // Sound.getPath() would run the location through the vanilla sounds/<path>.ogg
        // FileToIdConverter; synthetic chatvoice:stream/<n> identifiers must be passed
        // through unchanged to SoundBufferLibraryMixin.
        this.sound = new Sound(identifier, ConstantFloat.of(1.0f), ConstantFloat.of(1.0f), 1, Sound.Type.FILE,
                true, false, 0) {
            @Override
            public Identifier getPath() {
                return identifier;
            }
        };
        this.soundEvent = new WeighedSoundEvents(identifier, "chatvoice.subtitle.stream");
        this.volume = Math.max(0.0f, Math.min(1.0f, volume));
    }

    @Override
    public Identifier getIdentifier() {
        return identifier;
    }

    @Override
    public WeighedSoundEvents getOrResolve(SoundManager soundManager) {
        return soundEvent;
    }

    @Override
    public Sound getSound() {
        return sound;
    }

    @Override
    public WeighedSoundEvents getSoundEvent() {
        return soundEvent;
    }

    @Override
    public SoundSource getSource() {
        return SoundSource.VOICE;
    }

    @Override
    public boolean isLooping() {
        return false;
    }

    @Override
    public boolean isRelative() {
        return true;
    }

    @Override
    public int getDelay() {
        return 0;
    }

    @Override
    public float getVolume() {
        return volume;
    }

    @Override
    public float getPitch() {
        return 1.0f;
    }

    @Override
    public double getX() {
        return 0.0;
    }

    @Override
    public double getY() {
        return 0.0;
    }

    @Override
    public double getZ() {
        return 0.0;
    }

    @Override
    public Attenuation getAttenuation() {
        return Attenuation.NONE;
    }

    @Override
    public boolean canStartSilent() {
        return false;
    }

    @Override
    public boolean canPlaySound() {
        return true;
    }
}
