package de.smp.automod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Dauerhafte Daten in config/simpleautomod-data.json (Strafpunkte, Mutes, Vertrauen, Namen). */
public class ModData {

    /** UUID -> letzter bekannter Name */
    Map<String, String> names = new LinkedHashMap<>();
    /** UUID -> Strafpunkte */
    Map<String, List<Strike>> strikes = new LinkedHashMap<>();
    /** UUID -> Mute */
    Map<String, Mute> mutes = new LinkedHashMap<>();
    /** Besitzer-UUID -> UUIDs, die seine Bloecke abbauen duerfen */
    Map<String, Set<String>> trust = new LinkedHashMap<>();
    /** UUID -> Befehle, die beim naechsten Login ausgefuehrt werden (Spieler war offline) */
    Map<String, List<String>> pending = new LinkedHashMap<>();
    /** UUID -> Admin-Notizen */
    Map<String, List<Note>> notes = new LinkedHashMap<>();

    static class Note {
        long time;
        String by;
        String text;

        Note() {}

        Note(long time, String by, String text) {
            this.time = time;
            this.by = by;
            this.text = text;
        }
    }

    static class Strike {
        long time;
        int points;
        String reason;

        Strike() {}

        Strike(long time, int points, String reason) {
            this.time = time;
            this.points = points;
            this.reason = reason;
        }
    }

    static class Mute {
        /** Zeitpunkt in ms, -1 = unbefristet */
        long until;
        String reason;
        String by;
    }

    // ------------------------------------------------------------------ Helfer

    int points(String uuid, long now, int decayDays) {
        List<Strike> l = strikes.get(uuid);
        if (l == null) return 0;
        long max = decayDays * 86_400_000L;
        l.removeIf(s -> decayDays > 0 && now - s.time > max);
        return l.stream().mapToInt(s -> s.points).sum();
    }

    String uuidByName(String name) {
        for (Map.Entry<String, String> e : names.entrySet()) {
            if (e.getValue().equalsIgnoreCase(name)) return e.getKey();
        }
        return null;
    }

    String name(String uuid) {
        return names.getOrDefault(uuid, uuid.substring(0, 8));
    }

    boolean trusts(String owner, String other) {
        Set<String> s = trust.get(owner);
        return s != null && s.contains(other);
    }

    Mute activeMute(String uuid, long now) {
        Mute m = mutes.get(uuid);
        if (m == null) return null;
        if (m.until >= 0 && m.until <= now) {
            mutes.remove(uuid);
            AutoMod.dirty = true;
            return null;
        }
        return m;
    }

    // ------------------------------------------------------------------ IO

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("simpleautomod-data.json");

    static ModData load() {
        if (!Files.exists(FILE)) return new ModData();
        try (Reader r = Files.newBufferedReader(FILE)) {
            ModData d = GSON.fromJson(r, ModData.class);
            if (d == null) d = new ModData();
            if (d.names == null) d.names = new LinkedHashMap<>();
            if (d.strikes == null) d.strikes = new LinkedHashMap<>();
            if (d.mutes == null) d.mutes = new LinkedHashMap<>();
            if (d.trust == null) d.trust = new LinkedHashMap<>();
            if (d.pending == null) d.pending = new LinkedHashMap<>();
            if (d.notes == null) d.notes = new LinkedHashMap<>();
            // Gson liefert eigene Set-/List-Typen, fuer Aenderungen in normale Collections umwandeln
            d.trust.replaceAll((k, v) -> new LinkedHashSet<>(v));
            d.strikes.replaceAll((k, v) -> new ArrayList<>(v));
            d.pending.replaceAll((k, v) -> new ArrayList<>(v));
            d.notes.replaceAll((k, v) -> new ArrayList<>(v));
            return d;
        } catch (Exception e) {
            AutoMod.LOG.error("Konnte {} nicht lesen – starte mit leeren Daten", FILE, e);
            return new ModData();
        }
    }

    static void save(ModData d) {
        try {
            Files.createDirectories(FILE.getParent());
            Path tmp = FILE.resolveSibling("simpleautomod-data.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp)) { GSON.toJson(d, w); }
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            AutoMod.LOG.error("Konnte {} nicht speichern", FILE, e);
        }
    }
}
