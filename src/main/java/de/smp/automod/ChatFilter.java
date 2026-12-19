package de.smp.automod;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Prueft Chatnachrichten auf Mute, Schimpfwoerter, Spam, Caps und Werbung. */
final class ChatFilter {

    private record Sent(long time, String norm) {}

    private static final Map<UUID, Deque<Sent>> history = new HashMap<>();
    private static List<Pattern> wordPatterns = List.of();
    private static List<Pattern> extraPatterns = List.of();

    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}(?:[.,]\\d{1,3}){3}(?::\\d{2,5})?\\b");
    private static final Pattern DOMAIN = Pattern.compile(
        "\\b((?:[a-z0-9-]+\\.)+(?:de|com|net|org|eu|io|gg|me|tv|xyz|info|at|ch|co|us|uk|ru|fr|nl|pl|cc|online|club|fun|host|server|link))\\b(?::\\d{2,5})?");

    private ChatFilter() {}

    /** Baut die Wortmuster aus der Config neu. */
    static void rebuild() {
        AutoModConfig.Chat c = AutoMod.config.chat;
        List<Pattern> w = new ArrayList<>();
        for (String word : c.blockedWords) {
            if (word == null || word.isBlank()) continue;
            String n = normalize(word.replace("*", ""));
            if (n.isEmpty()) continue;
            // Wortgrenzen im normalisierten Text; * = beliebige Endung
            String suffix = word.trim().endsWith("*") ? "[a-z]*" : "";
            String body = Pattern.quote(n).replace(" ", "\\E ?\\Q");
            w.add(Pattern.compile("(?<![a-z])" + body + suffix + "(?![a-z])"));
        }
        wordPatterns = w;
        List<Pattern> x = new ArrayList<>();
        for (String re : c.blockedPatterns) {
            try {
                x.add(Pattern.compile(re, Pattern.CASE_INSENSITIVE));
            } catch (PatternSyntaxException e) {
                AutoMod.LOG.warn("Ungueltiges Muster in blockedPatterns: {}", re);
            }
        }
        extraPatterns = x;
    }

    /** @return true, wenn die Nachricht gesendet werden darf. */
    static boolean allow(MinecraftServer server, ServerPlayer p, String text) {
        long now = System.currentTimeMillis();
        String uuid = p.getUUID().toString();

        ModData.Mute mute = AutoMod.data.activeMute(uuid, now);
        if (mute != null) {
            String rest = mute.until < 0 ? "unbefristet" : "noch " + Durations.format((mute.until - now + 999) / 1000);
            deny(p, "§cDu bist stummgeschaltet (" + rest + "). §7Grund: §f" + mute.reason);
            return false;
        }

        AutoModConfig.Chat c = AutoMod.config.chat;
        if (!c.enabled || AutoMod.isExempt(p)) return true;
        String name = p.getName().getString();
        String lower = text.toLowerCase(Locale.ROOT);
        String norm = normalize(text);

        // Schimpfwoerter
        for (Pattern w : wordPatterns) {
            if (w.matcher(norm).find()) {
                deny(p, "§cDiese Nachricht enthaelt ein verbotenes Wort.");
                Notifier.alert(server, "Chat-Filter", name + " (Wortfilter): \"" + text + "\"");
                Punishments.strike(server, p, c.wordPoints, "Beleidigung/verbotenes Wort im Chat");
                return false;
            }
        }
        for (Pattern x : extraPatterns) {
            if (x.matcher(lower).find()) {
                deny(p, "§cDiese Nachricht ist nicht erlaubt.");
                Notifier.alert(server, "Chat-Filter", name + " (Muster): \"" + text + "\"");
                Punishments.strike(server, p, c.wordPoints, "verbotener Chatinhalt");
                return false;
            }
        }

        // Werbung
        if (c.blockAds && isAd(lower)) {
            deny(p, "§cLinks zu fremden Servern/Seiten sind nicht erlaubt.");
            Notifier.alert(server, "Chat-Filter", name + " (Werbung): \"" + text + "\"");
            Punishments.strike(server, p, c.adPoints, "Werbung im Chat");
            return false;
        }

        // Spam
        Deque<Sent> h = history.computeIfAbsent(p.getUUID(), k -> new ArrayDeque<>());
        long keep = Math.max(c.spamWindowSeconds, c.duplicateWindowSeconds) * 1000L;
        while (!h.isEmpty() && now - h.peekFirst().time() > keep) h.pollFirst();
        long recent = h.stream().filter(s -> now - s.time() <= c.spamWindowSeconds * 1000L).count();
        long dupes = h.stream().filter(s -> now - s.time() <= c.duplicateWindowSeconds * 1000L && s.norm().equals(norm)).count();
        h.addLast(new Sent(now, norm));
        if (recent >= c.maxMessages) {
            deny(p, "§cNicht so schnell! Warte kurz, bevor du weiterschreibst.");
            if (recent == c.maxMessages) { // nur einmal pro Spam-Welle melden/bestrafen
                Notifier.alert(server, "Spam", name + " schreibt zu schnell (" + (recent + 1) + " Nachrichten in " + c.spamWindowSeconds + " s)");
                Punishments.strike(server, p, c.spamPoints, "Chat-Spam");
            }
            return false;
        }
        if (norm.length() >= 6 && dupes >= c.maxDuplicates) { // kurze Antworten wie "ok"/"ja" nicht zaehlen
            deny(p, "§cBitte wiederhole dich nicht.");
            if (dupes == c.maxDuplicates) {
                Notifier.alert(server, "Spam", name + " wiederholt: \"" + text + "\"");
                Punishments.strike(server, p, c.spamPoints, "Nachricht wiederholt");
            }
            return false;
        }

        // Caps
        if (c.blockCaps) {
            int letters = 0, upper = 0;
            for (char ch : text.toCharArray()) {
                if (Character.isLetter(ch)) {
                    letters++;
                    if (Character.isUpperCase(ch)) upper++;
                }
            }
            if (letters >= c.capsMinLetters && upper > letters * c.capsMaxRatio) {
                deny(p, "§cBitte nicht so viele Grossbuchstaben.");
                if (c.capsPoints > 0) Punishments.strike(server, p, c.capsPoints, "Caps-Lock im Chat");
                return false;
            }
        }
        return true;
    }

    private static boolean isAd(String lower) {
        if (IP.matcher(lower).find()) return true;
        Matcher m = DOMAIN.matcher(lower);
        while (m.find()) {
            String d = m.group(1);
            boolean ok = AutoMod.config.chat.allowedDomains.stream()
                .anyMatch(a -> d.equals(a) || d.endsWith("." + a));
            if (!ok) return true;
        }
        return false;
    }

    /**
     * Kleinbuchstaben, Leetspeak aufloesen, Sonderzeichen zu Leerzeichen,
     * Buchstabenwiederholungen zusammenfassen ("iiidiooot" -> "idiot").
     */
    static String normalize(String s) {
        StringBuilder b = new StringBuilder(s.length());
        char last = 0;
        for (char ch : s.toLowerCase(Locale.ROOT).toCharArray()) {
            char c = switch (ch) {
                case '0' -> 'o';
                case '1', '!', '|' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                case 'ä' -> 'a';
                case 'ö' -> 'o';
                case 'ü' -> 'u';
                case 'ß' -> 's';
                default -> ch;
            };
            if (c < 'a' || c > 'z') c = ' ';
            if (c == last) continue;
            b.append(c);
            last = c;
        }
        return b.toString().trim();
    }

    static void forget(UUID player) {
        history.remove(player);
    }

    private static void deny(ServerPlayer p, String text) {
        p.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(text)));
        p.sendSystemMessage(Component.literal(AutoMod.PREFIX + text));
    }
}
