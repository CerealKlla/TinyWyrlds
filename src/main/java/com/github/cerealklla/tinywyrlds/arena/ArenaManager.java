package com.github.cerealklla.tinywyrlds.arena;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceData;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Runs every generated arena's rule list (design-document.md "Arenas", 2026-11-30). Every half second, for each
 * arena with a player somewhere in its Wyrld (an empty Wyrld's chunks may be unloaded, which would read as
 * "everything's dead"), each not-yet-fired rule's event is checked and, if met, its actions run once.
 *
 * <p>Events: {@code enter} (a player inside the footprint minus its outer wall), {@code lever <tag>} (a player
 * right-clicked a tagged lever/button inside the arena -- recorded by {@link #onRightClickBlock}), {@code talked
 * <group>} (an arena NPC conversation ended -- recorded by the NPC side), {@code after <rule> <s>}, {@code boss
 * <group> <%>}, {@code remaining <group> <n>}, {@code alldead}, {@code bossdead <group>}. Actions: {@code flip},
 * {@code spawn}, {@code npc}, {@code say}, {@code resetonleave}. Boss bars are shown to players inside the arena.
 */
public final class ArenaManager {

    private static final int INTERVAL_TICKS = 10;
    private static final int ENTER_INSET = 1;

    /** Live boss bars, keyed arenaId + "/" + group. Rebuilt on demand after a restart. */
    private final Map<String, ServerBossEvent> bossBars = new HashMap<>();

    /**
     * Registers a freshly stamped arena. Called by the generator; {@code spec} is snapshotted, so editing the
     * print's rules later never changes a fight already generated.
     */
    public static void register(MinecraftServer server, UUID wyrldId, String printName, BlockPos min, BlockPos maxExclusive,
                                List<ArenaData.Spot> spots, List<Identifier> defaultMobs, ArenaSpec spec) {
        ArenaData.get(server).add(wyrldId, printName, min, maxExclusive, spots, defaultMobs, spec);
        TinyWyrldsMod.LOGGER.info("Arena '{}' registered in Wyrld {} ({} rule(s), {} marker spot(s))",
                printName, wyrldId, spec.rules().size(), spots.size());
    }

    /** For the NPC side (stage 3): an arena NPC conversation in {@code group} ended. */
    public static void recordTalked(MinecraftServer server, UUID arenaId, String group) {
        ArenaData data = ArenaData.get(server);
        data.all().stream().filter(a -> a.arenaId.equals(arenaId)).findFirst().ifPresent(arena -> {
            if (arena.talkedGroups.add(group)) {
                data.changed();
            }
        });
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % INTERVAL_TICKS != 0) {
            return;
        }
        ServerLevel level = server.getLevel(WyrldSpaceDimension.KEY);
        if (level == null) {
            return;
        }
        ArenaData data = ArenaData.get(server);
        WyrldSpaceData space = WyrldSpaceData.get(server);
        List<ServerPlayer> inWyrldSpace = level.players();
        java.util.Set<String> liveBars = new java.util.HashSet<>();
        for (ArenaData.Arena arena : data.all()) {
            if (space.getInstance(arena.wyrldId).isEmpty()) {
                continue;
            }
            List<ServerPlayer> inWyrld = inWyrldSpace.stream()
                    .filter(p -> space.instanceAt(p.getBlockX(), p.getBlockZ()).map(i -> i.id().equals(arena.wyrldId)).orElse(false))
                    .toList();
            if (inWyrld.isEmpty()) {
                continue;
            }
            List<ServerPlayer> inArena = inWyrld.stream().filter(p -> arena.contains(p.blockPosition(), 0)).toList();
            boolean changed = tickArena(server, level, arena, inWyrld, inArena);
            updateBossBars(level, arena, inArena, liveBars);
            if (changed) {
                data.changed();
            }
        }
        // Bars whose arena/boss is gone, or whose Wyrld nobody is in any more.
        bossBars.entrySet().removeIf(entry -> {
            if (liveBars.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().removeAllPlayers();
            return true;
        });
    }

    private boolean tickArena(MinecraftServer server, ServerLevel level, ArenaData.Arena arena, List<ServerPlayer> inWyrld,
                              List<ServerPlayer> inArena) {
        long now = server.overworld().getGameTime();
        boolean changed = false;
        for (ArenaRule rule : arena.spec.rules()) {
            if (arena.firedAt.containsKey(rule.id()) || !triggered(level, arena, rule.trigger(), inArena, now)) {
                continue;
            }
            arena.firedAt.put(rule.id(), now);
            changed = true;
            TinyWyrldsMod.LOGGER.info("Arena '{}' in Wyrld {}: rule {} fired", arena.printName, arena.wyrldId, rule.describe());
            for (ArenaRule.Action action : rule.actions()) {
                run(server, level, arena, action, inArena);
            }
        }
        // Lever pulls / finished conversations are one-shot signals: consumed once every rule has had its look.
        if (!arena.pulledLevers.isEmpty() || !arena.talkedGroups.isEmpty()) {
            arena.pulledLevers.clear();
            arena.talkedGroups.clear();
            changed = true;
        }
        return changed;
    }

    private boolean triggered(ServerLevel level, ArenaData.Arena arena, ArenaRule.Trigger trigger, List<ServerPlayer> inArena, long now) {
        return switch (trigger.kind()) {
            case ENTER -> inArena.stream().anyMatch(p -> arena.contains(p.blockPosition(), ENTER_INSET));
            case LEVER -> arena.pulledLevers.contains(trigger.target());
            case TALKED -> arena.talkedGroups.contains(trigger.target());
            case AFTER -> Optional.ofNullable(arena.firedAt.get(trigger.target()))
                    .map(firedAt -> now - firedAt >= trigger.amount() * 20L).orElse(false);
            case BOSS -> boss(level, arena, trigger.target())
                    .map(boss -> boss.getHealth() <= boss.getMaxHealth() * trigger.amount() / 100.0).orElse(false);
            case REMAINING -> arena.spawned.containsKey(trigger.target())
                    && alive(level, arena.spawned.get(trigger.target())) <= trigger.amount();
            case ALLDEAD -> !arena.spawned.isEmpty()
                    && arena.spawned.values().stream().allMatch(ids -> alive(level, ids) == 0)
                    && level.getEntitiesOfClass(Mob.class, bounds(arena), m -> m.isAlive() && m instanceof Enemy).isEmpty();
            case BOSSDEAD -> arena.bosses.containsKey(trigger.target()) && boss(level, arena, trigger.target()).isEmpty();
        };
    }

    private void run(MinecraftServer server, ServerLevel level, ArenaData.Arena arena, ArenaRule.Action action, List<ServerPlayer> inArena) {
        switch (action.kind()) {
            case FLIP -> com.github.cerealklla.tinywyrlds.api.TinyWyrlds.toggleState(arena.wyrldId, action.target());
            case SPAWN -> spawnGroup(level, arena, action.target());
            case NPC -> ArenaNpcs.spawn(level, arena, action.target());
            case SAY -> inArena.forEach(p -> p.sendSystemMessage(Component.literal(action.target())));
            case RESETONLEAVE -> {
                WyrldSpaceData space = WyrldSpaceData.get(server);
                space.getInstance(arena.wyrldId).ifPresent(instance -> space.putInstance(instance.withResetOnLeave(true)));
            }
        }
    }

    private void spawnGroup(ServerLevel level, ArenaData.Arena arena, String group) {
        List<ArenaData.Spot> spots = arena.spots.stream()
                .filter(s -> s.group().equals(group) && s.kind().equals("ENEMY")).toList();
        if (spots.isEmpty()) {
            TinyWyrldsMod.LOGGER.warn("Arena '{}': 'spawn {}' -- no enemy markers in that group.", arena.printName, group);
            return;
        }
        ArenaSpec.BossSpec boss = arena.spec.bosses().get(group);
        List<UUID> ids = arena.spawned.computeIfAbsent(group, g -> new ArrayList<>());
        for (ArenaData.Spot spot : spots) {
            Identifier type = boss != null ? boss.entityType() : mobFor(level, arena, group);
            Entity entity = BuiltInRegistries.ENTITY_TYPE.getOptional(type).map(t -> t.create(level, EntitySpawnReason.MOB_SUMMONED)).orElse(null);
            if (entity == null) {
                TinyWyrldsMod.LOGGER.warn("Arena '{}': can't spawn '{}' for group {}.", arena.printName, type, group);
                continue;
            }
            entity.snapTo(spot.pos().getX() + 0.5, spot.pos().getY(), spot.pos().getZ() + 0.5, level.getRandom().nextFloat() * 360.0F, 0.0F);
            if (entity instanceof Mob mob) {
                mob.setPersistenceRequired();
            }
            if (boss != null && entity instanceof LivingEntity living) {
                var maxHealth = living.getAttribute(Attributes.MAX_HEALTH);
                if (maxHealth != null) {
                    maxHealth.setBaseValue(boss.health());
                }
                living.setHealth((float) boss.health());
                living.setCustomName(Component.literal(boss.name()));
                living.setCustomNameVisible(true);
                arena.bosses.put(group, entity.getUUID());
            }
            level.addFreshEntity(entity);
            ids.add(entity.getUUID());
            if (boss != null) {
                break; // one boss per boss group, at its first marker
            }
        }
    }

    private static Identifier mobFor(ServerLevel level, ArenaData.Arena arena, String group) {
        Identifier configured = arena.spec.groupMobs().get(group);
        if (configured != null) {
            return configured;
        }
        if (!arena.defaultMobs.isEmpty()) {
            return arena.defaultMobs.get(level.getRandom().nextInt(arena.defaultMobs.size()));
        }
        return BuiltInRegistries.ENTITY_TYPE.getKey(EntityType.ZOMBIE);
    }

    private static Optional<LivingEntity> boss(ServerLevel level, ArenaData.Arena arena, String group) {
        UUID id = arena.bosses.get(group);
        if (id == null) {
            return Optional.empty();
        }
        return level.getEntity(id) instanceof LivingEntity living && living.isAlive() ? Optional.of(living) : Optional.empty();
    }

    private static int alive(ServerLevel level, List<UUID> ids) {
        int count = 0;
        for (UUID id : ids) {
            Entity entity = level.getEntity(id);
            if (entity != null && entity.isAlive()) {
                count++;
            }
        }
        return count;
    }

    private static AABB bounds(ArenaData.Arena arena) {
        return new AABB(arena.min.getX(), arena.min.getY(), arena.min.getZ(),
                arena.maxExclusive.getX(), arena.maxExclusive.getY(), arena.maxExclusive.getZ());
    }

    private void updateBossBars(ServerLevel level, ArenaData.Arena arena, List<ServerPlayer> inArena, java.util.Set<String> liveBars) {
        for (String group : arena.bosses.keySet()) {
            Optional<LivingEntity> boss = boss(level, arena, group);
            if (boss.isEmpty()) {
                continue;
            }
            String key = arena.arenaId + "/" + group;
            liveBars.add(key);
            ServerBossEvent bar = bossBars.computeIfAbsent(key, k -> new ServerBossEvent(UUID.randomUUID(),
                    boss.get().getDisplayName(), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10));
            bar.setProgress(Math.max(0f, Math.min(1f, boss.get().getHealth() / boss.get().getMaxHealth())));
            for (ServerPlayer player : List.copyOf(bar.getPlayers())) {
                if (!inArena.contains(player)) {
                    bar.removePlayer(player);
                }
            }
            inArena.forEach(bar::addPlayer);
        }
    }

    /** A player right-clicking a tagged lever/button inside an arena -> that arena's {@code lever <tag>} event. */
    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isShiftKeyDown()
                || !(event.getLevel() instanceof ServerLevel level) || !level.dimension().equals(WyrldSpaceDimension.KEY)
                || !(level.getBlockEntity(event.getPos()) instanceof com.github.cerealklla.tinywyrlds.wyrldprint.interactive.TaggedInteractiveBlockEntity tagged)
                || tagged.tag().isBlank()) {
            return;
        }
        ArenaData data = ArenaData.get(level.getServer());
        for (ArenaData.Arena arena : data.all()) {
            if (arena.contains(event.getPos(), 0) && arena.pulledLevers.add(tagged.tag())) {
                data.changed();
            }
        }
    }
}
