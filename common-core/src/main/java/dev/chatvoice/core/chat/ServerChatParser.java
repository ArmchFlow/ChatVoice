package dev.chatvoice.core.chat;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Extracts player name + text from server-formatted chat lines delivered as system/game/overlay
 * messages. Handles vanilla and plugin formats, strips rank/channel tags and formatting, and
 * accepts known online names; with {@code allowUnknown} it also accepts a confidently detected
 * Minecraft-style nickname so the client can use a deterministic fallback UUID.
 * Java 8, no Minecraft dependencies.
 */
public final class ServerChatParser {
    public static final class Parsed {
        public final String name;
        public final String text;
        public final boolean known;

        Parsed(String name, String text, boolean known) {
            this.name = name;
            this.text = text;
            this.known = known;
        }
    }

    private static final Set<String> CHANNEL_LABELS = new HashSet<String>(Arrays.asList(
            "guild", "party", "officer", "co-op", "coop", "alliance", "island", "dungeon", "lobby",
            "global", "local", "trade", "help", "staff", "friends", "dm", "msg", "whisper", "reply",
            "team", "clan", "faction", "nation", "town", "chat", "public", "private", "p", "g",
            "skyblock", "housing", "bedwars", "duels", "skywars", "smp", "lifesteal", "anarchy",
            "creative", "survival", "pvp", "pve", "ac", "gc", "pc", "oc", "cc", "main", "general"));

    private static final Set<String> SYSTEM_NAMES = new HashSet<String>(Arrays.asList(
            "server", "system", "console", "chat", "guild", "party", "officer", "alliance", "island",
            "warning", "error", "info", "notice", "tip", "note", "broadcast", "announcement",
            "join", "left", "quit", "you", "null", "none", "true", "false", "admin",
            "moderator", "owner", "staff", "bot", "proxy", "velocity", "bungee", "paper", "spigot",
            "minecraft", "hypixel", "pepeland", "msl", "cubecraft"));

    private ServerChatParser() {}

    public static Parsed parse(String raw, Collection<String> knownNames) {
        return parse(raw, knownNames, false);
    }

    public static Parsed parse(String raw, Collection<String> knownNames, boolean allowUnknown) {
        if (raw == null) {
            return null;
        }
        String line = normalize(raw);
        if (line.isEmpty()) {
            return null;
        }
        Map<String, String> known = new HashMap<String, String>();
        if (knownNames != null) {
            for (String n : knownNames) {
                if (n != null) {
                    String t = normalize(n);
                    if (!t.isEmpty()) {
                        known.put(t.toLowerCase(Locale.ROOT), t);
                    }
                }
            }
        }
        boolean hadTag = false;
        boolean hadChannel = false;
        String rest = line;
        for (int i = 0; i < 8; i++) {
            String before = rest;
            String noTags = stripLeadingTags(rest);
            if (!noTags.equals(rest)) {
                hadTag = true;
                rest = noTags;
            }
            String[] channel = stripChannelPrefix(rest);
            if (channel != null) {
                hadChannel = true;
                rest = channel[0];
                continue;
            }
            if (rest.equals(before)) {
                break;
            }
        }
        rest = rest.trim();
        if (rest.isEmpty()) {
            return null;
        }
        if (rest.startsWith("<")) {
            int gt = rest.indexOf('>', 1);
            if (gt <= 1) {
                return null;
            }
            String name = stripLeadingTags(rest.substring(1, gt).trim());
            String text = rest.substring(gt + 1).trim();
            return accept(name, text, known, allowUnknown, true);
        }
        int best = -1;
        int sepLen = 0;
        String sep = "";
        String[] tokens = new String[] {"->", "\u00bb", "|", ">", ":"};
        for (String token : tokens) {
            int pos = rest.indexOf(token);
            if (pos > 0 && (best < 0 || pos < best || (pos == best && token.length() > sepLen))) {
                best = pos;
                sepLen = token.length();
                sep = token;
            }
        }
        if (best <= 0) {
            return null;
        }
        String prefix = stripLeadingTags(rest.substring(0, best).trim()).trim();
        String text = rest.substring(Math.min(rest.length(), best + sepLen)).trim();
        if (prefix.isEmpty() || text.isEmpty()) {
            return null;
        }
        String candidate = prefix;
        int sp = candidate.lastIndexOf(' ');
        if (sp >= 0) {
            candidate = candidate.substring(sp + 1).trim();
        }
        if (candidate.startsWith("@") || candidate.startsWith("~")) {
            candidate = candidate.substring(1);
        }
        boolean evidence = hadTag || hadChannel || !":".equals(sep);
        return accept(candidate, text, known, allowUnknown, evidence);
    }

    private static Parsed accept(String name, String text, Map<String, String> known, boolean allowUnknown,
                                 boolean evidence) {
        if (name == null || text == null) {
            return null;
        }
        String n = normalize(name).trim();
        String t = normalize(text).trim();
        if (n.isEmpty() || t.isEmpty()) {
            return null;
        }
        String canonical = known.get(n.toLowerCase(Locale.ROOT));
        if (canonical != null) {
            return new Parsed(canonical, t, true);
        }
        if (!allowUnknown || !evidence || !isConfidentNick(n)) {
            return null;
        }
        return new Parsed(n, t, false);
    }

    private static boolean isConfidentNick(String name) {
        int len = name.length();
        if (len < 3 || len > 16) {
            return false;
        }
        boolean letter = false;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) {
                return false;
            }
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                letter = true;
            }
        }
        if (!letter) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return !SYSTEM_NAMES.contains(lower) && !CHANNEL_LABELS.contains(lower);
    }

    private static String normalize(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00A7') {
                i++;
                continue;
            }
            if (c == '\u00A0' || c == '\u2007' || c == '\u202F' || c == '\t' || c == '\r' || c == '\n') {
                sb.append(' ');
                continue;
            }
            if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF') {
                continue;
            }
            if (Character.isISOControl(c)) {
                sb.append(' ');
                continue;
            }
            sb.append(c);
        }
        StringBuilder out = new StringBuilder(sb.length());
        boolean space = true;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == ' ') {
                if (!space) {
                    out.append(' ');
                }
                space = true;
            } else {
                out.append(c);
                space = false;
            }
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') {
            end--;
        }
        return out.substring(0, end);
    }

    private static String stripLeadingTags(String s) {
        int i = 0;
        int len = s.length();
        for (;;) {
            while (i < len && s.charAt(i) == ' ') {
                i++;
            }
            if (i < len && s.charAt(i) == '[') {
                int close = s.indexOf(']', i + 1);
                if (close < 0) {
                    break;
                }
                i = close + 1;
                continue;
            }
            break;
        }
        return s.substring(Math.min(i, len));
    }

    private static String[] stripChannelPrefix(String s) {
        String t = s.trim();
        int best = -1;
        int len = 0;
        String[] tokens = new String[] {"->", ">", "\u00bb"};
        for (String token : tokens) {
            int pos = t.indexOf(token);
            if (pos > 0 && (best < 0 || pos < best || (pos == best && token.length() > len))) {
                best = pos;
                len = token.length();
            }
        }
        if (best <= 0) {
            return null;
        }
        String prefix = t.substring(0, best).trim();
        if (!isChannelLabel(prefix)) {
            return null;
        }
        String rest = t.substring(best + len).trim();
        return new String[] {rest};
    }

    private static boolean isChannelLabel(String prefix) {
        if (prefix == null) {
            return false;
        }
        String p = normalize(prefix).toLowerCase(Locale.ROOT);
        if (p.isEmpty()) {
            return false;
        }
        if (CHANNEL_LABELS.contains(p)) {
            return true;
        }
        if (p.endsWith(" chat") || p.endsWith(" channel") || p.endsWith(" global")) {
            int sp = p.indexOf(' ');
            return sp > 0 && CHANNEL_LABELS.contains(p.substring(0, sp));
        }
        if (p.equals("guild chat") || p.equals("party chat") || p.equals("officer chat")
                || p.equals("alliance chat") || p.equals("co-op chat")) {
            return true;
        }
        int sp = p.indexOf(' ');
        if (sp > 0 && CHANNEL_LABELS.contains(p.substring(0, sp)) && p.substring(sp + 1).matches("[a-z0-9 _-]+")) {
            return true;
        }
        return false;
    }
}
