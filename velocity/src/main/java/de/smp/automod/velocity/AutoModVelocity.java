package de.smp.automod.velocity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.smp.automod.common.ReconnectDetector;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.Logger;

import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * SimpleAutoMod fuer Velocity: erkennt das Auto-Reconnect des NoRisk Clients auf dem Proxy.
 * Der Proxy sieht auch Versuche, die nie beim Survival-Server ankommen (z. B. waehrend er neu startet).
 */
@Plugin(
    id = "simpleautomod-velocity",
    name = "SimpleAutoMod (Velocity)",
    version = BuildInfo.VERSION,
    description = "Erkennt Auto-Reconnect (NoRisk Client) auf dem Proxy",
    authors = {"QuasarHafen"}
)
public final class AutoModVelocity {

    static final String PREFIX = "§8[§6AutoMod§8] §r";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final ProxyServer proxy;
    private final Logger log;
    private final Path dataDir;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SimpleAutoMod-Velocity-IO");
        t.setDaemon(true);
        return t;
    });
    private HttpClient http;

    private Config config = new Config();
    private final ReconnectDetector detector = new ReconnectDetector(null);
    private final Map<UUID, String> lastKickReason = new ConcurrentHashMap<>();
    private final Map<UUID, Long> blockedUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> count = new ConcurrentHashMap<>();

    // ================================================================ Config

    static final class Config {
        boolean enabled = true;
        /** Ingame-Meldungen an Spieler mit dieser Permission ... */
        String alertPermission = "simpleautomod.alerts";
        /** ... und an diese Spieler (Namen), auch ohne Permission. */
        List<String> alertPlayers = new ArrayList<>();
        /** Nur melden, wenn mehrere Stufen in Folge passen. */
        boolean onlyCertain = false;
        /** Alles in plugins/simpleautomod-velocity/automod.log schreiben. */
        boolean logFile = true;
        /** Discord-Webhook, leer = aus. */
        String discordWebhook = "";
        String discordName = "AutoMod (Proxy)";
        /** Erkannten Auto-Reconnect so viele Sekunden lang ablehnen (0 = aus). */
        int blockSeconds = 0;
        /** Nur blockieren, wenn der letzte Kick einen dieser Texte enthielt (leer = immer). */
        List<String> blockAfterKickContaining = new ArrayList<>(List.of(
            "idle", "idling", "afk", "inaktiv", "untätig"));
        /** Diese Spieler werden ignoriert (z. B. AFK-Bots). */
        List<String> exemptPlayers = new ArrayList<>();
        ReconnectDetector.Settings detection = new ReconnectDetector.Settings();
    }

    @Inject
    public AutoModVelocity(ProxyServer proxy, Logger log, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.log = log;
        this.dataDir = dataDir;
    }

    private void loadConfig() {
        Path file = dataDir.resolve("config.json");
        Config c = null;
        try {
            Files.createDirectories(dataDir);
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file)) { c = GSON.fromJson(r, Config.class); }
            }
        } catch (Exception e) {
            log.error("Konnte {} nicht lesen – nutze Standardwerte", file, e);
            config = new Config();
            detector.setSettings(config.detection);
            return;
        }
        if (c == null) c = new Config();
        if (c.detection == null) c.detection = new ReconnectDetector.Settings();
        if (c.alertPlayers == null) c.alertPlayers = new ArrayList<>();
        if (c.exemptPlayers == null) c.exemptPlayers = new ArrayList<>();
        if (c.blockAfterKickContaining == null) c.blockAfterKickContaining = new ArrayList<>();
        config = c;
        detector.setSettings(c.detection);
        try (Writer w = Files.newBufferedWriter(file)) { GSON.toJson(c, w); } catch (Exception e) {
            log.error("Konnte {} nicht speichern", file, e);
        }
    }

    // ================================================================ Lifecycle

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        loadConfig();
        proxy.getCommandManager().register(
            proxy.getCommandManager().metaBuilder("automodproxy").aliases("amp").plugin(this).build(),
            new ReloadCommand());
        proxy.getScheduler().buildTask(this, () -> {
            long now = System.currentTimeMillis();
            detector.cleanup(now);
            blockedUntil.values().removeIf(t -> t < now);
        }).repeat(5, TimeUnit.MINUTES).schedule();
        log.info("SimpleAutoMod (Velocity) {} geladen", BuildInfo.VERSION);
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent e) {
        io.shutdown();
    }

    private final class ReloadCommand implements SimpleCommand {
        @Override
        public void execute(Invocation inv) {
            loadConfig();
            inv.source().sendMessage(LEGACY.deserialize(PREFIX + "§aKonfiguration neu geladen."));
        }

        @Override
        public boolean hasPermission(Invocation inv) {
            return inv.source().hasPermission("simpleautomod.admin");
        }
    }

    // ================================================================ Events

    @Subscribe
    public void onKicked(KickedFromServerEvent e) {
        e.getServerKickReason().ifPresent(reason ->
            lastKickReason.put(e.getPlayer().getUniqueId(), PlainTextComponentSerializer.plainText().serialize(reason)));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        if (!config.enabled) return;
        UUID id = e.getPlayer().getUniqueId();
        String reason = lastKickReason.remove(id);
        detector.onDisconnect(id, System.currentTimeMillis(), reason);
    }

    @Subscribe
    public void onLogin(LoginEvent e) {
        if (!config.enabled || !e.getResult().isAllowed()) return;
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        ReconnectDetector.Result r = detector.onConnect(id, now);
        if (!r.suspected() || isExempt(p)) return;
        if (config.onlyCertain && r.confidence() != ReconnectDetector.Confidence.CERTAIN) return;

        int n = count.merge(id, 1, Integer::sum);
        String how = r.confidence() == ReconnectDetector.Confidence.CERTAIN ? "sicher" : "wahrscheinlich";
        String text = p.getUsername() + " verbindet sich " + how + " per Auto-Reconnect: " + r.describe()
            + (n > 1 ? " – " + n + ". Mal seit Proxy-Start" : "");
        if (r.chain() <= 2) alert(text);
        else writeLog(text);

        if (config.blockSeconds > 0) {
            Long until = blockedUntil.get(id);
            if (until == null || now > until) {
                if (!kickReasonMatches(r.lastReason())) return;
                until = now + config.blockSeconds * 1000L;
                blockedUntil.put(id, until);
            }
            long left = (until - now + 999) / 1000;
            e.setResult(ResultedEvent.ComponentResult.denied(LEGACY.deserialize(
                "§cAuto-Reconnect ist hier nicht erlaubt.\n§7Bitte schalte Auto-Reconnect im Client aus und verbinde dich in §f"
                    + left + " s §7selbst neu.")));
            // Ein abgelehnter Login loest kein normales Verbindungsende aus -> selbst eintragen,
            // damit die naechste Stufe (10 s, 15 s ...) als Fortsetzung erkannt wird.
            detector.onDisconnect(id, now, r.lastReason());
        }
    }

    private boolean kickReasonMatches(String reason) {
        List<String> list = config.blockAfterKickContaining;
        if (list.isEmpty()) return true;
        if (reason == null) return false;
        String low = reason.toLowerCase(Locale.ROOT);
        return list.stream().anyMatch(s -> low.contains(s.toLowerCase(Locale.ROOT)));
    }

    private boolean isExempt(Player p) {
        return config.exemptPlayers.stream().anyMatch(n -> n.equalsIgnoreCase(p.getUsername()));
    }

    // ================================================================ Meldungen

    private void alert(String text) {
        Component c = LEGACY.deserialize(PREFIX + "§6Auto-Reconnect§7: §f" + text);
        for (Player p : proxy.getAllPlayers()) {
            boolean named = config.alertPlayers.stream().anyMatch(n -> n.equalsIgnoreCase(p.getUsername()));
            if (named || p.hasPermission(config.alertPermission)) p.sendMessage(c);
        }
        log.info("[Auto-Reconnect] {}", text);
        writeLog(text);
        discord(text);
    }

    private void writeLog(String text) {
        if (!config.logFile) return;
        String line = LocalDateTime.now().format(TS) + " [Auto-Reconnect] " + text + System.lineSeparator();
        Path file = dataDir.resolve("automod.log");
        io.execute(() -> {
            try {
                Files.createDirectories(dataDir);
                Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (Exception e) {
                log.warn("Konnte {} nicht schreiben: {}", file, e.toString());
            }
        });
    }

    private void discord(String text) {
        String url = config.discordWebhook;
        if (url == null || url.isBlank()) return;
        JsonObject body = new JsonObject();
        body.addProperty("username", config.discordName);
        body.addProperty("content", "**Auto-Reconnect**: " + text.replace("@", "@\u200B"));
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        body.add("allowed_mentions", mentions);
        String json = body.toString();
        io.execute(() -> {
            try {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url.trim()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) log.warn("Discord-Webhook antwortet {}: {}", res.statusCode(), res.body());
            } catch (Exception e) {
                log.warn("Discord-Webhook fehlgeschlagen: {}", e.toString());
            }
        });
    }
}
