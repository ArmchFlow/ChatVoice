package dev.chatvoice.fabric.audio;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.resources.Identifier;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Starts/stops ChatVoice streams on the client thread and detects natural finish per client tick. */
public final class ChatVoicePlaybackManager {
    private static final CopyOnWriteArrayList<Playback> ACTIVE = new CopyOnWriteArrayList<Playback>();
    private static final AtomicLong SEQ = new AtomicLong();

    private ChatVoicePlaybackManager() {}

    public static final class Playback {
        public final SoundInstance instance;
        public final ChatVoiceAudioStream stream;
        public final Identifier identifier;
        private final CompletableFuture<Boolean> finished = new CompletableFuture<Boolean>();
        int ticks;

        Playback(SoundInstance instance, ChatVoiceAudioStream stream, Identifier identifier) {
            this.instance = instance;
            this.stream = stream;
            this.identifier = identifier;
        }

        public boolean awaitFinished(long timeoutMs) {
            try {
                return Boolean.TRUE.equals(finished.get(timeoutMs, TimeUnit.MILLISECONDS));
            } catch (Exception e) {
                return false;
            }
        }

        public boolean isFinished() {
            return finished.isDone();
        }

        public void complete(boolean ok) {
            finished.complete(Boolean.valueOf(ok));
        }
    }

    /** Called from a background worker thread; schedules the actual play on the client thread. */
    public static Playback start(Minecraft mc, ChatVoiceAudioStream stream, float volume) {
        final CompletableFuture<Playback> started = new CompletableFuture<Playback>();
        mc.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Identifier id = Identifier.fromNamespaceAndPath("chatvoice",
                            "stream/" + Long.toString(SEQ.incrementAndGet(), 36));
                    ChatVoiceStreamRegistry.put(id, stream);
                    stream.setGain(volume);
                    ChatVoiceSoundInstance instance = new ChatVoiceSoundInstance(id, 1.0f);
                    SoundEngine.PlayResult result = mc.getSoundManager().play(instance);
                    if (result == SoundEngine.PlayResult.NOT_STARTED) {
                        ChatVoiceStreamRegistry.remove(id);
                        stream.close();
                        started.completeExceptionally(new IllegalStateException("Minecraft sound engine did not start the ChatVoice stream"));
                        return;
                    }
                    Playback p = new Playback(instance, stream, id);
                    ACTIVE.add(p);
                    started.complete(p);
                } catch (Throwable t) {
                    started.completeExceptionally(t);
                }
            }
        });
        try {
            return started.get(5L, TimeUnit.SECONDS);
        } catch (Exception e) {
            try {
                stream.close();
            } catch (Exception ignored) {
                // ignore
            }
            return null;
        }
    }

    /** Stops one playback; safe from a worker thread (schedules SoundManager.stop on client thread). */
    public static void stop(final Playback p) {
        if (p == null) {
            return;
        }
        ACTIVE.remove(p);
        try {
            p.stream.close();
        } catch (Exception ignored) {
            // ignore
        }
        p.complete(false);
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        mc.getSoundManager().stop(p.instance);
                    } catch (Throwable ignored) {
                        // ignore
                    }
                    ChatVoiceStreamRegistry.remove(p.identifier);
                }
            });
        }
    }

    /** Client thread only. */
    public static void stopAll(Minecraft mc) {
        if (mc == null) {
            return;
        }
        for (Playback p : ACTIVE) {
            ACTIVE.remove(p);
            try {
                p.stream.close();
            } catch (Exception ignored) {
                // ignore
            }
            p.complete(false);
            try {
                mc.getSoundManager().stop(p.instance);
            } catch (Throwable ignored) {
                // ignore
            }
            ChatVoiceStreamRegistry.remove(p.identifier);
        }
    }

    /** Client thread only, called each tick. */
    public static void tick(Minecraft mc) {
        if (mc == null || ACTIVE.isEmpty()) {
            return;
        }
        for (Playback p : ACTIVE) {
            p.ticks++;
            if (p.ticks < 4) {
                continue;
            }
            boolean active;
            try {
                active = mc.getSoundManager().isActive(p.instance);
            } catch (Throwable t) {
                active = false;
            }
            if (!active) {
                ACTIVE.remove(p);
                boolean natural = p.stream.isEofDelivered();
                try {
                    p.stream.close();
                } catch (Exception ignored) {
                    // ignore
                }
                p.complete(natural);
                ChatVoiceStreamRegistry.remove(p.identifier);
            }
        }
    }

    public static int activeCount() {
        return ACTIVE.size();
    }
}
