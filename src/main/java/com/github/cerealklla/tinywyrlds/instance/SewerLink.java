package com.github.cerealklla.tinywyrlds.instance;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;

/**
 * What a generated Wyrld instance knows about the sewer it belongs to -- added 2026-11-30 for
 * Myssions' sewer quests (explicit user request: "NPCs in a town where there is a sewer present ...
 * check if a dungeon got generated below the sewer and grant quests to do things in the sewers").
 * Stored flat on {@link WyrldInstanceRecord}'s JSON.
 *
 * <ul>
 * <li>{@code rootTunnelGroup} -- the Tunnel door group this instance ultimately hangs under: set on
 * the Tunnel's own instance when its door generates it, and copied onto every lower floor from the
 * instance its Dungeon Entrance door sits in. Lets a kill anywhere below be traced back to the town
 * whose sewer it is.</li>
 * <li>{@code dungeonEntranceCount} -- how many Dungeon Entrance doors were linked when this instance
 * was stamped ("the sewer has a way down").</li>
 * <li>{@code enemySpots} -- every ENEMY marker position stamped in this instance, so a quest can top
 * up mobs at the same places the dungeon itself spawns them.</li>
 * <li>{@code floorDepth} -- 0 for the sewer itself, 1 for a floor directly below it, and so on.</li>
 * <li>{@code exitPortals} -- every exit portal cell stamped here (the ways back up), for the sewer rescue
 * quest's lost child to head toward.</li>
 * </ul>
 */
public record SewerLink(Optional<UUID> rootTunnelGroup, int dungeonEntranceCount, List<BlockPos> enemySpots, int floorDepth,
                        List<BlockPos> exitPortals) {

    public static final SewerLink NONE = new SewerLink(Optional.empty(), 0, List.of(), 0, List.of());

    public static final MapCodec<SewerLink> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            UUIDUtil.CODEC.optionalFieldOf("root_tunnel_group").forGetter(SewerLink::rootTunnelGroup),
            Codec.INT.optionalFieldOf("dungeon_entrance_count", 0).forGetter(SewerLink::dungeonEntranceCount),
            BlockPos.CODEC.listOf().optionalFieldOf("enemy_spots", List.of()).forGetter(SewerLink::enemySpots),
            Codec.INT.optionalFieldOf("floor_depth", 0).forGetter(SewerLink::floorDepth),
            BlockPos.CODEC.listOf().optionalFieldOf("exit_portals", List.of()).forGetter(SewerLink::exitPortals)
    ).apply(i, SewerLink::new));

    public SewerLink {
        enemySpots = List.copyOf(enemySpots);
        exitPortals = List.copyOf(exitPortals);
    }

    /** @param depth 0 for the sewer itself, 1 for the floor directly below it, and so on. */
    public SewerLink withRootTunnelGroup(UUID groupId, int depth) {
        return new SewerLink(Optional.ofNullable(groupId), dungeonEntranceCount, enemySpots, depth, exitPortals);
    }

    public SewerLink withStamped(int newDungeonEntranceCount, List<BlockPos> newEnemySpots, List<BlockPos> newExitPortals) {
        return new SewerLink(rootTunnelGroup, newDungeonEntranceCount, newEnemySpots, floorDepth, newExitPortals);
    }
}
