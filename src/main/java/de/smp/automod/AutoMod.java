package de.smp.automod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SimpleAutoMod – serverseitige Auto-Moderation fuer Fabric:
 * Chat-Filter, Anti-X-Ray, Grief-Erkennung und Strafen-Eskalation (Mute, Kick, SimpleJail).
 */
public class AutoMod implements ModInitializer {

    static final Logger LOG = LoggerFactory.getLogger("SimpleAutoMod");
    static final String PREFIX = "§8[§6AutoMod§8] §r";

    static AutoModConfig config = new AutoModConfig();
    static ModData data = new ModData();
    static boolean dirty;

    private static long ticks;
    /** Spieler -> Tick, ab dem ausstehende Strafen beim Login ausgefuehrt werden */
    private static final Map<UUID, Long> pendingJoin = new HashMap<>();

    @Override
    public void onInitialize() {
        reload();
        data = ModData.load();
        BlockWatch.owners.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) -> AutoModCommands.register(dispatcher));
        ServerTickEvents.END_SERVER_TICK.register(AutoMod::tick);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> saveAll());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(server, handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ReconnectWatch.onDisconnect(server, handler.getPlayer());
            UUID u = handler.getPlayer().getUUID();
            ChatFilter.forget(u);
            BlockWatch.forget(u);
            ServerHelpers.forget(u);
            pendingJoin.remove(u);
        });

        // Chat (inkl. Mute)
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
            ChatFilter.allow(((ServerLevel) sender.level()).getServer(), sender, message.signedContent()));
        // /me und /say ebenfalls filtern
        ServerMessageEvents.ALLOW_COMMAND_MESSAGE.register((message, source, params) -> {
            ServerPlayer p = source.getPlayer();
            return p == null || ChatFilter.allow(source.getServer(), p, message.signedContent());
        });

        // Bloecke
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (player instanceof ServerPlayer sp && world instanceof ServerLevel level) {
                BlockWatch.onBreak(level.getServer(), sp, level, pos, state);
            }
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (player instanceof ServerPlayer sp && world instanceof ServerLevel level) {
                BlockPos pos = hit.getBlockPos();
                BlockWatch.onUseBlock(level.getServer(), sp, level, pos);
                ItemStack stack = player.getItemInHand(hand);
                ServerHelpers.onUseDangerous(level.getServer(), sp, level, pos, stack);
                if (stack.getItem() instanceof BlockItem bi) {
                    BlockWatch.beforePlace(sp, level, pos, pos.relative(hit.getDirection()), bi.getBlock());
                }
            }
            return InteractionResult.PASS;
        });

        // PvP- und Haustier-Kills
        ServerLivingEntityEvents.AFTER_DEATH.register(ServerHelpers::onDeath);

        LOG.info("SimpleAutoMod geladen");
    }

    static void reload() {
        config = AutoModConfig.load();
        ChatFilter.rebuild();
        ReconnectWatch.reload();
    }

    // ================================================================ Events

    private static void onJoin(MinecraftServer server, ServerPlayer p) {
        String uuid = p.getUUID().toString();
        String name = p.getName().getString();
        if (!data.names.containsKey(uuid)) ServerHelpers.onFirstJoin(server, p);
        ReconnectWatch.onJoin(server, p);
        if (!name.equals(data.names.get(uuid))) {
            data.names.put(uuid, name);
            dirty = true;
        }
        if (data.pending.containsKey(uuid)) pendingJoin.put(p.getUUID(), ticks + 60); // 3 s nach dem Login
    }

    private static void tick(MinecraftServer server) {
        ticks++;
        BlockWatch.tick(server);
        ServerHelpers.tick(server, ticks);
        if (!later.isEmpty()) {
            List<Later> due = new ArrayList<>();
            later.removeIf(l -> { if (ticks >= l.at()) { due.add(l); return true; } return false; });
            for (Later l : due) {
                try { l.action().run(); } catch (Exception e) { LOG.warn("Verzoegerte Aktion fehlgeschlagen", e); }
            }
        }
        if (ticks % 6000 == 0) ReconnectWatch.cleanup(); // alle 5 min
        if (ticks % 20 == 0) ReconnectWatch.tickActivity(server);

        if (!pendingJoin.isEmpty()) {
            List<UUID> due = new ArrayList<>();
            pendingJoin.forEach((u, t) -> { if (ticks >= t) due.add(u); });
            for (UUID u : due) {
                pendingJoin.remove(u);
                List<String> cmds = data.pending.remove(u.toString());
                dirty = true;
                if (cmds != null) for (String cmd : cmds) Punishments.runCommand(server, u, cmd);
            }
        }

        if (ticks % 1200 == 0) BlockWatch.flushOwnerNotes(server);       // jede Minute
        if (dirty && ticks % 600 == 0) { ModData.save(data); dirty = false; }  // alle 30 s
        if (BlockWatch.owners.dirty && ticks % 12000 == 0) BlockWatch.owners.save(); // alle 10 min
    }

    private record Later(long at, Runnable action) {}
    private static final List<Later> later = new ArrayList<>();

    /** Fuehrt {@code action} in {@code delayTicks} Ticks auf dem Server-Thread aus. */
    static void later(int delayTicks, Runnable action) {
        later.add(new Later(ticks + Math.max(1, delayTicks), action));
    }

    static void saveAll() {
        ModData.save(data);
        dirty = false;
        BlockWatch.owners.save();
    }

    // ================================================================ Helfer

    static boolean isExempt(ServerPlayer p) {
        if (config.general.exemptPlayers.stream().anyMatch(n -> n.equalsIgnoreCase(p.getName().getString()))) return true;
        return config.general.exemptOps && Notifier.isAdmin(p);
    }

    static String dimId(ServerLevel level) {
        return level.dimension().identifier().toString();
    }
}
