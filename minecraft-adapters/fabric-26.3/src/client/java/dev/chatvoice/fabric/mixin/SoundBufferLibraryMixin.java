package dev.chatvoice.fabric.mixin;

import dev.chatvoice.fabric.audio.ChatVoiceAudioStream;
import dev.chatvoice.fabric.audio.ChatVoiceStreamRegistry;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Lets SoundEngine acquire a ChatVoice AudioStream for synthetic
 * chatvoice:stream/<id> identifiers instead of loading a resource-pack file.
 */
@Mixin(SoundBufferLibrary.class)
public abstract class SoundBufferLibraryMixin {
    @Inject(method = "getStream", at = @At("HEAD"), cancellable = true)
    private void chatvoice$getStream(Identifier identifier, boolean looping,
                                     CallbackInfoReturnable<CompletableFuture<AudioStream>> cir) {
        if (!ChatVoiceStreamRegistry.isChatVoiceStream(identifier)) {
            return;
        }
        ChatVoiceAudioStream stream = ChatVoiceStreamRegistry.take(identifier);
        if (stream != null) {
            cir.setReturnValue(CompletableFuture.completedFuture(stream));
        }
    }
}
