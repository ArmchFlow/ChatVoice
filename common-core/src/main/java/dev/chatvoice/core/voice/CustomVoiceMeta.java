package dev.chatvoice.core.voice;

import java.util.LinkedHashMap;
import java.util.Map;

/** Metadata for one user-created ICL voice profile (voice.json). Java 8. */
public final class CustomVoiceMeta {
    public static final int SCHEMA_VERSION = 1;

    public int schemaVersion = SCHEMA_VERSION;
    public String id = "";
    public String displayName = "";
    public String refText = "";
    public int frames = 0;
    public int numCodebooks = 16;
    public double durationSec = 0.0D;
    public double extractMs = 0.0D;
    public int spkBytes = 0;
    public int rvqBytes = 0;
    public String spkSha256 = "";
    public String rvqSha256 = "";
    public long createdAtEpochMs = 0L;
    public long updatedAtEpochMs = 0L;

    public CustomVoiceMeta() {}

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("schemaVersion", Integer.valueOf(schemaVersion));
        m.put("id", id == null ? "" : id);
        m.put("displayName", displayName == null ? "" : displayName);
        m.put("refText", refText == null ? "" : refText);
        m.put("frames", Integer.valueOf(frames));
        m.put("numCodebooks", Integer.valueOf(numCodebooks));
        m.put("durationSec", Double.valueOf(durationSec));
        m.put("extractMs", Double.valueOf(extractMs));
        m.put("spkBytes", Integer.valueOf(spkBytes));
        m.put("rvqBytes", Integer.valueOf(rvqBytes));
        m.put("spkSha256", spkSha256 == null ? "" : spkSha256);
        m.put("rvqSha256", rvqSha256 == null ? "" : rvqSha256);
        m.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs));
        m.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
        return m;
    }

    public static CustomVoiceMeta fromMap(Map<?, ?> m) {
        if (m == null) {
            throw new IllegalArgumentException("voice metadata is missing");
        }
        CustomVoiceMeta out = new CustomVoiceMeta();
        Object sv = m.get("schemaVersion");
        out.schemaVersion = sv instanceof Number ? ((Number) sv).intValue() : 0;
        if (out.schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported voice metadata schema version " + out.schemaVersion);
        }
        out.id = str(m, "id");
        out.displayName = str(m, "displayName");
        out.refText = str(m, "refText");
        out.frames = integer(m, "frames", 0);
        out.numCodebooks = integer(m, "numCodebooks", 16);
        out.durationSec = dbl(m, "durationSec", 0.0D);
        out.extractMs = dbl(m, "extractMs", 0.0D);
        out.spkBytes = integer(m, "spkBytes", 0);
        out.rvqBytes = integer(m, "rvqBytes", 0);
        out.spkSha256 = str(m, "spkSha256");
        out.rvqSha256 = str(m, "rvqSha256");
        out.createdAtEpochMs = lng(m, "createdAtEpochMs", 0L);
        out.updatedAtEpochMs = lng(m, "updatedAtEpochMs", 0L);
        return out;
    }

    private static String str(Map<?, ?> m, String k) {
        Object v = m.get(k);
        return v instanceof String ? (String) v : "";
    }

    private static int integer(Map<?, ?> m, String k, int def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private static long lng(Map<?, ?> m, String k, long def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static double dbl(Map<?, ?> m, String k, double def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }
}
