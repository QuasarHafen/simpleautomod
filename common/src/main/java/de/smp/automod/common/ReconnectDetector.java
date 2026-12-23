package de.smp.automod.common;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Erkennt das Auto-Reconnect des NoRisk Clients an seinen festen Abstaenden.
 *
 * Gemessenes Verhalten: nach einem Verbindungsabbruch versucht der Client es nach 5 s erneut.
 * Schlaegt der Versuch fehl, wartet er 10 s, dann 15 s, dann 30 s und danach immer 60 s.
 * Wer also z. B. wegen AFK-Timeout gekickt wird, ist nach ca. 5 s wieder da.
 *
 * Gemessen wird die Zeit zwischen Verbindungsende und dem naechsten Login (inkl. Login-Dauer,
 * deshalb ist das Fenster nach oben groesser als nach unten). Ein einzelner Treffer auf die
 * 5-s-Stufe gilt als "wahrscheinlich", mehrere Stufen in Folge (5 → 10 → 15 ...) als "sicher".
 * Wird von der Fabric-Mod und vom Velocity-Plugin gemeinsam genutzt (keine Minecraft-Abhaengigkeit).
 */
public final class ReconnectDetector {

    public static final class Settings {
        /** Abstaende des NoRisk-Auto-Reconnects in Sekunden. */
        public int[] steps = {5, 10, 15, 30, 60};
        /** So viel frueher als die Stufe darf der Login kommen. */
        public double earlySeconds = 1.5;
        /** So viel spaeter als die Stufe darf der Login kommen (Login-/Proxy-Dauer). */
        public double lateSeconds = 4.0;
        /** Verbindungen, die kuerzer als das dauern, zaehlen als fehlgeschlagener Versuch (Kette laeuft weiter). */
        public int failedSessionSeconds = 20;
    }

    public enum Confidence { NONE, LIKELY, CERTAIN }

    /**
     * @param gapSeconds  Sekunden seit dem letzten Verbindungsende (-1 = unbekannt)
     * @param step        getroffene Stufe in Sekunden (0 = keine)
     * @param chain       wie viele passende Stufen in Folge (inkl. dieser)
     * @param lastReason  Grund des letzten Verbindungsendes, falls bekannt
     */
    public record Result(Confidence confidence, double gapSeconds, int step, int chain, String lastReason) {
        public boolean suspected() {
            return confidence != Confidence.NONE;
        }

        public String describe() {
            StringBuilder b = new StringBuilder();
            b.append(String.format(java.util.Locale.ROOT, "%.1f s nach Verbindungsende", gapSeconds));
            if (step > 0) b.append(" (Stufe ").append(step).append(" s");
            if (chain > 1) b.append(", ").append(chain).append(" Stufen in Folge");
            if (step > 0) b.append(")");
            if (lastReason != null && !lastReason.isBlank()) b.append(", Grund davor: ").append(lastReason);
            return b.toString();
        }
    }

    private static final class State {
        long lastConnect;
        long lastDisconnect;
        String lastReason;
        /** Index der zuletzt getroffenen Stufe, -1 = keine */
        int lastStepIndex = -1;
        int chain;
    }

    private final Map<UUID, State> states = new HashMap<>();
    private Settings settings;

    public ReconnectDetector(Settings settings) {
        this.settings = settings == null ? new Settings() : settings;
    }

    public void setSettings(Settings settings) {
        this.settings = settings == null ? new Settings() : settings;
    }

    /** Verbindung beendet (Kick, Timeout, Ausloggen ...). */
    public synchronized void onDisconnect(UUID id, long nowMs, String reason) {
        State s = states.computeIfAbsent(id, k -> new State());
        boolean shortSession = s.lastConnect > 0 && nowMs - s.lastConnect < settings.failedSessionSeconds * 1000L;
        if (!shortSession) {
            // Normale Sitzung beendet -> neue Kette beginnt bei Stufe 1
            s.lastStepIndex = -1;
            s.chain = 0;
        }
        s.lastDisconnect = nowMs;
        s.lastReason = reason;
    }

    /** Neuer Login. */
    public synchronized Result onConnect(UUID id, long nowMs) {
        State s = states.computeIfAbsent(id, k -> new State());
        s.lastConnect = nowMs;
        if (s.lastDisconnect <= 0) return new Result(Confidence.NONE, -1, 0, 0, null);

        double gap = (nowMs - s.lastDisconnect) / 1000.0;
        int idx = matchStep(gap);
        String reason = s.lastReason;

        if (idx < 0) {
            s.lastStepIndex = -1;
            s.chain = 0;
            return new Result(Confidence.NONE, gap, 0, 0, reason);
        }

        int[] steps = settings.steps;
        boolean continues = s.lastStepIndex >= 0
            && (idx == s.lastStepIndex + 1 || (idx == steps.length - 1 && s.lastStepIndex == steps.length - 1));
        s.chain = continues ? s.chain + 1 : 1;
        s.lastStepIndex = idx;

        Confidence c;
        if (s.chain >= 2) c = Confidence.CERTAIN;
        else if (idx == 0) c = Confidence.LIKELY;   // 5 s nach dem Kick: typischer AFK-Kick + Reconnect
        else c = Confidence.NONE;                   // einzelner Treffer auf 10/15/30/60 s kann Zufall sein
        return new Result(c, gap, steps[idx], s.chain, reason);
    }

    /** Index der passenden Stufe (die naechstgelegene), sonst -1. */
    private int matchStep(double gap) {
        int best = -1;
        double bestDist = Double.MAX_VALUE;
        int[] steps = settings.steps;
        for (int i = 0; i < steps.length; i++) {
            double st = steps[i];
            if (gap >= st - settings.earlySeconds && gap <= st + settings.lateSeconds) {
                double d = Math.abs(gap - st);
                if (d < bestDist) { bestDist = d; best = i; }
            }
        }
        return best;
    }

    /** Alte Eintraege aufraeumen (z. B. alle paar Minuten). */
    public synchronized void cleanup(long nowMs) {
        states.values().removeIf(s -> nowMs - Math.max(s.lastConnect, s.lastDisconnect) > 30 * 60_000L);
    }
}
