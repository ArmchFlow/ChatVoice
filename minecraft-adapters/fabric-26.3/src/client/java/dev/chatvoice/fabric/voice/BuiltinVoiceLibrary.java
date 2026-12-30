package dev.chatvoice.fabric.voice;

import dev.chatvoice.ipc.HostClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Built-in ICL profiles generated from the official Qwen3-TTS-1.7B-CustomVoice
 * speakers (Apache-2.0) and validated on the shared Base+RU-Stress Q8 model.
 * Since 2026-12-26 the default profiles are extracted with 0.5 s of trailing
 * reference silence (early-EOS mitigation); unpadded legacy profiles are kept
 * in resources/legacy-voices and are not packaged.
 * Assets come from resources/default-voices packaged under assets/chatvoice/voices.
 */
public final class BuiltinVoiceLibrary {
    private BuiltinVoiceLibrary() {}

    public static final String[][] DEFINITIONS = new String[][] {
            {"serena", "Serena", "0"},
            {"vivian", "Vivian", "0"},
            {"uncle_fu", "Uncle Fu", "0"},
            {"ryan", "Ryan", "0"},
            {"aiden", "Aiden", "0"},
            {"ono_anna", "Ono Anna", "0"},
            {"sohee", "Sohee", "0"},
            {"eric", "Eric (Sichuan)", "1"},
            {"dylan", "Dylan (Beijing)", "1"},
    };

    public static final class Profile {
        public final String id;
        public final String displayName;
        public final boolean dialect;
        public final byte[] spk;
        public final byte[] rvq;
        public final String refText;

        Profile(String id, String displayName, boolean dialect, byte[] spk, byte[] rvq, String refText) {
            this.id = id;
            this.displayName = displayName;
            this.dialect = dialect;
            this.spk = spk;
            this.rvq = rvq;
            this.refText = refText;
        }
    }

    public static List<String> ids() {
        List<String> out = new ArrayList<String>();
        for (String[] d : DEFINITIONS) {
            out.add(d[0]);
        }
        return out;
    }

    public static Set<String> idSet() {
        Set<String> out = new HashSet<String>();
        for (String[] d : DEFINITIONS) {
            out.add(d[0]);
        }
        return out;
    }

    public static String displayName(String id) {
        for (String[] d : DEFINITIONS) {
            if (d[0].equals(id)) {
                return d[1];
            }
        }
        return id;
    }

    private static byte[] resource(String path) throws IOException {
        InputStream in = BuiltinVoiceLibrary.class.getResourceAsStream(path);
        if (in == null) {
            throw new IOException("missing built-in voice resource: " + path);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    public static List<Profile> profiles() throws IOException {
        List<Profile> out = new ArrayList<Profile>();
        for (String[] d : DEFINITIONS) {
            String id = d[0];
            String base = "/assets/chatvoice/voices/" + id + "/";
            try {
                out.add(new Profile(id, d[1], "1".equals(d[2]), resource(base + "ref.spk"),
                        resource(base + "ref.rvq"), new String(resource(base + "ref.txt"), StandardCharsets.UTF_8)));
            } catch (IOException e) {
                // Missing optional profile never breaks the whole library.
                org.slf4j.LoggerFactory.getLogger("chatvoice").warn("ChatVoice: built-in voice {} unavailable: {}",
                        id, e.getMessage());
            }
        }
        return out;
    }

    public static void registerAll(HostClient client) throws IOException {
        List<Profile> profiles = profiles();
        for (Profile p : profiles) {
            client.registerVoice(p.id, p.spk, p.rvq, p.refText, p.displayName, null);
        }
    }
}
