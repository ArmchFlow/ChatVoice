package dev.chatvoice.core.model;

import dev.chatvoice.core.json.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Embedded model/runtime component manifest parsed from assets/chatvoice/model_manifest.json. Java 8. */
public final class ModelManifest {
    public static final int SCHEMA_VERSION = 1;

    public static final class Item {
        public final String id;
        public final String kind;
        public final String path;
        public final long size;
        public final String sha256;
        public final String url;
        public final String license;
        public final String archivePrefix;
        public final List<String> files;

        Item(String id, String kind, String path, long size, String sha256, String url, String license,
             String archivePrefix, List<String> files) {
            this.id = id;
            this.kind = kind;
            this.path = path;
            this.size = size;
            this.sha256 = sha256;
            this.url = url;
            this.license = license;
            this.archivePrefix = archivePrefix;
            this.files = Collections.unmodifiableList(new ArrayList<String>(files));
        }

        public boolean isPackage() {
            return "asr-package".equals(kind) || "runtime-package".equals(kind) || "accent-package".equals(kind);
        }
    }

    public final List<Item> items;

    private ModelManifest(List<Item> items) {
        this.items = Collections.unmodifiableList(new ArrayList<Item>(items));
    }

    public static ModelManifest parse(String json) throws IOException {
        Object rootObj;
        try {
            rootObj = Json.parse(json == null ? "" : json);
        } catch (RuntimeException e) {
            throw new IOException("invalid model manifest JSON: " + e.getMessage(), e);
        }
        if (!(rootObj instanceof Map)) {
            throw new IOException("model manifest root must be a JSON object");
        }
        Map<?, ?> root = (Map<?, ?>) rootObj;
        Object sv = root.get("schemaVersion");
        int version = sv instanceof Number ? ((Number) sv).intValue() : 0;
        if (version != SCHEMA_VERSION) {
            throw new IOException("unsupported model manifest schema version " + version);
        }
        Object listObj = root.get("items");
        if (!(listObj instanceof List) || ((List<?>) listObj).isEmpty()) {
            throw new IOException("model manifest has no items");
        }
        List<Item> items = new ArrayList<Item>();
        Set<String> ids = new HashSet<String>();
        for (Object o : (List<?>) listObj) {
            if (!(o instanceof Map)) {
                throw new IOException("model manifest item must be an object");
            }
            Map<?, ?> m = (Map<?, ?>) o;
            String id = str(m, "id");
            if (id == null || !id.matches("[A-Za-z0-9_.-]{1,64}") || !ids.add(id)) {
                throw new IOException("invalid or duplicate model item id: " + id);
            }
            String kind = str(m, "kind");
            if (!("model".equals(kind) || "asr-model".equals(kind) || "asr-package".equals(kind)
                    || "runtime-package".equals(kind) || "accent-package".equals(kind))) {
                throw new IOException("unsupported kind for model item " + id + ": " + kind);
            }
            String path = str(m, "path");
            if (!isSafeRelativePath(path)) {
                throw new IOException("unsafe path for model item " + id + ": " + path);
            }
            Object so = m.get("size");
            long size = so instanceof Number ? ((Number) so).longValue() : 0L;
            if (size <= 0L) {
                throw new IOException("invalid size for model item " + id);
            }
            String sha = str(m, "sha256");
            if (sha == null) {
                sha = "";
            }
            if (!sha.isEmpty() && !sha.matches("[0-9a-f]{64}")) {
                throw new IOException("invalid sha256 for model item " + id);
            }
            String url = str(m, "url");
            if (url == null) {
                url = "";
            }
            if (!url.isEmpty() && !url.startsWith("https://")) {
                throw new IOException("model item " + id + " url must be https or empty");
            }
            String license = str(m, "license");
            if (license == null || license.trim().isEmpty()) {
                throw new IOException("model item " + id + " has no license");
            }
            String archivePrefix = str(m, "archivePrefix");
            if (archivePrefix == null) {
                archivePrefix = "";
            }
            List<String> files = new ArrayList<String>();
            Object fo = m.get("files");
            if (fo != null) {
                if (!(fo instanceof List)) {
                    throw new IOException("files for model item " + id + " must be a list");
                }
                for (Object f : (List<?>) fo) {
                    if (!(f instanceof String) || !isSafeRelativePath((String) f)) {
                        throw new IOException("unsafe package member for model item " + id + ": " + f);
                    }
                    files.add((String) f);
                }
            }
            if (("asr-package".equals(kind) || "runtime-package".equals(kind) || "accent-package".equals(kind)) && files.isEmpty()) {
                throw new IOException(kind + " item " + id + " must list package files");
            }
            items.add(new Item(id, kind, path, size, sha, url, license, archivePrefix, files));
        }
        return new ModelManifest(items);
    }

    public Item find(String id) {
        for (Item item : items) {
            if (item.id.equals(id)) {
                return item;
            }
        }
        return null;
    }

    public static boolean isSafeRelativePath(String path) {
        if (path == null || path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || path.startsWith("/") || path.contains(":")) {
            return false;
        }
        for (String part : path.split("/")) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeSimpleName(String name) {
        return name != null && !name.isEmpty() && name.indexOf('/') < 0 && name.indexOf('\\') < 0
                && !".".equals(name) && !"..".equals(name);
    }

    private static String str(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : null;
    }
}
