package de.smp.automod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Anti-X-Ray (Erzadern pro Zeit), Grief-Erkennung (fremde Bloecke/Kisten) und Blockbesitz. */
final class BlockWatch {

    static final BlockOwners owners = new BlockOwners();

    // ---------------------------------------------------------------- Zustand (nur im Speicher)

    private record Vein(long time, String dim, int x, int y, int z) {}

    private static final class XrayState {
        final Map<String, Deque<Vein>> veins = new HashMap<>();
        final Map<String, Long> lastAlert = new HashMap<>();
        final Deque<Long> stone = new ArrayDeque<>();
    }

    private static final class GriefState {
        final Deque<Long> foreign = new ArrayDeque<>();
        final Map<String, Integer> victims = new HashMap<>();
        final Deque<Long> containers = new ArrayDeque<>();
        long lastAlert;
        long lastContainerAlert;
    }

    /** Sammelmeldung an einen Besitzer: Abbauer -> Anzahl */
    private static final Map<UUID, Map<String, Integer>> ownerNotes = new HashMap<>();

    private record PendingPlace(ServerLevel level, BlockPos pos, Block block, String before, UUID player) {}

    private static final Map<UUID, XrayState> xray = new HashMap<>();
    private static final Map<UUID, GriefState> grief = new HashMap<>();
    private static final List<PendingPlace> pendingPlaces = new ArrayList<>();

    private BlockWatch() {}

    static String id(Block b) {
        return BuiltInRegistries.BLOCK.getKey(b).toString();
    }

    static String id(BlockState s) {
        return id(s.getBlock());
    }

    // ---------------------------------------------------------------- Setzen erkennen

    /**
     * Wird vor einem Rechtsklick mit einem Block in der Hand aufgerufen. Ob der Block
     * wirklich gesetzt wurde, pruefen wir einen Tick spaeter in {@link #tick}.
     */
    static void beforePlace(ServerPlayer p, ServerLevel level, BlockPos clicked, BlockPos adjacent, Block block) {
        if (!AutoMod.config.grief.trackPlacedBlocks) return;
        for (BlockPos pos : new BlockPos[]{clicked, adjacent}) {
            BlockState s = level.getBlockState(pos);
            pendingPlaces.add(new PendingPlace(level, pos.immutable(), block, id(s), p.getUUID()));
        }
    }

    static void tick(MinecraftServer server) {
        if (!pendingPlaces.isEmpty()) {
            for (PendingPlace pp : pendingPlaces) {
                BlockState now = pp.level().getBlockState(pp.pos());
                String nowId = id(now);
                if (now.is(pp.block()) && !nowId.equals(pp.before())) {
                    owners.put(AutoMod.dimId(pp.level()), pp.pos(), pp.player(), nowId);
                }
            }
            pendingPlaces.clear();
        }
    }

    // ---------------------------------------------------------------- Kisten

    static void onUseBlock(MinecraftServer server, ServerPlayer p, ServerLevel level, BlockPos pos) {
        AutoModConfig.Grief g = AutoMod.config.grief;
        if (!g.enabled || g.maxForeignContainers <= 0 || AutoMod.isExempt(p)) return;
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof Container)) return;
        BlockState state = level.getBlockState(pos);
        UUID owner = owners.get(AutoMod.dimId(level), pos, id(state));
        if (owner == null || owner.equals(p.getUUID())) return;
        if (AutoMod.data.trusts(owner.toString(), p.getUUID().toString())) return;

        String name = p.getName().getString();
        String ownerName = AutoMod.data.name(owner.toString());
        Notifier.log("Kiste", name + " oeffnet " + id(state) + " von " + ownerName + " bei " + fmt(level, pos));

        long now = System.currentTimeMillis();
        GriefState st = grief.computeIfAbsent(p.getUUID(), k -> new GriefState());
        prune(st.containers, now, g.windowMinutes);
        st.containers.addLast(now);
        if (st.containers.size() >= g.maxForeignContainers && now - st.lastContainerAlert > g.windowMinutes * 60_000L) {
            st.lastContainerAlert = now;
            Notifier.alert(server, "Grief-Verdacht", name + " hat " + st.containers.size() + " fremde Container in "
                + g.windowMinutes + " min geoeffnet (zuletzt von " + ownerName + " bei " + fmt(level, pos) + ")");
        }
    }

    // ---------------------------------------------------------------- Abbauen

    static void onBreak(MinecraftServer server, ServerPlayer p, ServerLevel level, BlockPos pos, BlockState state) {
        String dim = AutoMod.dimId(level);
        String blockId = id(state);
        UUID owner = owners.get(dim, pos, blockId);
        owners.remove(dim, pos);

        if (AutoMod.isExempt(p)) return;
        long now = System.currentTimeMillis();
        checkXray(server, p, dim, pos, blockId, now);
        if (owner != null) checkGrief(server, p, level, pos, blockId, owner, now);
    }

    private static void checkXray(MinecraftServer server, ServerPlayer p, String dim, BlockPos pos, String blockId, long now) {
        AutoModConfig.Xray c = AutoMod.config.xray;
        if (!c.enabled) return;
        XrayState st = xray.computeIfAbsent(p.getUUID(), k -> new XrayState());

        if (isStone(blockId)) {
            prune(st.stone, now, c.windowMinutes);
            st.stone.addLast(now);
            return;
        }
        for (Map.Entry<String, AutoModConfig.OreGroup> e : c.ores.entrySet()) {
            AutoModConfig.OreGroup g = e.getValue();
            if (g.blocks == null || !g.blocks.contains(blockId)) continue;

            Deque<Vein> veins = st.veins.computeIfAbsent(e.getKey(), k -> new ArrayDeque<>());
            long window = c.windowMinutes * 60_000L;
            while (!veins.isEmpty() && now - veins.peekFirst().time() > window) veins.pollFirst();

            // Gehoert der Block zu einer schon gezaehlten Ader?
            int d = Math.max(1, c.veinDistance);
            for (Vein v : veins) {
                if (v.dim().equals(dim) && Math.abs(v.x() - pos.getX()) <= d
                    && Math.abs(v.y() - pos.getY()) <= d && Math.abs(v.z() - pos.getZ()) <= d) {
                    return;
                }
            }
            veins.addLast(new Vein(now, dim, pos.getX(), pos.getY(), pos.getZ()));

            if (veins.size() > g.maxVeins) {
                Long last = st.lastAlert.get(e.getKey());
                if (last != null && now - last < c.cooldownMinutes * 60_000L) return;
                st.lastAlert.put(e.getKey(), now);
                prune(st.stone, now, c.windowMinutes);
                String name = p.getName().getString();
                Notifier.alert(server, "X-Ray-Verdacht", name + " hat " + veins.size() + " " + e.getKey() + "-Adern in "
                    + c.windowMinutes + " min gefunden (dabei nur " + st.stone.size() + " Stein abgebaut). Position: "
                    + dim + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
                Punishments.strike(server, p, c.strikePoints, "X-Ray-Verdacht (" + e.getKey() + ")");
            }
            return;
        }
    }

    private static void checkGrief(MinecraftServer server, ServerPlayer p, ServerLevel level, BlockPos pos,
                                   String blockId, UUID owner, long now) {
        AutoModConfig.Grief g = AutoMod.config.grief;
        if (!g.enabled || owner.equals(p.getUUID())) return;
        if (AutoMod.data.trusts(owner.toString(), p.getUUID().toString())) return;
        if (ignored(blockId, g.ignoreBlocks)) return;

        String name = p.getName().getString();
        String ownerName = AutoMod.data.name(owner.toString());
        if (g.logForeignBreaks) {
            Notifier.log("Fremder Block", name + " baut " + blockId + " von " + ownerName + " ab bei " + fmt(level, pos));
        }
        if (g.notifyOwner) {
            ownerNotes.computeIfAbsent(owner, k -> new HashMap<>()).merge(name, 1, Integer::sum);
        }

        GriefState st = grief.computeIfAbsent(p.getUUID(), k -> new GriefState());
        if (prune(st.foreign, now, g.windowMinutes)) st.victims.clear();
        st.foreign.addLast(now);
        st.victims.merge(ownerName, 1, Integer::sum);

        if (st.foreign.size() >= g.maxForeignBlocks && now - st.lastAlert > g.windowMinutes * 60_000L) {
            st.lastAlert = now;
            Notifier.alert(server, "Grief-Verdacht", name + " hat " + st.foreign.size() + " fremde Bloecke in "
                + g.windowMinutes + " min abgebaut " + st.victims + " – zuletzt bei " + fmt(level, pos));
            Punishments.strike(server, p, g.strikePoints, "Grief-Verdacht (fremde Bloecke abgebaut)");
        }
    }

    /** Einmal pro Minute: Besitzer ueber abgebaute Bloecke informieren. */
    static void flushOwnerNotes(MinecraftServer server) {
        if (ownerNotes.isEmpty()) return;
        Iterator<Map.Entry<UUID, Map<String, Integer>>> it = ownerNotes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Map<String, Integer>> e = it.next();
            ServerPlayer owner = server.getPlayerList().getPlayer(e.getKey());
            if (owner == null) { it.remove(); continue; }
            StringBuilder b = new StringBuilder();
            e.getValue().forEach((who, n) -> b.append(b.isEmpty() ? "" : ", ").append(who).append(" (").append(n).append(")"));
            owner.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§eJemand hat deine Bloecke abgebaut: §f" + b
                + " §7– Falls das okay ist: §f/automod trust <name>"));
            it.remove();
        }
    }

    static void forget(UUID player) {
        xray.remove(player);
        grief.remove(player);
    }

    // ---------------------------------------------------------------- Helfer

    /** Entfernt alte Eintraege. @return true, wenn die Liste danach leer ist. */
    private static boolean prune(Deque<Long> d, long now, int minutes) {
        long window = minutes * 60_000L;
        while (!d.isEmpty() && now - d.peekFirst() > window) d.pollFirst();
        return d.isEmpty();
    }

    private static boolean isStone(String id) {
        return id.equals("minecraft:stone") || id.equals("minecraft:deepslate") || id.equals("minecraft:netherrack")
            || id.equals("minecraft:tuff") || id.equals("minecraft:granite") || id.equals("minecraft:diorite")
            || id.equals("minecraft:andesite") || id.equals("minecraft:basalt") || id.equals("minecraft:blackstone");
    }

    static boolean ignored(String id, List<String> patterns) {
        for (String p : patterns) {
            if (p.equals(id)) return true;
            if (p.contains("*")) {
                String re = "\\Q" + p.replace("*", "\\E.*\\Q") + "\\E";
                if (id.matches(re)) return true;
            }
        }
        return false;
    }

    static String fmt(ServerLevel level, BlockPos pos) {
        String dim = AutoMod.dimId(level).replace("minecraft:", "");
        return dim + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
