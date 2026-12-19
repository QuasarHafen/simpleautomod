package de.smp.automod;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Merkt sich, wer welchen Block gesetzt hat (kompakt: 16 Byte pro Block).
 * Wert = (Spieler-Index << 32) | Hash der Block-ID, damit ein spaeter anders
 * entstandener Block an derselben Stelle nicht falsch zugeordnet wird.
 */
final class BlockOwners {

    static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("simpleautomod-blocks.dat");
    private static final int VERSION = 1;

    private final List<UUID> players = new ArrayList<>();
    private final Map<UUID, Integer> playerIndex = new HashMap<>();
    private final Map<String, Long2LongOpenHashMap> dims = new HashMap<>();
    boolean dirty;

    void put(String dim, BlockPos pos, UUID owner, String blockId) {
        int idx = playerIndex.computeIfAbsent(owner, u -> { players.add(u); return players.size() - 1; });
        long value = ((long) idx << 32) | (blockId.hashCode() & 0xFFFFFFFFL);
        dims.computeIfAbsent(dim, d -> new Long2LongOpenHashMap()).put(pos.asLong(), value);
        dirty = true;
    }

    /** @return Besitzer oder null, wenn unbekannt oder der Block nicht mehr derselbe ist. */
    UUID get(String dim, BlockPos pos, String blockId) {
        Long2LongOpenHashMap m = dims.get(dim);
        if (m == null || !m.containsKey(pos.asLong())) return null;
        long v = m.get(pos.asLong());
        if ((int) v != blockId.hashCode()) return null;
        int idx = (int) (v >>> 32);
        return idx < players.size() ? players.get(idx) : null;
    }

    void remove(String dim, BlockPos pos) {
        Long2LongOpenHashMap m = dims.get(dim);
        if (m != null && m.containsKey(pos.asLong())) {
            m.remove(pos.asLong());
            dirty = true;
        }
    }

    long size() {
        long n = 0;
        for (Long2LongOpenHashMap m : dims.values()) n += m.size();
        return n;
    }

    // ------------------------------------------------------------------ IO

    void load() {
        if (!Files.exists(FILE)) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(FILE))))) {
            if (in.readInt() != VERSION) return;
            int np = in.readInt();
            for (int i = 0; i < np; i++) {
                UUID u = new UUID(in.readLong(), in.readLong());
                playerIndex.put(u, players.size());
                players.add(u);
            }
            int nd = in.readInt();
            for (int i = 0; i < nd; i++) {
                String dim = in.readUTF();
                int n = in.readInt();
                Long2LongOpenHashMap m = new Long2LongOpenHashMap(Math.max(16, n));
                for (int k = 0; k < n; k++) m.put(in.readLong(), in.readLong());
                dims.put(dim, m);
            }
            AutoMod.LOG.info("{} gesetzte Bloecke geladen", size());
        } catch (Exception e) {
            AutoMod.LOG.error("Konnte {} nicht lesen – Blockbesitz startet leer", FILE, e);
        }
    }

    void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Path tmp = FILE.resolveSibling("simpleautomod-blocks.dat.tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp))))) {
                out.writeInt(VERSION);
                out.writeInt(players.size());
                for (UUID u : players) { out.writeLong(u.getMostSignificantBits()); out.writeLong(u.getLeastSignificantBits()); }
                out.writeInt(dims.size());
                for (Map.Entry<String, Long2LongOpenHashMap> e : dims.entrySet()) {
                    out.writeUTF(e.getKey());
                    out.writeInt(e.getValue().size());
                    for (Long2LongMap.Entry en : e.getValue().long2LongEntrySet()) {
                        out.writeLong(en.getLongKey());
                        out.writeLong(en.getLongValue());
                    }
                }
            }
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (Exception e) {
            AutoMod.LOG.error("Konnte {} nicht speichern", FILE, e);
        }
    }
}
