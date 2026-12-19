package de.smp.automod;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.UUID;

/** Strafpunkte vergeben und die passende Stufe (warn, mute, kick, jail, command) ausloesen. */
final class Punishments {

    private Punishments() {}

    static void strike(MinecraftServer server, ServerPlayer p, int points, String reason) {
        if (points <= 0) return;
        String uuid = p.getUUID().toString();
        AutoModConfig.Strikes cfg = AutoMod.config.strikes;
        long now = System.currentTimeMillis();

        int before = AutoMod.data.points(uuid, now, cfg.decayDays);
        AutoMod.data.strikes.computeIfAbsent(uuid, k -> new ArrayList<>()).add(new ModData.Strike(now, points, reason));
        int after = before + points;
        AutoMod.dirty = true;

        Notifier.log("Strafpunkte", p.getName().getString() + " +" + points + " (" + after + " gesamt): " + reason);

        // Hoechste neu erreichte Stufe
        AutoModConfig.Step step = null;
        for (AutoModConfig.Step s : cfg.escalation) {
            if (before < s.points && after >= s.points) step = s;
        }
        if (step == null) {
            p.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§e+" + points + " Strafpunkt" + (points == 1 ? "" : "e")
                + " §7(" + reason + "). §7Stand: §f" + after));
            return;
        }
        apply(server, p, step, reason, after);
    }

    private static void apply(MinecraftServer server, ServerPlayer p, AutoModConfig.Step step, String reason, int total) {
        String name = p.getName().getString();
        String dur = step.duration == null || step.duration.isBlank() ? "perm" : step.duration;
        String action = step.action == null ? "warn" : step.action.toLowerCase();

        switch (action) {
            case "mute" -> {
                long sec = Durations.parse(dur);
                if (sec == Durations.INVALID) sec = 600;
                mute(p.getUUID().toString(), sec, reason, "AutoMod");
                p.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§cDu bist fuer §f" + Durations.format(sec)
                    + " §cstummgeschaltet. §7Grund: §f" + reason));
                Notifier.alert(server, "Strafe", name + " fuer " + Durations.format(sec) + " gemutet (" + total + " Punkte): " + reason);
            }
            case "kick" -> {
                runCommand(server, p.getUUID(), "kick " + name + " AutoMod: " + reason);
                Notifier.alert(server, "Strafe", name + " gekickt (" + total + " Punkte): " + reason);
            }
            case "jail" -> {
                String cmd = fill(AutoMod.config.strikes.jailCommand, name, dur, reason);
                runCommand(server, p.getUUID(), cmd);
                Notifier.alert(server, "Strafe", name + " ins Jail (" + dur + ", " + total + " Punkte): " + reason);
            }
            case "command" -> {
                if (step.command != null && !step.command.isBlank()) {
                    runCommand(server, p.getUUID(), fill(step.command, name, dur, reason));
                }
                Notifier.alert(server, "Strafe", name + ": Befehl ausgefuehrt (" + total + " Punkte): " + reason);
            }
            default -> {
                p.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§c§lVerwarnung! §7Du hast §f" + total
                    + " §7Strafpunkte. Beim naechsten Verstoss folgen Mute oder Jail. §7Grund: §f" + reason));
                Notifier.alert(server, "Verwarnung", name + " verwarnt (" + total + " Punkte): " + reason);
            }
        }
    }

    static void mute(String uuid, long seconds, String reason, String by) {
        ModData.Mute m = new ModData.Mute();
        m.until = seconds < 0 ? -1 : System.currentTimeMillis() + seconds * 1000;
        m.reason = reason;
        m.by = by;
        AutoMod.data.mutes.put(uuid, m);
        AutoMod.dirty = true;
    }

    /** Fuehrt einen Befehl als Server aus. Ist der Spieler offline, beim naechsten Login. */
    static void runCommand(MinecraftServer server, UUID target, String cmd) {
        if (server.getPlayerList().getPlayer(target) == null) {
            AutoMod.data.pending.computeIfAbsent(target.toString(), k -> new ArrayList<>()).add(cmd);
            AutoMod.dirty = true;
            return;
        }
        try {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd);
        } catch (Exception e) {
            AutoMod.LOG.error("Befehl '{}' fehlgeschlagen", cmd, e);
        }
    }

    private static String fill(String tpl, String player, String duration, String reason) {
        return tpl.replace("{player}", player).replace("{duration}", duration).replace("{reason}", reason.replace("§", ""));
    }
}
