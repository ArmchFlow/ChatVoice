package dev.chatvoice.core.speech;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Chat text filter rules (length limits and blocked substrings). Java 8, no Minecraft deps. */
public final class ChatTextFilter {
    public static final int MAX_BLOCKED_WORDS = 100;
    public static final int MAX_WORD_LENGTH = 64;

    private ChatTextFilter() {}

    public static boolean shouldSpeak(String text, int minChars, int maxChars, List<String> blockedWords) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        int min = Math.max(1, minChars);
        int max = Math.max(min, maxChars);
        if (trimmed.length() < min || trimmed.length() > max) {
            return false;
        }
        if (blockedWords != null && !blockedWords.isEmpty()) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            for (String w : blockedWords) {
                if (w == null) {
                    continue;
                }
                String b = w.trim().toLowerCase(Locale.ROOT);
                if (!b.isEmpty() && lower.contains(b)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Trims, drops empties, de-duplicates case-insensitively and caps count/length. */
    public static List<String> normalizeBlockedWords(List<String> input) {
        List<String> out = new ArrayList<String>();
        if (input == null) {
            return out;
        }
        Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>();
        for (String raw : input) {
            if (raw == null) {
                continue;
            }
            String w = raw.trim();
            if (w.isEmpty() || w.length() > MAX_WORD_LENGTH) {
                continue;
            }
            String key = w.toLowerCase(Locale.ROOT);
            if (seen.containsKey(key)) {
                continue;
            }
            seen.put(key, Boolean.TRUE);
            out.add(w);
            if (out.size() >= MAX_BLOCKED_WORDS) {
                break;
            }
        }
        return out;
    }
}
