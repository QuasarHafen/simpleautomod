package de.smp.automod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Einstellungen aus config/simpleautomod.json.
 * Fehlende Felder werden beim Laden mit den Standardwerten ergaenzt und zurueckgeschrieben.
 */
public class AutoModConfig {

    General general = new General();
    Chat chat = new Chat();
    Xray xray = new Xray();
    Grief grief = new Grief();
    Strikes strikes = new Strikes();
    Reports reports = new Reports();
    Joins joins = new Joins();
    Danger danger = new Danger();
    Kills kills = new Kills();
    Announcements announcements = new Announcements();
    Reconnect reconnect = new Reconnect();

    // ------------------------------------------------------------------ Bereiche

    static class General {
        /** OPs (Level 2) werden weder gefiltert noch bestraft. */
        boolean exemptOps = true;
        /** Diese Spielernamen sind zusaetzlich ausgenommen. */
        List<String> exemptPlayers = new ArrayList<>();
        /** Meldungen ingame an alle OPs (Level 2). */
        boolean alertOps = true;
        /** Zusaetzliche Spieler (Namen), die Meldungen bekommen, auch ohne OP. */
        List<String> alertPlayers = new ArrayList<>();
        /** Alles nach logs/automod.log schreiben. */
        boolean logFile = true;
        /** Discord-Webhook-URL, leer = aus. */
        String discordWebhook = "";
        /** Name, unter dem der Webhook postet. */
        String discordName = "AutoMod";
    }

    static class Chat {
        boolean enabled = true;
        /** Woerter, die im Chat nicht erlaubt sind. Ein * am Ende erlaubt beliebige Endungen (z. B. "idiot*"). */
        List<String> blockedWords = new ArrayList<>(List.of(
            "hurensohn*", "wichser", "fotze", "spast*", "missgeburt*", "nigger*", "nigga*", "schwuchtel*",
            "fick dich", "fuck you", "kys", "kill yourself", "bastard*", "arschloch*", "behindert*"));
        /** Zusaetzliche Java-Regex-Muster (werden auf den Originaltext in Kleinbuchstaben angewendet). */
        List<String> blockedPatterns = new ArrayList<>();
        int wordPoints = 1;

        /** Mehr als maxMessages Nachrichten in spamWindowSeconds = Spam. */
        int maxMessages = 5;
        int spamWindowSeconds = 8;
        /** Dieselbe Nachricht oefter als maxDuplicates-mal in duplicateWindowSeconds = Spam. */
        int maxDuplicates = 2;
        int duplicateWindowSeconds = 45;
        int spamPoints = 1;

        /** Nachrichten mit mindestens capsMinLetters Buchstaben und mehr als capsMaxRatio Grossbuchstaben werden blockiert. */
        boolean blockCaps = true;
        int capsMinLetters = 8;
        double capsMaxRatio = 0.7;
        int capsPoints = 0;

        /** Server-IPs und fremde Links blockieren. */
        boolean blockAds = true;
        List<String> allowedDomains = new ArrayList<>(List.of(
            "youtube.com", "youtu.be", "modrinth.com", "curseforge.com", "github.com", "minecraft.wiki", "imgur.com"));
        int adPoints = 2;
    }

    static class Xray {
        boolean enabled = true;
        /** Zeitfenster in Minuten. */
        int windowMinutes = 20;
        /** Erzbloecke im Umkreis von veinDistance Bloecken zaehlen als dieselbe Ader. */
        int veinDistance = 4;
        /** Nach einer Meldung so lange keine neue fuer denselben Spieler und dasselbe Erz. */
        int cooldownMinutes = 20;
        /** Strafpunkte pro Meldung. 0 = nur melden (empfohlen, X-Ray-Verdacht immer selbst pruefen). */
        int strikePoints = 0;
        /** Erzgruppe -> Bloecke und erlaubte Adern pro Zeitfenster. */
        Map<String, OreGroup> ores = defaultOres();

        private static Map<String, OreGroup> defaultOres() {
            Map<String, OreGroup> m = new LinkedHashMap<>();
            m.put("Diamant", new OreGroup(6, "minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"));
            m.put("Antiker Schrott", new OreGroup(5, "minecraft:ancient_debris"));
            m.put("Smaragd", new OreGroup(8, "minecraft:emerald_ore", "minecraft:deepslate_emerald_ore"));
            return m;
        }
    }

    static class OreGroup {
        int maxVeins;
        List<String> blocks;

        OreGroup() {}

        OreGroup(int maxVeins, String... blocks) {
            this.maxVeins = maxVeins;
            this.blocks = new ArrayList<>(List.of(blocks));
        }
    }

    static class Grief {
        boolean enabled = true;
        /** Gesetzte Bloecke merken (noetig fuer Grief-Erkennung und /automod owner). */
        boolean trackPlacedBlocks = true;
        int windowMinutes = 5;
        /** So viele fremde Bloecke im Zeitfenster abbauen = Grief-Verdacht. */
        int maxForeignBlocks = 20;
        int strikePoints = 2;
        /** Besitzer benachrichtigen, wenn jemand seine Bloecke abbaut (gesammelt, hoechstens einmal pro Minute). */
        boolean notifyOwner = true;
        /** Jede fremd abgebaute Block in die Logdatei schreiben. */
        boolean logForeignBreaks = true;
        /** So viele fremde Kisten/Container im Zeitfenster oeffnen = Meldung. 0 = aus. */
        int maxForeignContainers = 8;
        /** Bloecke, die nicht zaehlen (Felder, Fackeln usw.). Ein * am Ende erlaubt beliebige Endungen. */
        List<String> ignoreBlocks = new ArrayList<>(List.of(
            "minecraft:wheat", "minecraft:carrots", "minecraft:potatoes", "minecraft:beetroots",
            "minecraft:melon", "minecraft:pumpkin", "minecraft:sugar_cane", "minecraft:bamboo",
            "minecraft:cactus", "minecraft:kelp*", "minecraft:nether_wart", "minecraft:sweet_berry_bush",
            "minecraft:cocoa", "minecraft:torch", "minecraft:wall_torch", "minecraft:scaffolding",
            "minecraft:*_sapling", "minecraft:short_grass", "minecraft:tall_grass"));
    }

    static class Strikes {
        /** Nach so vielen Tagen verfaellt ein Strafpunkt wieder. */
        int decayDays = 7;
        /**
         * Stufen: sobald die Punkte eines Spielers eine Schwelle erreichen, passiert die Aktion.
         * Aktionen: warn, mute, kick, jail, command
         */
        List<Step> escalation = new ArrayList<>(List.of(
            new Step(2, "warn", "", ""),
            new Step(4, "mute", "10m", ""),
            new Step(6, "mute", "1h", ""),
            new Step(8, "jail", "1h", ""),
            new Step(12, "jail", "1d", "")));
        /** Befehl fuer die Aktion "jail" (SimpleJail). Platzhalter: {player} {duration} {reason} */
        String jailCommand = "jail {player} {duration} AutoMod: {reason}";
    }

    static class Step {
        int points;
        String action;
        /** Dauer fuer mute/jail, z. B. 10m, 1h, 1d oder perm. */
        String duration;
        /** Nur fuer action "command": Befehl ohne /, Platzhalter {player} {duration} {reason}. */
        String command;

        Step() {}

        Step(int points, String action, String duration, String command) {
            this.points = points;
            this.action = action;
            this.duration = duration;
            this.command = command;
        }
    }

    static class Reports {
        /** /report <spieler> <grund> fuer alle Spieler. */
        boolean enabled = true;
        /** Wartezeit zwischen zwei Reports desselben Spielers. */
        int cooldownSeconds = 60;
    }

    static class Joins {
        /** Meldung, wenn ein Spieler zum ersten Mal auf den Server kommt (seit Installation der Mod). */
        boolean alertFirstJoin = true;
        /** Begruessung im Chat fuer neue Spieler, leer = aus. Platzhalter {player}. */
        String welcomeMessage = "§aWillkommen auf Kriese SMP, §f{player}§a! §7Regeln: kein Griefen, kein Klauen, kein X-Ray. Probleme? §f/report";
    }

    static class Danger {
        /** Lava, Feuer und TNT in der Naehe fremder Bauten melden. */
        boolean enabled = true;
        /** Suchradius um die Stelle, an der das Item benutzt wird. */
        int radius = 4;
        /** Ab so vielen fremden Bloecken im Radius gilt es als "an einem fremden Bau". */
        int minForeignBlocks = 3;
        List<String> items = new ArrayList<>(List.of(
            "minecraft:lava_bucket", "minecraft:flint_and_steel", "minecraft:fire_charge", "minecraft:tnt"));
        /** Strafpunkte pro Meldung (0 = nur melden). */
        int strikePoints = 0;
        /** Hoechstens eine Meldung pro Spieler in so vielen Sekunden. */
        int cooldownSeconds = 30;
    }

    static class Kills {
        /** Meldung, wenn ein Spieler einen anderen toetet. */
        boolean alertPvp = true;
        int pvpStrikePoints = 0;
        /** Meldung, wenn jemand ein fremdes gezaehmtes Tier (Hund, Katze, Pferd ...) toetet. */
        boolean alertPetKill = true;
        int petKillStrikePoints = 2;
    }

    static class Announcements {
        /** Regelmaessige Hinweise im Chat. */
        boolean enabled = true;
        int intervalMinutes = 20;
        List<String> messages = new ArrayList<>(List.of(
            "§7Griefing, Klauen und X-Ray werden automatisch erkannt und gemeldet.",
            "§7Freunde duerfen an deinen Bauten mitarbeiten? §f/automod trust <name>",
            "§7Probleme mit einem Spieler? §f/report <name> <grund> §7– die Admins bekommen eine Nachricht.",
            "§7Lies dir die Serverregeln durch und hab Spass auf Kriese SMP!"));
    }

    static class Reconnect {
        /** Auto-Reconnect (NoRisk Client: 5 s, 10 s, 15 s, 30 s, dann 60 s) erkennen. */
        boolean enabled = true;
        /** Admins/Log/Discord benachrichtigen. */
        boolean alert = true;
        /** Nur melden, wenn mehrere Stufen in Folge passen (weniger Fehlalarme, erkennt aber den einfachen AFK-Kick nicht). */
        boolean onlyCertain = false;
        /** Strafpunkte pro Erkennung (0 = keine). */
        int strikePoints = 0;
        /**
         * Erkannten Auto-Reconnect direkt wieder trennen, so viele Sekunden lang nach dem letzten Verbindungsende (0 = aus).
         * Der Client probiert es dann mit 10 s, 15 s, 30 s, 60 s weiter.
         */
        int blockSeconds = 0;
        /** Nur blockieren, wenn der Spieler vorher wegen AFK-Timeout (server.properties: player-idle-timeout) rausflog. */
        boolean blockOnlyAfterAfk = true;
        /** Diese Spieler (z. B. AFK-Bots) werden ignoriert. */
        List<String> exemptPlayers = new ArrayList<>();
        /** Abstaende und Toleranzen der Erkennung. */
        de.smp.automod.common.ReconnectDetector.Settings detection = new de.smp.automod.common.ReconnectDetector.Settings();
    }

    // ------------------------------------------------------------------ IO

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("simpleautomod.json");

    static AutoModConfig load() {
        AutoModConfig c = null;
        if (Files.exists(FILE)) {
            try (Reader r = Files.newBufferedReader(FILE)) {
                c = GSON.fromJson(r, AutoModConfig.class);
            } catch (Exception e) {
                AutoMod.LOG.error("Konnte {} nicht lesen – nutze Standardwerte (Datei bleibt unveraendert)", FILE, e);
                return new AutoModConfig();
            }
        }
        if (c == null) c = new AutoModConfig();
        if (c.general == null) c.general = new General();
        if (c.chat == null) c.chat = new Chat();
        if (c.xray == null) c.xray = new Xray();
        if (c.grief == null) c.grief = new Grief();
        if (c.strikes == null) c.strikes = new Strikes();
        if (c.reports == null) c.reports = new Reports();
        if (c.joins == null) c.joins = new Joins();
        if (c.danger == null) c.danger = new Danger();
        if (c.kills == null) c.kills = new Kills();
        if (c.announcements == null) c.announcements = new Announcements();
        if (c.reconnect == null) c.reconnect = new Reconnect();
        if (c.reconnect.detection == null) c.reconnect.detection = new de.smp.automod.common.ReconnectDetector.Settings();
        if (c.xray.ores == null) c.xray.ores = new LinkedHashMap<>();
        c.strikes.escalation.sort((a, b) -> Integer.compare(a.points, b.points));
        save(c); // neue Felder ergaenzen
        return c;
    }

    static void save(AutoModConfig c) {
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer w = Files.newBufferedWriter(FILE)) { GSON.toJson(c, w); }
        } catch (Exception e) {
            AutoMod.LOG.error("Konnte {} nicht speichern", FILE, e);
        }
    }
}
