package dev.chatvoice.fabric.voice;

import dev.chatvoice.core.voice.CustomVoiceProfile;
import dev.chatvoice.core.voice.CustomVoiceStore;
import dev.chatvoice.ipc.HostClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-memory catalog of built-in and user-created voices, refreshed from the fast disk store. */
public final class CustomVoiceLibrary {
    private static final Logger LOGGER = LoggerFactory.getLogger("chatvoice");

    public static final class VoiceEntry {
        public final String id;
        public final String displayName;
        public final boolean builtin;
        public final CustomVoiceProfile profile;

        VoiceEntry(String id, String displayName, boolean builtin, CustomVoiceProfile profile) {
            this.id = id;
            this.displayName = displayName;
            this.builtin = builtin;
            this.profile = profile;
        }
    }

    private volatile CustomVoiceStore store;
    private final Map<String, CustomVoiceProfile> profiles = new LinkedHashMap<String, CustomVoiceProfile>();

    public CustomVoiceLibrary(Path customVoicesRoot) {
        openStore(customVoicesRoot);
        reload();
    }

    private void openStore(Path customVoicesRoot) {
        CustomVoiceStore st = null;
        try {
            st = new CustomVoiceStore(customVoicesRoot);
        } catch (IOException e) {
            LOGGER.error("ChatVoice: cannot create custom voice store at {}: {}", customVoicesRoot, e.toString());
        }
        this.store = st;
    }

    /** Re-target the shared voice store after the data folder changed. */
    public synchronized void rebind(Path newRoot) {
        openStore(newRoot);
        reload();
    }

    public CustomVoiceStore store() {
        return store;
    }

    public synchronized void reload() {
        profiles.clear();
        if (store == null) {
            return;
        }
        for (CustomVoiceProfile p : store.loadAll()) {
            profiles.put(p.meta.id, p);
        }
    }

    public synchronized List<CustomVoiceProfile> profiles() {
        return new ArrayList<CustomVoiceProfile>(profiles.values());
    }

    public synchronized CustomVoiceProfile get(String id) {
        return id == null ? null : profiles.get(id);
    }

    public synchronized boolean contains(String id) {
        return id != null && profiles.containsKey(id);
    }

    public synchronized List<VoiceEntry> allVoices() {
        List<VoiceEntry> out = new ArrayList<VoiceEntry>();
        for (String[] d : BuiltinVoiceLibrary.DEFINITIONS) {
            out.add(new VoiceEntry(d[0], d[1], true, null));
        }
        for (CustomVoiceProfile p : profiles.values()) {
            out.add(new VoiceEntry(p.meta.id, p.meta.displayName, false, p));
        }
        return out;
    }

    public synchronized boolean isKnownVoice(String id) {
        if (id == null || id.trim().isEmpty()) {
            return false;
        }
        return BuiltinVoiceLibrary.idSet().contains(id) || profiles.containsKey(id);
    }

    public static Set<String> builtinIds() {
        return BuiltinVoiceLibrary.idSet();
    }

    public synchronized void save(CustomVoiceProfile p) throws IOException {
        if (store == null) {
            throw new IOException("custom voice store is unavailable");
        }
        if (BuiltinVoiceLibrary.idSet().contains(p.meta.id)) {
            throw new IOException("voice id is reserved for a built-in voice: " + p.meta.id);
        }
        store.save(p);
        profiles.put(p.meta.id, p);
    }

    public void rename(String id, String newDisplayName) throws IOException {
        if (store == null) {
            throw new IOException("custom voice store is unavailable");
        }
        store.rename(id, newDisplayName);
        CustomVoiceProfile updated = store.load(id);
        synchronized (this) {
            profiles.put(id, updated);
        }
    }

    public boolean delete(String id) throws IOException {
        if (store == null) {
            throw new IOException("custom voice store is unavailable");
        }
        boolean deleted = store.delete(id);
        synchronized (this) {
            profiles.remove(id);
        }
        return deleted;
    }

    /** Registers every loaded custom profile with the running Host; a bad entry never aborts the rest. */
    public void registerAll(HostClient client) {
        List<CustomVoiceProfile> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<CustomVoiceProfile>(profiles.values());
        }
        for (CustomVoiceProfile p : snapshot) {
            try {
                client.registerVoice(p.meta.id, p.spk, p.rvq, CustomVoiceStore.normalizeTranscript(p.refText),
                        p.meta.displayName, Integer.valueOf(p.meta.frames));
                LOGGER.info("ChatVoice custom voice registered: {} ({} frames)", p.meta.id,
                        Integer.valueOf(p.meta.frames));
            } catch (Throwable t) {
                LOGGER.warn("ChatVoice: failed to register custom voice {}: {}", p.meta.id, t.toString());
            }
        }
    }
}
