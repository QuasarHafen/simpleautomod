package de.smp.automod;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/** Meldungen an Admins ingame, in logs/automod.log und an einen Discord-Webhook. */
final class Notifier {

    /** OP-Level 2, wie bei SimpleJail. */
    static final Predicate<CommandSourceStack> ADMIN = src -> Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(src);

    private static final Path LOG_FILE = FabricLoader.getInstance().getGameDir().resolve("logs").resolve("automod.log");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SimpleAutoMod-IO");
        t.setDaemon(true);
        return t;
    });
    private static HttpClient http;

    private Notifier() {}

    static boolean isAdmin(ServerPlayer p) {
        try {
            return ADMIN.test(p.createCommandSourceStack());
        } catch (Exception e) {
            return false;
        }
    }

    /** Meldung an Admins (ingame), Logdatei und Discord. */
    static void alert(MinecraftServer server, String category, String text) {
        AutoModConfig.General g = AutoMod.config.general;
        Component c = Component.literal(AutoMod.PREFIX + "§6" + category + "§7: §f" + text);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            boolean named = g.alertPlayers.stream().anyMatch(n -> n.equalsIgnoreCase(p.getName().getString()));
            if (named || (g.alertOps && isAdmin(p))) p.sendSystemMessage(c);
        }
        AutoMod.LOG.info("[{}] {}", category, strip(text));
        log(category, text);
        discord(category, text);
    }

    /** Nur in die Logdatei (z. B. jeder einzelne fremd abgebaute Block). */
    static void log(String category, String text) {
        if (!AutoMod.config.general.logFile) return;
        String line = LocalDateTime.now().format(TS) + " [" + category + "] " + strip(text) + System.lineSeparator();
        IO.execute(() -> {
            try {
                Files.createDirectories(LOG_FILE.getParent());
                Files.writeString(LOG_FILE, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (Exception e) {
                AutoMod.LOG.warn("Konnte {} nicht schreiben: {}", LOG_FILE, e.toString());
            }
        });
    }

    private static void discord(String category, String text) {
        String url = AutoMod.config.general.discordWebhook;
        if (url == null || url.isBlank()) return;
        JsonObject body = new JsonObject();
        body.addProperty("username", AutoMod.config.general.discordName);
        body.addProperty("content", "**" + category + "**: " + strip(text).replace("@", "@\u200B"));
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray()); // niemanden pingen
        body.add("allowed_mentions", mentions);
        String json = body.toString();
        IO.execute(() -> {
            try {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url.trim()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) {
                    AutoMod.LOG.warn("Discord-Webhook antwortet {}: {}", res.statusCode(), res.body());
                }
            } catch (Exception e) {
                AutoMod.LOG.warn("Discord-Webhook fehlgeschlagen: {}", e.toString());
            }
        });
    }

    /** Entfernt §-Farbcodes. */
    static String strip(String s) {
        return s.replaceAll("§.", "");
    }
}
