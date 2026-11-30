package com.github.cerealklla.tinywyrlds.instance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.level.GameType;

/**
 * Per-player attachment (see {@code registration.ModAttachments#WYRLD_DATA}) tracking:
 * <ul>
 * <li>{@code currentWyrldId}/{@code returnPos} -- which real Wyrld instance (if any) a player is
 * currently inside and where to send them back to on {@code WyrldManager#leave}, captured at the
 * moment they entered. {@code returnPos} alone (with {@code currentWyrldId} empty) also covers a
 * player sent directly to the WyrldPrint crafting area, which isn't a real numbered instance --
 * {@code leave()} only ever needs {@code returnPos} to work.</li>
 * <li>{@code wyrldSpawnPos} (added 2026-10-15, explicit user spec: "when inside a wyrld if a
 * player dies they should respawn at the Spawn Point they were given when entering the wyrld") --
 * the exact in-Wyrld position {@code WyrldManager#enterAt} last landed this player at, read by
 * {@code instance.WyrldRespawnListener} to override vanilla's own bed/world-spawn respawn logic
 * while this is set. Deliberately never cleared by {@code leavingAllWyrlds()} -- a stale value
 * sitting here after leaving is harmless (nothing ever reads it once {@code currentWyrldId} is also
 * empty), and clearing it would only add a chance of racing a respawn that's already in flight.</li>
 * <li>{@code craftZoneReturnGameType} -- their gamemode from just before {@code
 * wyrldprint.CreativeZoneTicker} swapped them to Creative while inside the WyrldPrint crafting
 * area, so it can be restored exactly on exit.</li>
 * <li>{@code parents} (added 2026-11-30, explicit user request -- Wyrld-to-Wyrld travel, e.g.
 * dungeon "floors") -- a stack (innermost last) of every level this player is nested inside, each
 * frame holding that level's own {@code currentWyrldId}/{@code returnPos}/{@code wyrldSpawnPos}
 * exactly as they were before the player went one level deeper. Entering a Wyrld while already
 * standing in Wyrld Space pushes the current state; leaving pops it, so exiting floor 2 puts the
 * player back on floor 1 still tracked as being inside floor 1 (its own exit, respawn point,
 * occupancy and Lyfe's minimap all intact). Before this, entering a second Wyrld simply overwrote
 * the single return point, stranding the player in floor 1 with no way out and letting floor 1 be
 * idle-swept from under them.</li>
 * </ul>
 */
public record PlayerWyrldData(Optional<UUID> currentWyrldId, Optional<GlobalPos> returnPos,
                               Optional<BlockPos> wyrldSpawnPos, Optional<GameType> craftZoneReturnGameType,
                               List<ParentFrame> parents) {

    /** One enclosing level of {@link #parents} -- see the class doc. {@code wyrldId} is empty for
     *  the WyrldPrint crafting area (not a real numbered instance). */
    public record ParentFrame(Optional<UUID> wyrldId, Optional<GlobalPos> returnPos, Optional<BlockPos> wyrldSpawnPos) {
        public static final Codec<ParentFrame> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.CODEC.optionalFieldOf("wyrld_id").forGetter(ParentFrame::wyrldId),
                GlobalPos.CODEC.optionalFieldOf("return_pos").forGetter(ParentFrame::returnPos),
                BlockPos.CODEC.optionalFieldOf("wyrld_spawn_pos").forGetter(ParentFrame::wyrldSpawnPos)
        ).apply(instance, ParentFrame::new));
    }

    public PlayerWyrldData {
        parents = List.copyOf(parents);
    }

    private static final Codec<GameType> GAME_TYPE_CODEC = Codec.STRING.xmap(
            s -> GameType.valueOf(s.toUpperCase(Locale.ROOT)),
            type -> type.name().toLowerCase(Locale.ROOT)
    );

    public static final PlayerWyrldData EMPTY = new PlayerWyrldData(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of());

    public static final Codec<PlayerWyrldData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.optionalFieldOf("current_wyrld_id").forGetter(PlayerWyrldData::currentWyrldId),
            GlobalPos.CODEC.optionalFieldOf("return_pos").forGetter(PlayerWyrldData::returnPos),
            BlockPos.CODEC.optionalFieldOf("wyrld_spawn_pos").forGetter(PlayerWyrldData::wyrldSpawnPos),
            GAME_TYPE_CODEC.optionalFieldOf("craft_zone_return_game_type").forGetter(PlayerWyrldData::craftZoneReturnGameType),
            ParentFrame.CODEC.listOf().optionalFieldOf("parents", List.of()).forGetter(PlayerWyrldData::parents)
    ).apply(instance, PlayerWyrldData::new));

    /** @param nested whether the player is currently standing in Wyrld Space (inside another Wyrld
     *  or the crafting area) -- if so, the current state is pushed onto {@link #parents} first. The
     *  caller decides this from the player's real dimension, not from this record, so stale state
     *  left behind by some non-TinyWyrlds teleport out can never be pushed as a fake parent. */
    public PlayerWyrldData enteringWyrld(UUID wyrldId, GlobalPos from, boolean nested) {
        return new PlayerWyrldData(Optional.of(wyrldId), Optional.of(from), wyrldSpawnPos, craftZoneReturnGameType,
                parentsWhenEntering(nested));
    }

    /** Sent directly to the WyrldPrint crafting area -- not a real numbered instance, so {@code
     *  currentWyrldId} stays empty; {@code leave()} only needs {@code returnPos}. Nests the same way
     *  {@link #enteringWyrld} does. */
    public PlayerWyrldData enteringCraftZoneDirectly(GlobalPos from, boolean nested) {
        return new PlayerWyrldData(Optional.empty(), Optional.of(from), wyrldSpawnPos, craftZoneReturnGameType,
                parentsWhenEntering(nested));
    }

    private List<ParentFrame> parentsWhenEntering(boolean nested) {
        if (!nested || (currentWyrldId.isEmpty() && returnPos.isEmpty())) {
            return List.of();
        }
        List<ParentFrame> next = new ArrayList<>(parents);
        next.add(new ParentFrame(currentWyrldId, returnPos, wyrldSpawnPos));
        return next;
    }

    /** Leaving the current level: restores the innermost {@link #parents} frame if there is one
     *  (the player is going back up into it), otherwise clears all Wyrld tracking. */
    public PlayerWyrldData leavingWyrld() {
        if (parents.isEmpty()) {
            return leavingAllWyrlds();
        }
        ParentFrame parent = parents.get(parents.size() - 1);
        return new PlayerWyrldData(parent.wyrldId(), parent.returnPos(),
                parent.wyrldSpawnPos().isPresent() ? parent.wyrldSpawnPos() : wyrldSpawnPos,
                craftZoneReturnGameType, parents.subList(0, parents.size() - 1));
    }

    /** Leaving straight out of every nested level at once (e.g. a Tunnel exit bound to its own
     *  real-world door, which lands outside Wyrld Space entirely). */
    public PlayerWyrldData leavingAllWyrlds() {
        return new PlayerWyrldData(Optional.empty(), Optional.empty(), wyrldSpawnPos, craftZoneReturnGameType, List.of());
    }

    public PlayerWyrldData withWyrldSpawnPos(BlockPos pos) {
        return new PlayerWyrldData(currentWyrldId, returnPos, Optional.of(pos), craftZoneReturnGameType, parents);
    }

    public PlayerWyrldData withCraftZoneReturnGameType(GameType currentGameType) {
        return new PlayerWyrldData(currentWyrldId, returnPos, wyrldSpawnPos, Optional.of(currentGameType), parents);
    }

    public PlayerWyrldData withoutCraftZoneReturnGameType() {
        return new PlayerWyrldData(currentWyrldId, returnPos, wyrldSpawnPos, Optional.empty(), parents);
    }

    /** Every real Wyrld instance this player is inside, innermost included -- the idle sweep
     *  treats all of them as occupied, so an outer floor can't be wiped while someone is deeper in. */
    public List<UUID> allOccupiedWyrldIds() {
        List<UUID> result = new ArrayList<>();
        currentWyrldId.ifPresent(result::add);
        for (ParentFrame frame : parents) {
            frame.wyrldId().ifPresent(result::add);
        }
        return result;
    }
}
