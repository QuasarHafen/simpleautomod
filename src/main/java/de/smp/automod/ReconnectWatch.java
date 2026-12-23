package de.smp.automod;

import de.smp.automod.common.ReconnectDetector;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Properties;
import java.util.Map;
import java.util.UUID;

/** Auto-Reconnect-Erkennung auf dem Survival-Server (Fabric). */
final class ReconnectWatch {

    private static final ReconnectDetector detector = new ReconnectDetector(null);
    /** UUID -> Zeitpunkt (ms), bis zu dem erkannte Auto-Reconnects getrennt werden */
    private static final Map<UUID, Long> blockedUntil = new HashMap<>();
    /** Spieler, die zuletzt wegen AFK-Timeout rausgeflogen sind */
    private static final Map<UUID, Boolean> lastWasAfk = new HashMap<>();
    /** Wie oft ein Spieler heute (seit Serverstart) per Auto-Reconnect kam */
    private static final Map<UUID, Integer> count = new HashMap<>();

    /** Eigene Aktivitaetsmessung: UUID -> {letzte Aktivitaet ms, Positions-/Blick-Hash} */
    private static final Map<UUID, long[]> activity = new HashMap<>();
    /** player-idle-timeout aus server.properties in Minuten (0 = aus) */
    private static int idleTimeoutMinutes;

    private ReconnectWatch() {}

    static void reload() {
        detector.setSettings(AutoMod.config.reconnect.detection);
        idleTimeoutMinutes = readIdleTimeout();
    }

    private static int readIdleTimeout() {
        Path file = FabricLoader.getInstance().getGameDir().resolve("server.properties");
        if (!Files.exists(file)) return 0;
        try (Reader r = Files.newBufferedReader(file)) {
            Properties props = new Properties();
            props.load(r);
            return Integer.parseInt(props.getProperty("player-idle-timeout", "0").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Jede Sekunde: Bewegung oder Umschauen zaehlt als Aktivitaet. */
    static void tickActivity(MinecraftServer server) {
        long now = System.currentTimeMillis();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            long hash = Double.hashCode(Math.floor(p.getX() * 4)) * 31L + Double.hashCode(Math.floor(p.getY() * 4));
            hash = hash * 31 + Double.hashCode(Math.floor(p.getZ() * 4));
            hash = hash * 31 + Float.hashCode(Math.round(p.getYRot())) * 17L + Float.hashCode(Math.round(p.getXRot()));
            long[] a = activity.get(p.getUUID());
            if (a == null) activity.put(p.getUUID(), new long[]{now, hash});
            else if (a[1] != hash) { a[0] = now; a[1] = hash; }
        }
    }

    private static boolean exempt(ServerPlayer p) {
        String n = p.getName().getString();
        return AutoMod.config.reconnect.exemptPlayers.stream().anyMatch(x -> x.equalsIgnoreCase(n));
    }

    static void onDisconnect(MinecraftServer server, ServerPlayer p) {
        AutoModConfig.Reconnect c = AutoMod.config.reconnect;
        if (!c.enabled) return;
        boolean afk = wasIdleKick(server, p);
        lastWasAfk.put(p.getUUID(), afk);
        detector.onDisconnect(p.getUUID(), System.currentTimeMillis(), afk ? "AFK-Timeout" : null);
    }

    /** Wurde der Spieler wahrscheinlich wegen player-idle-timeout gekickt? */
    private static boolean wasIdleKick(MinecraftServer server, ServerPlayer p) {
        long[] a = activity.remove(p.getUUID());
        if (idleTimeoutMinutes <= 0 || a == null) return false;
        long idleMs = System.currentTimeMillis() - a[0];
        return idleMs >= idleTimeoutMinutes * 60_000L - 5_000L;
    }

    static void onJoin(MinecraftServer server, ServerPlayer p) {
        AutoModConfig.Reconnect c = AutoMod.config.reconnect;
        if (!c.enabled) return;
        long now = System.currentTimeMillis();
        ReconnectDetector.Result r = detector.onConnect(p.getUUID(), now);
        if (!r.suspected() || exempt(p)) return;
        if (c.onlyCertain && r.confidence() != ReconnectDetector.Confidence.CERTAIN) return;

        String name = p.getName().getString();
        int n = count.merge(p.getUUID(), 1, Integer::sum);
        String how = r.confidence() == ReconnectDetector.Confidence.CERTAIN ? "sicher" : "wahrscheinlich";
        String text = name + " ist " + how + " per Auto-Reconnect zurueck: " + r.describe()
            + (n > 1 ? " – " + n + ". Mal seit Serverstart" : "");
        // Bei laengeren Ketten (z. B. waehrend er geblockt wird) nur noch ins Log schreiben
        if (c.alert && r.chain() <= 2) Notifier.alert(server, "Auto-Reconnect", text);
        else Notifier.log("Auto-Reconnect", text);

        if (!AutoMod.isExempt(p)) Punishments.strike(server, p, c.strikePoints, "Auto-Reconnect");

        // Blockieren?
        if (c.blockSeconds > 0 && !AutoMod.isExempt(p)) {
            boolean afk = Boolean.TRUE.equals(lastWasAfk.get(p.getUUID()));
            Long until = blockedUntil.get(p.getUUID());
            if (until == null || now > until) {
                if (c.blockOnlyAfterAfk && !afk) return;
                until = now + c.blockSeconds * 1000L;
                blockedUntil.put(p.getUUID(), until);
            }
            long left = (until - now + 999) / 1000;
            // einen Tick spaeter trennen, damit der Login sauber abgeschlossen ist
            AutoMod.later(1, () -> {
                if (p.connection != null) {
                    p.connection.disconnect(Component.literal("§cAuto-Reconnect ist hier nicht erlaubt.\n"
                        + "§7Bitte schalte Auto-Reconnect im Client aus und verbinde dich in §f" + left + " s §7selbst neu."));
                }
            });
        }
    }

    static void cleanup() {
        long now = System.currentTimeMillis();
        detector.cleanup(now);
        blockedUntil.values().removeIf(t -> t < now);
    }
}
