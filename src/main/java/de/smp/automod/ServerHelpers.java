package de.smp.automod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Kleine Helfer fuer den Server-Alltag: Reports, neue Spieler, Lava/Feuer/TNT, Kills, Ankuendigungen. */
final class ServerHelpers {

    private static final Map<UUID, Long> lastReport = new HashMap<>();
    private static final Map<UUID, Long> lastDanger = new HashMap<>();
    private static int nextAnnouncement;

    private ServerHelpers() {}

    // ================================================================ /report

    /** @return Fehlermeldung oder null, wenn der Report abgeschickt wurde. */
    static String report(MinecraftServer server, ServerPlayer from, String target, String reason) {
        AutoModConfig.Reports c = AutoMod.config.reports;
        if (!c.enabled) return "Reports sind auf diesem Server ausgeschaltet.";
        if (target.equalsIgnoreCase(from.getName().getString())) return "Du kannst dich nicht selbst melden.";
        long now = System.currentTimeMillis();
        Long last = lastReport.get(from.getUUID());
        if (last != null && now - last < c.cooldownSeconds * 1000L) {
            return "Bitte warte noch " + ((c.cooldownSeconds * 1000L - (now - last)) / 1000 + 1) + " s bis zum naechsten Report.";
        }
        lastReport.put(from.getUUID(), now);

        ServerPlayer t = server.getPlayerList().getPlayerByName(target);
        String where = t == null ? "offline" : BlockWatch.fmt(t.level(), t.blockPosition());
        Notifier.alert(server, "Report", from.getName().getString() + " meldet " + target + " (" + where + "): " + reason);
        return null;
    }

    // ================================================================ Neue Spieler

    static void onFirstJoin(MinecraftServer server, ServerPlayer p) {
        AutoModConfig.Joins c = AutoMod.config.joins;
        String name = p.getName().getString();
        if (c.alertFirstJoin) Notifier.alert(server, "Neuer Spieler", name + " ist zum ersten Mal auf dem Server.");
        if (c.welcomeMessage != null && !c.welcomeMessage.isBlank()) {
            p.sendSystemMessage(Component.literal(AutoMod.PREFIX + c.welcomeMessage.replace("{player}", name)));
        }
    }

    // ================================================================ Lava / Feuer / TNT an fremden Bauten

    static void onUseDangerous(MinecraftServer server, ServerPlayer p, ServerLevel level, BlockPos pos, ItemStack stack) {
        AutoModConfig.Danger c = AutoMod.config.danger;
        if (!c.enabled || stack.isEmpty() || AutoMod.isExempt(p)) return;
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (!c.items.contains(itemId)) return;

        long now = System.currentTimeMillis();
        Long last = lastDanger.get(p.getUUID());
        if (last != null && now - last < c.cooldownSeconds * 1000L) return;

        String dim = AutoMod.dimId(level);
        String me = p.getUUID().toString();
        Map<UUID, Integer> foreign = new HashMap<>();
        int r = Math.max(1, Math.min(8, c.radius));
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    m.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    UUID owner = BlockWatch.owners.get(dim, m, BlockWatch.id(level.getBlockState(m)));
                    if (owner == null || owner.equals(p.getUUID())) continue;
                    if (AutoMod.data.trusts(owner.toString(), me)) continue;
                    foreign.merge(owner, 1, Integer::sum);
                }
            }
        }
        int total = foreign.values().stream().mapToInt(Integer::intValue).sum();
        if (total < c.minForeignBlocks) return;

        lastDanger.put(p.getUUID(), now);
        StringBuilder owners = new StringBuilder();
        foreign.forEach((u, n) -> owners.append(owners.isEmpty() ? "" : ", ").append(AutoMod.data.name(u.toString())));
        Notifier.alert(server, "Gefahr", p.getName().getString() + " benutzt " + itemId.replace("minecraft:", "")
            + " an einem fremden Bau (" + owners + ") bei " + BlockWatch.fmt(level, pos));
        Punishments.strike(server, p, c.strikePoints, "Lava/Feuer/TNT an fremdem Bau");
    }

    // ================================================================ Kills

    static void onDeath(LivingEntity victim, DamageSource source) {
        Entity killer = source.getEntity();
        if (!(killer instanceof ServerPlayer k)) return;
        MinecraftServer server = k.level().getServer();
        AutoModConfig.Kills c = AutoMod.config.kills;
        String kName = k.getName().getString();

        if (victim instanceof ServerPlayer v) {
            if (v == k || !c.alertPvp) return;
            Notifier.alert(server, "PvP", kName + " hat " + v.getName().getString() + " getoetet bei "
                + BlockWatch.fmt(k.level(), v.blockPosition()));
            if (!AutoMod.isExempt(k)) Punishments.strike(server, k, c.pvpStrikePoints, "PvP-Kill an " + v.getName().getString());
            return;
        }

        if (c.alertPetKill && victim instanceof OwnableEntity pet) {
            EntityReference<LivingEntity> ref = pet.getOwnerReference();
            if (ref == null) return;
            UUID owner = ref.getUUID();
            if (owner == null || owner.equals(k.getUUID())) return;
            if (AutoMod.data.trusts(owner.toString(), k.getUUID().toString())) return;
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString().replace("minecraft:", "");
            Notifier.alert(server, "Haustier getoetet", kName + " hat " + type + " von " + AutoMod.data.name(owner.toString())
                + " getoetet bei " + BlockWatch.fmt(k.level(), victim.blockPosition()));
            if (!AutoMod.isExempt(k)) Punishments.strike(server, k, c.petKillStrikePoints, "fremdes Haustier getoetet");
            ServerPlayer o = server.getPlayerList().getPlayer(owner);
            if (o != null) o.sendSystemMessage(Component.literal(AutoMod.PREFIX + "§c" + kName + " hat dein Tier (" + type + ") getoetet."));
        }
    }

    // ================================================================ Ankuendigungen

    static void tick(MinecraftServer server, long ticks) {
        AutoModConfig.Announcements c = AutoMod.config.announcements;
        if (!c.enabled || c.messages.isEmpty() || c.intervalMinutes <= 0) return;
        if (ticks % (c.intervalMinutes * 1200L) != 0) return;
        if (server.getPlayerList().getPlayers().isEmpty()) return;
        List<String> list = c.messages;
        String text = list.get(nextAnnouncement++ % list.size());
        server.getPlayerList().broadcastSystemMessage(Component.literal(AutoMod.PREFIX + text), false);
    }

    static void forget(UUID u) {
        lastReport.remove(u);
        lastDanger.remove(u);
    }
}
