package de.smp.automod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Admin (OP-Level 2):
 *   /automod                              Uebersicht
 *   /automod reload                       config/simpleautomod.json neu laden
 *   /automod strikes <spieler>            Strafpunkte anzeigen
 *   /automod strike <spieler> <punkte> <grund>   Punkte von Hand vergeben (loest Stufen aus)
 *   /automod pardon <spieler>             Punkte loeschen und Mute aufheben
 *   /automod mute <spieler> <dauer> [grund]
 *   /automod unmute <spieler>
 *   /automod owner <x y z>                Wer hat diesen Block gesetzt?
 *   /automod trusts [spieler]             Wer vertraut wem (Grief-Ausnahmen)
 *   /automod note <spieler> <text>        Admin-Notiz anlegen
 *   /automod notes <spieler>              Admin-Notizen anzeigen
 *   /automod delnote <spieler> <nr>       Notiz loeschen
 * Alle Spieler:
 *   /automod trust <spieler>              darf deine Bloecke/Kisten nutzen, ohne gemeldet zu werden
 *   /automod untrust <spieler>
 *   /automod trustlist
 *   /report <spieler> <grund>             Spieler an die Admins melden
 */
final class AutoModCommands {

    private static final DateTimeFormatter DATE =
        DateTimeFormatter.ofPattern("dd.MM. HH:mm").withZone(ZoneId.systemDefault());

    private static final SuggestionProvider<CommandSourceStack> KNOWN =
        (c, b) -> SharedSuggestionProvider.suggest(AutoMod.data.names.values(), b);
    private static final SuggestionProvider<CommandSourceStack> MUTED =
        (c, b) -> SharedSuggestionProvider.suggest(AutoMod.data.mutes.keySet().stream().map(AutoMod.data::name).toList(), b);

    private AutoModCommands() {}

    static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("automod")
            .executes(AutoModCommands::overview)
            .then(Commands.literal("reload").requires(Notifier.ADMIN).executes(AutoModCommands::reload))
            .then(Commands.literal("strikes").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(AutoModCommands::showStrikes)))
            .then(Commands.literal("strike").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .then(Commands.argument("punkte", IntegerArgumentType.integer(1, 100))
                        .then(Commands.argument("grund", StringArgumentType.greedyString())
                            .executes(AutoModCommands::manualStrike)))))
            .then(Commands.literal("pardon").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(AutoModCommands::pardon)))
            .then(Commands.literal("mute").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .then(Commands.argument("dauer", StringArgumentType.word())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(Durations.SUGGESTIONS, b))
                        .executes(c -> mute(c, "Kein Grund angegeben"))
                        .then(Commands.argument("grund", StringArgumentType.greedyString())
                            .executes(c -> mute(c, StringArgumentType.getString(c, "grund")))))))
            .then(Commands.literal("unmute").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(MUTED)
                    .executes(AutoModCommands::unmute)))
            .then(Commands.literal("owner").requires(Notifier.ADMIN)
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                    .executes(AutoModCommands::owner)))
            .then(Commands.literal("trusts").requires(Notifier.ADMIN)
                .executes(c -> trustsOverview(c, null))
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(c -> trustsOverview(c, StringArgumentType.getString(c, "spieler")))))
            .then(Commands.literal("note").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(AutoModCommands::addNote))))
            .then(Commands.literal("notes").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(AutoModCommands::showNotes)))
            .then(Commands.literal("delnote").requires(Notifier.ADMIN)
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .then(Commands.argument("nr", IntegerArgumentType.integer(1))
                        .executes(AutoModCommands::delNote))))
            .then(Commands.literal("trust")
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(c -> trust(c, true))))
            .then(Commands.literal("untrust")
                .then(Commands.argument("spieler", StringArgumentType.word()).suggests(KNOWN)
                    .executes(c -> trust(c, false))))
            .then(Commands.literal("trustlist").executes(AutoModCommands::trustList)));

        d.register(Commands.literal("report")
            .then(Commands.argument("spieler", StringArgumentType.word())
                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                    c.getSource().getServer().getPlayerList().getPlayers().stream().map(p -> p.getName().getString()).toList(), b))
                .then(Commands.argument("grund", StringArgumentType.greedyString())
                    .executes(AutoModCommands::report))));
    }

    // ================================================================ Reports, Vertrauen, Notizen

    private static int report(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer self = c.getSource().getPlayerOrException();
        String target = StringArgumentType.getString(c, "spieler");
        String error = ServerHelpers.report(c.getSource().getServer(), self, target, StringArgumentType.getString(c, "grund"));
        if (error != null) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§c" + error));
            return 0;
        }
        ok(c.getSource(), "§aDanke! Deine Meldung ueber §f" + target + "§a ist bei den Admins angekommen.");
        return 1;
    }

    private static int trustsOverview(CommandContext<CommandSourceStack> c, String name) {
        ModData d = AutoMod.data;
        if (name == null) {
            if (d.trust.isEmpty()) {
                ok(c.getSource(), "§7Niemand hat jemandem vertraut.");
                return 1;
            }
            StringBuilder b = new StringBuilder("§6Vertrauen (Besitzer §7-> §6darf abbauen/Kisten nutzen):");
            for (Map.Entry<String, Set<String>> e : d.trust.entrySet()) {
                b.append("\n §f").append(d.name(e.getKey())).append(" §7-> §f")
                    .append(String.join(", ", e.getValue().stream().map(d::name).toList()));
            }
            ok(c.getSource(), b.toString());
            return 1;
        }
        String uuid = resolve(c);
        if (uuid == null) return 0;
        List<String> trusts = d.trust.getOrDefault(uuid, Set.of()).stream().map(d::name).toList();
        List<String> trustedBy = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : d.trust.entrySet()) {
            if (e.getValue().contains(uuid)) trustedBy.add(d.name(e.getKey()));
        }
        ok(c.getSource(), "§6" + d.name(uuid)
            + "\n §7vertraut: §f" + (trusts.isEmpty() ? "niemandem" : String.join(", ", trusts))
            + "\n §7wird vertraut von: §f" + (trustedBy.isEmpty() ? "niemandem" : String.join(", ", trustedBy)));
        return 1;
    }

    private static int addNote(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        String text = StringArgumentType.getString(c, "text");
        List<ModData.Note> list = AutoMod.data.notes.computeIfAbsent(uuid, k -> new ArrayList<>());
        list.add(new ModData.Note(System.currentTimeMillis(), c.getSource().getTextName(), text));
        AutoMod.dirty = true;
        Notifier.log("Notiz", c.getSource().getTextName() + " ueber " + AutoMod.data.name(uuid) + ": " + text);
        int n = list.size();
        ok(c.getSource(), "§aNotiz #" + n + " fuer §f" + AutoMod.data.name(uuid) + "§a gespeichert.");
        return 1;
    }

    private static int showNotes(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        ok(c.getSource(), "§6Notizen zu " + AutoMod.data.name(uuid) + ":" + notesText(uuid));
        return 1;
    }

    private static int delNote(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        int nr = IntegerArgumentType.getInteger(c, "nr");
        List<ModData.Note> list = AutoMod.data.notes.get(uuid);
        if (list == null || nr > list.size()) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§cDiese Notiz gibt es nicht."));
            return 0;
        }
        list.remove(nr - 1);
        if (list.isEmpty()) AutoMod.data.notes.remove(uuid);
        AutoMod.dirty = true;
        ok(c.getSource(), "§aNotiz #" + nr + " geloescht.");
        return 1;
    }

    private static String notesText(String uuid) {
        List<ModData.Note> list = AutoMod.data.notes.getOrDefault(uuid, List.of());
        if (list.isEmpty()) return " §7keine";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            ModData.Note n = list.get(i);
            b.append("\n §7#").append(i + 1).append(" ").append(DATE.format(Instant.ofEpochMilli(n.time)))
                .append(" §8(").append(n.by).append(") §f").append(n.text);
        }
        return b.toString();
    }

    // ================================================================ Admin

    private static int overview(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        if (!Notifier.ADMIN.test(src)) {
            ok(src, "§7Befehle: §f/automod trust <spieler>§7, §f/automod untrust <spieler>§7, §f/automod trustlist");
            return 1;
        }
        long now = System.currentTimeMillis();
        AutoModConfig cfg = AutoMod.config;
        StringBuilder b = new StringBuilder("§6SimpleAutoMod");
        b.append("\n §7Chat-Filter: ").append(onOff(cfg.chat.enabled))
            .append("  §7X-Ray: ").append(onOff(cfg.xray.enabled))
            .append("  §7Grief: ").append(onOff(cfg.grief.enabled))
            .append("\n §7Discord: ").append(onOff(!cfg.general.discordWebhook.isBlank()))
            .append("  §7Gemerkte Bloecke: §f").append(BlockWatch.owners.size());

        List<String> muted = new ArrayList<>();
        for (String u : new ArrayList<>(AutoMod.data.mutes.keySet())) {
            ModData.Mute m = AutoMod.data.activeMute(u, now);
            if (m != null) muted.add(AutoMod.data.name(u) + " §7(" + (m.until < 0 ? "perm" : Durations.format((m.until - now) / 1000)) + ")§f");
        }
        b.append("\n §7Gemutet: §f").append(muted.isEmpty() ? "niemand" : String.join(", ", muted));

        b.append("\n §7Strafpunkte:");
        boolean any = false;
        for (String u : new ArrayList<>(AutoMod.data.strikes.keySet())) {
            int pts = AutoMod.data.points(u, now, cfg.strikes.decayDays);
            if (pts <= 0) continue;
            any = true;
            b.append("\n  §f").append(AutoMod.data.name(u)).append(" §7– §e").append(pts);
        }
        if (!any) b.append(" §fkeine");
        ok(src, b.toString());
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> c) {
        AutoMod.reload();
        c.getSource().sendSuccess(() -> Component.literal(AutoMod.PREFIX + "§aKonfiguration neu geladen."), true);
        return 1;
    }

    private static int showStrikes(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        long now = System.currentTimeMillis();
        int pts = AutoMod.data.points(uuid, now, AutoMod.config.strikes.decayDays);
        StringBuilder b = new StringBuilder("§6" + AutoMod.data.name(uuid) + " §7– §e" + pts + " Punkte");
        List<ModData.Strike> list = AutoMod.data.strikes.getOrDefault(uuid, List.of());
        for (ModData.Strike s : list) {
            b.append("\n §7").append(DATE.format(Instant.ofEpochMilli(s.time)))
                .append(" §e+").append(s.points).append(" §f").append(s.reason);
        }
        ModData.Mute m = AutoMod.data.activeMute(uuid, now);
        if (m != null) b.append("\n §cGemutet: §f").append(m.reason);
        if (AutoMod.data.notes.containsKey(uuid)) b.append("\n §6Notizen:").append(notesText(uuid));
        ok(c.getSource(), b.toString());
        return 1;
    }

    private static int manualStrike(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "spieler");
        ServerPlayer p = c.getSource().getServer().getPlayerList().getPlayerByName(name);
        if (p == null) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§c" + name + " ist nicht online."));
            return 0;
        }
        int pts = IntegerArgumentType.getInteger(c, "punkte");
        String reason = StringArgumentType.getString(c, "grund");
        Punishments.strike(c.getSource().getServer(), p, pts, reason + " (von " + c.getSource().getTextName() + ")");
        c.getSource().sendSuccess(() -> Component.literal(AutoMod.PREFIX + "§f" + p.getName().getString()
            + " §ahat " + pts + " Strafpunkt(e) bekommen."), true);
        return 1;
    }

    private static int pardon(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        AutoMod.data.strikes.remove(uuid);
        AutoMod.data.mutes.remove(uuid);
        AutoMod.data.pending.remove(uuid);
        AutoMod.dirty = true;
        String name = AutoMod.data.name(uuid);
        c.getSource().sendSuccess(() -> Component.literal(AutoMod.PREFIX + "§aStrafpunkte und Mute von §f" + name + "§a geloescht."), true);
        return 1;
    }

    private static int mute(CommandContext<CommandSourceStack> c, String reason) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        long sec = Durations.parse(StringArgumentType.getString(c, "dauer"));
        if (sec == Durations.INVALID) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§cUngueltige Dauer. Beispiele: 10m, 1h, 1d, perm"));
            return 0;
        }
        Punishments.mute(uuid, sec, reason, c.getSource().getTextName());
        String name = AutoMod.data.name(uuid);
        ServerPlayer p = c.getSource().getServer().getPlayerList().getPlayer(UUID.fromString(uuid));
        if (p != null) p.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§cDu wurdest fuer §f" + Durations.format(sec)
            + " §cstummgeschaltet. §7Grund: §f" + reason));
        Notifier.log("Mute", name + " von " + c.getSource().getTextName() + " fuer " + Durations.format(sec) + ": " + reason);
        c.getSource().sendSuccess(() -> Component.literal(AutoMod.PREFIX + "§f" + name + " §agemutet fuer " + Durations.format(sec) + "."), true);
        return 1;
    }

    private static int unmute(CommandContext<CommandSourceStack> c) {
        String uuid = resolve(c);
        if (uuid == null) return 0;
        String name = AutoMod.data.name(uuid);
        if (AutoMod.data.mutes.remove(uuid) == null) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§c" + name + " ist nicht gemutet."));
            return 0;
        }
        AutoMod.dirty = true;
        ServerPlayer p = c.getSource().getServer().getPlayerList().getPlayer(UUID.fromString(uuid));
        if (p != null) p.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§aDu kannst wieder schreiben."));
        c.getSource().sendSuccess(() -> Component.literal(AutoMod.PREFIX + "§f" + name + " §akann wieder schreiben."), true);
        return 1;
    }

    private static int owner(CommandContext<CommandSourceStack> c) {
        BlockPos pos = BlockPosArgument.getBlockPos(c, "pos");
        ServerLevel level = c.getSource().getLevel();
        String id = BlockWatch.id(level.getBlockState(pos));
        UUID owner = BlockWatch.owners.get(AutoMod.dimId(level), pos, id);
        String text = owner == null
            ? "§7" + id + " bei " + BlockWatch.fmt(level, pos) + ": §fBesitzer unbekannt (natuerlich oder vor der Mod gesetzt)"
            : "§7" + id + " bei " + BlockWatch.fmt(level, pos) + ": §fgesetzt von §e" + AutoMod.data.name(owner.toString());
        ok(c.getSource(), text);
        return 1;
    }

    // ================================================================ Spieler

    private static int trust(CommandContext<CommandSourceStack> c, boolean add) throws CommandSyntaxException {
        ServerPlayer self = c.getSource().getPlayerOrException();
        String other = resolve(c);
        if (other == null) return 0;
        String me = self.getUUID().toString();
        if (other.equals(me)) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§cDir selbst musst du nicht vertrauen."));
            return 0;
        }
        Set<String> set = AutoMod.data.trust.computeIfAbsent(me, k -> new LinkedHashSet<>());
        boolean changed = add ? set.add(other) : set.remove(other);
        if (set.isEmpty()) AutoMod.data.trust.remove(me);
        AutoMod.dirty = true;
        String name = AutoMod.data.name(other);
        ok(c.getSource(), add
            ? (changed ? "§f" + name + " §adarf jetzt deine Bloecke und Kisten nutzen." : "§f" + name + " §7steht schon auf deiner Liste.")
            : (changed ? "§f" + name + " §ewird wieder gemeldet, wenn er deine Bloecke abbaut." : "§f" + name + " §7stand nicht auf deiner Liste."));
        return 1;
    }

    private static int trustList(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer self = c.getSource().getPlayerOrException();
        Set<String> set = AutoMod.data.trust.getOrDefault(self.getUUID().toString(), Set.of());
        List<String> names = set.stream().map(AutoMod.data::name).toList();
        List<String> trustsMe = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : AutoMod.data.trust.entrySet()) {
            if (e.getValue().contains(self.getUUID().toString())) trustsMe.add(AutoMod.data.name(e.getKey()));
        }
        ok(c.getSource(), "§7Du vertraust: §f" + (names.isEmpty() ? "niemandem" : String.join(", ", names))
            + "\n§7Dir vertrauen: §f" + (trustsMe.isEmpty() ? "niemand" : String.join(", ", trustsMe)));
        return 1;
    }

    // ================================================================ Helfer

    /** Spielername -> UUID (auch offline, sofern der Spieler schon mal da war). */
    private static String resolve(CommandContext<CommandSourceStack> c) {
        String name = StringArgumentType.getString(c, "spieler");
        ServerPlayer online = c.getSource().getServer().getPlayerList().getPlayerByName(name);
        if (online != null) {
            AutoMod.data.names.put(online.getUUID().toString(), online.getName().getString());
            return online.getUUID().toString();
        }
        String uuid = AutoMod.data.uuidByName(name);
        if (uuid == null) {
            c.getSource().sendFailure(Component.literal(AutoMod.PREFIX + "§cSpieler §f" + name + "§c ist unbekannt."));
        }
        return uuid;
    }

    private static void ok(CommandSourceStack src, String text) {
        src.sendSuccess(() -> Component.literal(AutoMod.PREFIX + text), false);
    }

    private static String onOff(boolean b) {
        return b ? "§aan" : "§caus";
    }
}
