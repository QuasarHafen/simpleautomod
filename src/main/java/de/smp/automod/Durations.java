package de.smp.automod;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Zeitangaben wie "30s", "10m", "2h", "1d", "1h30m" oder "perm". */
final class Durations {
    static final long INVALID = Long.MIN_VALUE;
    static final List<String> SUGGESTIONS = List.of("5m", "15m", "30m", "1h", "6h", "1d", "7d", "perm");

    private static final Pattern FULL = Pattern.compile("(\\d+[smhdw])+");
    private static final Pattern PART = Pattern.compile("(\\d+)([smhdw])");

    private Durations() {}

    /** @return Sekunden, -1 fuer unbefristet, INVALID wenn keine Zeitangabe. */
    static long parse(String s) {
        s = s.toLowerCase(Locale.ROOT);
        if (s.equals("perm") || s.equals("permanent") || s.equals("unbefristet")) return -1;
        if (!FULL.matcher(s).matches()) return INVALID;
        long total = 0;
        Matcher m = PART.matcher(s);
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "s" -> n;
                case "m" -> n * 60;
                case "h" -> n * 3600;
                case "d" -> n * 86400;
                default -> n * 604800; // w
            };
        }
        return total > 0 ? total : INVALID;
    }

    static boolean isDuration(String s) {
        return parse(s) != INVALID;
    }

    static String format(long sec) {
        if (sec < 0) return "unbefristet";
        long d = sec / 86400, h = sec % 86400 / 3600, m = sec % 3600 / 60, s = sec % 60;
        StringBuilder b = new StringBuilder();
        int parts = 0;
        if (d > 0) { b.append(d).append("d "); parts++; }
        if (h > 0 && parts < 2) { b.append(h).append("h "); parts++; }
        if (m > 0 && parts < 2) { b.append(m).append("m "); parts++; }
        if ((s > 0 || b.isEmpty()) && parts < 2) b.append(s).append("s");
        return b.toString().trim();
    }
}
