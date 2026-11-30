package com.github.cerealklla.tinywyrlds.arena;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Live state of every generated arena (design-document.md "Arenas", 2026-11-30) -- kept in the world save so
 * a fight in progress survives a restart: which rules have fired (and when, for {@code after}), what each group
 * spawned, which levers players pulled and which NPC conversations ended since the last check. Removed when its
 * Wyrld is deleted.
 */
public final class ArenaData extends SavedData {

    public static final SavedDataType<ArenaData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(TinyWyrldsMod.MODID, "arena_data"),
            ArenaData::new,
            codec());

    /** One spawn marker inside an arena. @param kind "ENEMY" or "FRIENDLY". */
    public record Spot(BlockPos pos, String kind, String group) {
        static final Codec<Spot> CODEC = RecordCodecBuilder.create(i -> i.group(
                BlockPos.CODEC.fieldOf("pos").forGetter(Spot::pos),
                Codec.STRING.fieldOf("kind").forGetter(Spot::kind),
                Codec.STRING.optionalFieldOf("group", "").forGetter(Spot::group)
        ).apply(i, Spot::new));
    }

    /** One generated arena. Mutable -- the ticker updates it in place and marks {@link ArenaData} dirty. */
    public static final class Arena {
        public final UUID arenaId;
        public final UUID wyrldId;
        public final String printName;
        public final BlockPos min;
        public final BlockPos maxExclusive;
        public final List<Spot> spots;
        public final List<Identifier> defaultMobs;
        public final ArenaSpec spec;
        public final Map<String, Long> firedAt;
        public final Map<String, List<UUID>> spawned;
        public final Map<String, UUID> bosses;
        public final Set<String> pulledLevers;
        public final Set<String> talkedGroups;

        Arena(UUID arenaId, UUID wyrldId, String printName, BlockPos min, BlockPos maxExclusive, List<Spot> spots,
              List<Identifier> defaultMobs, ArenaSpec spec, Map<String, Long> firedAt, Map<String, List<UUID>> spawned,
              Map<String, UUID> bosses, Set<String> pulledLevers, Set<String> talkedGroups) {
            this.arenaId = arenaId;
            this.wyrldId = wyrldId;
            this.printName = printName;
            this.min = min;
            this.maxExclusive = maxExclusive;
            this.spots = List.copyOf(spots);
            this.defaultMobs = List.copyOf(defaultMobs);
            this.spec = spec;
            this.firedAt = new HashMap<>(firedAt);
            this.spawned = new HashMap<>();
            spawned.forEach((group, ids) -> this.spawned.put(group, new ArrayList<>(ids)));
            this.bosses = new HashMap<>(bosses);
            this.pulledLevers = new HashSet<>(pulledLevers);
            this.talkedGroups = new HashSet<>(talkedGroups);
        }

        public boolean contains(BlockPos pos, int inset) {
            return pos.getX() >= min.getX() + inset && pos.getX() < maxExclusive.getX() - inset
                    && pos.getZ() >= min.getZ() + inset && pos.getZ() < maxExclusive.getZ() - inset
                    && pos.getY() >= min.getY() && pos.getY() < maxExclusive.getY();
        }

        static final Codec<Arena> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.CODEC.fieldOf("arena_id").forGetter(a -> a.arenaId),
                UUIDUtil.CODEC.fieldOf("wyrld_id").forGetter(a -> a.wyrldId),
                Codec.STRING.fieldOf("print_name").forGetter(a -> a.printName),
                BlockPos.CODEC.fieldOf("min").forGetter(a -> a.min),
                BlockPos.CODEC.fieldOf("max_exclusive").forGetter(a -> a.maxExclusive),
                Spot.CODEC.listOf().fieldOf("spots").forGetter(a -> a.spots),
                Identifier.CODEC.listOf().optionalFieldOf("default_mobs", List.of()).forGetter(a -> a.defaultMobs),
                ArenaSpec.CODEC.fieldOf("spec").forGetter(a -> a.spec),
                Codec.unboundedMap(Codec.STRING, Codec.LONG).optionalFieldOf("fired_at", Map.of()).forGetter(a -> a.firedAt),
                Codec.unboundedMap(Codec.STRING, UUIDUtil.CODEC.listOf()).optionalFieldOf("spawned", Map.of()).forGetter(a -> a.spawned),
                Codec.unboundedMap(Codec.STRING, UUIDUtil.CODEC).optionalFieldOf("bosses", Map.of()).forGetter(a -> a.bosses),
                Codec.STRING.listOf().xmap(l -> (Set<String>) new HashSet<>(l), s -> List.copyOf(s))
                        .optionalFieldOf("pulled_levers", Set.of()).forGetter(a -> a.pulledLevers),
                Codec.STRING.listOf().xmap(l -> (Set<String>) new HashSet<>(l), s -> List.copyOf(s))
                        .optionalFieldOf("talked_groups", Set.of()).forGetter(a -> a.talkedGroups)
        ).apply(i, Arena::new));
    }

    private final Map<UUID, Arena> arenas;

    private ArenaData() {
        this(new HashMap<>());
    }

    private ArenaData(Map<UUID, Arena> arenas) {
        this.arenas = arenas;
    }

    private static Codec<ArenaData> codec() {
        return Arena.CODEC.listOf().xmap(
                list -> {
                    Map<UUID, Arena> map = new HashMap<>();
                    list.forEach(a -> map.put(a.arenaId, a));
                    return new ArenaData(map);
                },
                data -> List.copyOf(data.arenas.values()));
    }

    public static ArenaData get(MinecraftServer server) {
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    public void add(UUID wyrldId, String printName, BlockPos min, BlockPos maxExclusive, List<Spot> spots,
                    List<Identifier> defaultMobs, ArenaSpec spec) {
        UUID id = UUID.randomUUID();
        arenas.put(id, new Arena(id, wyrldId, printName, min, maxExclusive, spots, defaultMobs, spec,
                Map.of(), Map.of(), Map.of(), Set.of(), Set.of()));
        setDirty();
    }

    public List<Arena> all() {
        return List.copyOf(arenas.values());
    }

    public void removeForWyrld(UUID wyrldId) {
        if (arenas.values().removeIf(a -> a.wyrldId.equals(wyrldId))) {
            setDirty();
        }
    }

    /** Callers mutate an {@link Arena} in place, then call this. */
    public void changed() {
        setDirty();
    }
}
