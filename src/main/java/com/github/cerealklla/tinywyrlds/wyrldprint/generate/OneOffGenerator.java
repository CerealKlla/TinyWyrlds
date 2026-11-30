package com.github.cerealklla.tinywyrlds.wyrldprint.generate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.github.cerealklla.tinywyrlds.instance.WyrldInstanceRecord;
import com.github.cerealklla.tinywyrlds.instance.WyrldManager;
import com.github.cerealklla.tinywyrlds.registration.ModBlocks;
import com.github.cerealklla.tinywyrlds.space.FreeRect;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.ExitPortalPingMarkerEntity;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintCell;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintPoint;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintSpawn;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintStorage;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintType;
import com.github.cerealklla.tinywyrlds.wyrldprint.connector.ConnectorArrowBlock;
import com.github.cerealklla.tinywyrlds.wyrldprint.connector.ConnectorPointSize;
import com.github.cerealklla.tinywyrlds.wyrldprint.connector.FloorConnectorPointBlock;
import com.github.cerealklla.tinywyrlds.wyrldprint.marker.MarkerBlock;
import com.github.cerealklla.tinywyrlds.wyrldprint.marker.MarkerKind;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldEntityEntry;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldLootEntry;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipe;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Real connector-aware "Generate One-off": starts from a saved ENTRANCE when any exist (exactly
 * one, always -- see {@link WyrldPrintType}'s own doc -- falling back to a random ROOM only when
 * no ENTRANCE is saved yet), then repeatedly picks an open connector point ("frontier"), finds
 * another saved WyrldPrint with a compatible point
 * (same wall/floor kind; a wall point also needs an opposite {@link WyrldPrintPoint#facing()}
 * once rotated -- see that field's own doc for the outward-facing convention every sample piece
 * follows), tries all 4 {@link Rotation}s until one lines the two points up with no bounding-box
 * overlap against anything already placed, and stamps it in. Grows until the target room count is
 * reached or growth runs out of attempts ({@code minRooms}/{@code maxRooms} count only {@code ROOM}
 * pieces -- a {@code CONNECTOR} placed in between is extra, not counted toward that target, and
 * neither is the {@code ENTRANCE} itself: "Entrance is a brand new type of prynt, there is no
 * 'always' in that context. [it] does not count against the room count. If I want the possibility
 * of only an entrance I'll set it to 0" -- explicit user spec, 2026-10-14, correcting an initial,
 * wrong assumption that it should count like a ROOM does). A CONNECTOR is preferred between two
 * rooms (65% of the time, when any are saved) purely for variety, with direct room-to-room also
 * valid -- but a connector's own frontier is <b>never</b> extended with another connector (explicit
 * user spec, 2026-10-14: "connectors are meant to sit between rooms"), only with a ROOM, so two
 * connectors can never chain back to back. The ENTRANCE's own frontier is stricter still: it
 * <b>always</b> tries a connector first, never a direct room join, unlike an ordinary ROOM's 65%
 * preference (explicit user spec, 2026-10-14: "there should be a connector attached to the spawn
 * room, not straight into a room").
 *
 * <p><b>There is never a real dead end</b> (explicit user spec, 2026-10-14: "There should never be
 * an unused/dead-end... This inherently might allow a dungeon to exceed the max rooms, that is
 * ok."): once growth stops, a second closing pass resolves every still-open frontier with a 1-door
 * "endcap" ROOM (a saved room with exactly one connector point) instead of leaving a real, unused,
 * closed door behind. An endcap attachment never opens a new frontier (its only point is the one
 * being consumed), so the closing pass is guaranteed to actually terminate, and can push the real
 * room count past {@code maxRooms} -- accepted and expected, not a bug.
 *
 * <p>Everything is planned in a local (forward, lateral, Y) space first -- no real block is
 * touched until the whole layout is decided -- then translated once into a freshly reserved Wyrld
 * sized to fit the final bounding box. Final stamping sorts every cell from every piece by
 * ascending world Y together (not just within one piece), so a door's upper half always finds its
 * support already placed regardless of which piece placed it.
 *
 * <p>{@link com.github.cerealklla.tinywyrlds.wyrldprint.connector.ConnectorPointSize} must match
 * exactly between two joining points (explicit user spec, 2026-10-14: "enforce connector size
 * matches") -- {@code Frontier} carries the gauge of the point it came from, and {@code tryPlace}
 * only ever considers a candidate point of that exact same size, for both wall and floor kinds.
 *
 * <p><b>Honest scope</b>: this does not yet read a WyrldRecipe (loot pools, quest tie-ins -- none
 * of that exists yet); a recipe-driven room/connector pool (rather than uniform random selection)
 * is real, flagged follow-up work, not an oversight.
 */
public final class OneOffGenerator {

    private OneOffGenerator() {
    }

    private static final int MARGIN = 5;
    private static final double PREFER_CONNECTOR_CHANCE = 0.65;
    private static final Rotation[] ALL_ROTATIONS = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90};

    /** Dungeon floors -- explicit user spec, 2026-11-30: an ENTRANCE-type WyrldPrint tagged this
     *  holds a hand-placed {@code DungeonEntranceBlock}; "when you are doing the dungeon generation
     *  and are closing off excess routes you could have a 10% chance to create a DungeonEntrance
     *  instead of closing it off. By convention you would immediately close off any unused
     *  Connectors on that new Entrance room." Only rolled when the recipe's own {@code
     *  maxDungeonDepth} is above 0 (user follow-up, same day). */
    public static final String DUNGEON_ENTRANCE_TAG = "DungeonEntrance";
    private static final double DUNGEON_ENTRANCE_CHANCE = 0.10;

    /** The pieces a Dungeon Entrance roll may place: every ENTRANCE tagged {@link
     *  #DUNGEON_ENTRANCE_TAG}, narrowed to the ones that also carry every one of the recipe's own
     *  tags when any do (so a sewer gets a sewer-styled way down) -- otherwise any of them, so a
     *  single untargeted "way down" room still works for every theme. Empty when {@code
     *  maxDungeonDepth} is 0, which switches the roll off entirely. */
    private static List<WyrldPrintRecord> dungeonEntrancePool(List<String> requiredTags, int maxDungeonDepth) {
        if (maxDungeonDepth <= 0) {
            return List.of();
        }
        List<WyrldPrintRecord> all = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ENTRANCE && r.tags().contains(DUNGEON_ENTRANCE_TAG))
                .toList();
        List<WyrldPrintRecord> themed = all.stream().filter(r -> r.tags().containsAll(requiredTags)).toList();
        return themed.isEmpty() ? all : themed;
    }

    /** The 10% roll itself, for one frontier the closing pass is about to cap off. On success the
     *  placed room's every other connector point is appended to {@code sealOut} -- closed off right
     *  away, never grown from. @return {@code null} when the roll fails, the pool is empty, or no
     *  Dungeon Entrance piece fits here (the caller then closes the frontier as usual). */
    private static Placement tryDungeonEntrance(Frontier frontier, List<WyrldPrintRecord> pool, Map<LocalPos, Boolean> occupied,
                                                RandomSource random, List<Frontier> sealOut) {
        if (pool.isEmpty() || random.nextDouble() >= DUNGEON_ENTRANCE_CHANCE) {
            return null;
        }
        Placement placed = tryPlace(frontier, shuffled(pool, random), occupied, random);
        if (placed != null) {
            addFrontiers(sealOut, placed);
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: closing pass placed Dungeon Entrance '{}'", placed.record().name());
        }
        return placed;
    }

    /** Links every Dungeon Entrance door this generation just stamped to the level below -- the
     *  door's block entity only exists once the block is really in the world. Skipped entirely when
     *  the recipe doesn't allow going deeper, leaving any such door unlinked. */
    /** @return how many Dungeon Entrance doors were linked (recorded on the instance as its "way down"). */
    private static int linkDungeonEntrances(ServerLevel level, List<BlockPos> stampedPositions, WyrldRecipe recipe) {
        if (recipe == null || recipe.maxDungeonDepth() <= 0) {
            return 0;
        }
        List<com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlockEntity> doors = new ArrayList<>();
        for (BlockPos pos : stampedPositions) {
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlock
                    && state.getValue(net.minecraft.world.level.block.DoorBlock.HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER
                    && level.getBlockEntity(pos) instanceof com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlockEntity door) {
                doors.add(door);
            }
        }
        if (doors.isEmpty()) {
            return 0;
        }
        // The mix (user's pick, 2026-11-30, "option 3" with a per-recipe chance): each door
        // independently joins this floor's one shared next floor, or gets its own private branch. A
        // lone "shared" door is just a private branch.
        RandomSource random = RandomSource.create();
        double sharedChance = recipe.lowerFloors().sharedFloorChance();
        List<com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlockEntity> shared = new ArrayList<>();
        List<com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlockEntity> privateDoors = new ArrayList<>();
        for (var door : doors) {
            (random.nextDouble() < sharedChance ? shared : privateDoors).add(door);
        }
        if (shared.size() == 1) {
            privateDoors.add(shared.remove(0));
        }
        for (var door : privateDoors) {
            WyrldRecipe below = recipe.forDungeonBelow(random::nextDouble); // each branch rolls its own progression
            door.configurePrivate(below);
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                    "OneOffGenerator: linked Dungeon Entrance door at {} to its own lower floor '{}' (tags {})", door.getBlockPos(), below.name(), below.tags());
        }
        if (!shared.isEmpty()) {
            WyrldRecipe below = recipe.forDungeonBelow(random::nextDouble); // one roll for the whole shared floor
            UUID groupId = UUID.randomUUID();
            List<GlobalPos> landings = shared.stream()
                    .map(door -> GlobalPos.of(level.dimension(), landingSpot(level, door.getBlockPos())))
                    .toList();
            for (int i = 0; i < shared.size(); i++) {
                shared.get(i).configureShared(below, groupId, landings, i);
            }
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                    "OneOffGenerator: linked {} Dungeon Entrance doors at {} to one shared lower floor '{}' (tags {})", shared.size(),
                    shared.stream().map(d -> d.getBlockPos().toShortString()).toList(), below.name(), below.tags());
        }
        return doors.size();
    }

    /** Registers every ARENA piece just stamped with the arena engine -- its footprint, its grouped enemy/NPC
     *  markers, and the recipe's enemy pool as the default mobs (2026-11-30, see arena.ArenaManager). */
    private static void registerArenas(MinecraftServer server, WyrldInstanceRecord instance, List<Placement> placements,
                                       Map<Placement, List<com.github.cerealklla.tinywyrlds.arena.ArenaData.Spot>> arenaSpots,
                                       int worldForwardOffset, int worldLateralOffset, WyrldRecipe recipe) {
        List<net.minecraft.resources.Identifier> defaultMobs = recipe == null ? List.of()
                : recipe.enemyPool().stream().map(WyrldEntityEntry::entityTypeId).toList();
        for (Placement placement : placements) {
            if (placement.record().type() != WyrldPrintType.ARENA) {
                continue;
            }
            int[] box = worldBoundingBox(placement);
            BlockPos min = new BlockPos(worldForwardOffset + box[0], WyrldManager.BASELINE_Y + box[4], worldLateralOffset + box[2]);
            BlockPos max = new BlockPos(worldForwardOffset + box[1], WyrldManager.BASELINE_Y + box[5], worldLateralOffset + box[3]);
            com.github.cerealklla.tinywyrlds.arena.ArenaManager.register(server, instance.id(), placement.record().name(), min, max,
                    arenaSpots.getOrDefault(placement, List.of()), defaultMobs, placement.record().arena());
        }
    }

    /** ARENA prints a recipe's arena settings allow: every one of {@code arena.tags()}, preferring ones that also
     *  carry all of the recipe's own tags (so a sewer gets a sewer-styled arena). Empty when the chance is 0. */
    private static List<WyrldPrintRecord> arenaPool(List<String> requiredTags, com.github.cerealklla.tinywyrlds.wyrldprint.recipe.ArenaSettings arena) {
        if (arena.chance() <= 0) {
            return List.of();
        }
        List<WyrldPrintRecord> all = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ARENA && r.tags().containsAll(arena.tags()))
                .toList();
        List<WyrldPrintRecord> themed = all.stream().filter(r -> r.tags().containsAll(requiredTags)).toList();
        return themed.isEmpty() ? all : themed;
    }

    /**
     * Places one arena, if the recipe's chance roll succeeds (design-document.md "Arenas", 2026-11-30: "a
     * parameter on the recipe... it may or may not be added when the dungeon itself is generated"), at the end
     * of the longest branch: the open frontier farthest from the dungeon's origin, falling back to the next few
     * if it doesn't fit there. Its other connector points are sealed (added to {@code sealOut}) -- the arena is
     * a dead end; any way onward is the author's own (e.g. a lever-opened Dungeon Entrance inside it).
     */
    private static void maybePlaceArena(List<Placement> placements, List<Frontier> openFrontiers, Map<LocalPos, Boolean> occupied,
                                        List<WyrldPrintRecord> arenaPool, double chance, RandomSource random, List<Frontier> sealOut) {
        if (arenaPool.isEmpty() || openFrontiers.isEmpty() || random.nextDouble() >= chance) {
            return;
        }
        List<Frontier> farthestFirst = new ArrayList<>(openFrontiers);
        farthestFirst.sort(Comparator.comparingLong((Frontier f) ->
                (long) f.worldForward() * f.worldForward() + (long) f.worldLateral() * f.worldLateral()).reversed());
        for (Frontier frontier : farthestFirst.subList(0, Math.min(6, farthestFirst.size()))) {
            Placement placed = tryPlace(frontier, shuffled(arenaPool, random), occupied, random);
            if (placed != null) {
                openFrontiers.remove(frontier);
                placements.add(placed);
                occupied.putAll(cellStates(placed));
                addFrontiers(sealOut, placed);
                com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: placed arena '{}'", placed.record().name());
                logPlacement(placed);
                return;
            }
        }
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: arena rolled but none fit at the farthest openings");
    }

    /** Where a player should stand when coming back up through a Dungeon Entrance's door -- the
     *  open cell in front of it (the side a placing player stood on first, then the other side), so
     *  a shared floor's exit portal never drops someone inside the closed door itself. */
    private static BlockPos landingSpot(ServerLevel level, BlockPos lowerDoor) {
        Direction facing = level.getBlockState(lowerDoor).getValue(net.minecraft.world.level.block.DoorBlock.FACING);
        for (BlockPos candidate : List.of(lowerDoor.relative(facing.getOpposite()), lowerDoor.relative(facing))) {
            if (level.getBlockState(candidate).getCollisionShape(level, candidate).isEmpty()
                    && level.getBlockState(candidate.above()).getCollisionShape(level, candidate.above()).isEmpty()) {
                return candidate;
            }
        }
        return lowerDoor.relative(facing.getOpposite());
    }

    /** @return the created Wyrld instance (plus its real spawn position, if an ENTRANCE was
     *  placed), or {@code null} if no ROOM/ENTRANCE WyrldPrints are saved at all. The real layout
     *  (which pieces, at what rotation/position, plus the door-sealing result) is also saved to
     *  {@code GeneratedDungeonStorage} under a fresh id -- explicit user spec, 2026-10-14: "when a
     *  dungeon is generated I'd like the layout to be saved into a GeneratedDungeon folder... so we
     *  can regenerate the same layout." See {@link #regenerate} for the other half of this. */
    public static GenerateResult generate(MinecraftServer server, int minRooms, int maxRooms) {
        return generate(server, minRooms, maxRooms, null);
    }

    /** Recipe-driven generation (design-document.md's own WyrldRecipe subsystem) -- {@code
     *  minRooms}/{@code maxRooms} come from the recipe itself instead of being passed separately,
     *  and every marker block placed (see {@code wyrldprint.marker.MarkerKind}) gets a real
     *  population pass against the recipe's own loot/enemy/friendly pools -- see {@link #stamp}'s
     *  own doc for exactly what that means per marker kind. */
    public static GenerateResult generate(MinecraftServer server, WyrldRecipe recipe) {
        return generate(server, recipe.minRooms(), recipe.maxRooms(), recipe);
    }

    private static GenerateResult generate(MinecraftServer server, int minRooms, int maxRooms, WyrldRecipe recipe) {
        PlanResult plan = planPlacements(minRooms, maxRooms, recipe == null ? Optional.empty() : recipe.entranceName(),
                recipe != null && recipe.useLatestTutorialPrint(), recipe == null ? List.of() : recipe.tags(),
                recipe == null ? 0 : recipe.maxDungeonDepth(),
                recipe == null ? com.github.cerealklla.tinywyrlds.wyrldprint.recipe.ArenaSettings.NONE : recipe.arena());
        if (plan == null) {
            return null;
        }
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                "OneOffGenerator: placed {} piece(s) ({} room(s), target {}) in {} attempt(s)",
                plan.placements().size(), plan.roomsPlaced(), plan.targetRooms(), plan.attempts());

        UUID dungeonId = UUID.randomUUID();
        List<GeneratedDungeonRecord.SavedPlacement> savedPlacements = plan.placements().stream()
                .map(p -> new GeneratedDungeonRecord.SavedPlacement(p.record().name(), p.record().type(), p.rotation(),
                        p.originForward(), p.originLateral(), p.originY()))
                .toList();
        List<GeneratedDungeonRecord.SealedCell> sealedCells = plan.doorSeals().entrySet().stream()
                .map(e -> new GeneratedDungeonRecord.SealedCell(e.getKey().forward(), e.getKey().lateral(), e.getKey().y(), e.getValue()))
                .toList();
        GeneratedDungeonStorage.get().save(new GeneratedDungeonRecord(dungeonId, savedPlacements, sealedCells));

        return stamp(server, plan.placements(), plan.entrancePlacement(), plan.doorSeals(), dungeonId, recipe);
    }

    /** Re-stamps a previously saved layout (see {@link #generate}'s own doc) into a fresh Wyrld
     *  instance -- same real pieces (re-fetched from {@code WyrldPrintStorage} by name/type, so an
     *  edit to one of them since the original generate is reflected here), same rotations/origins,
     *  same door-sealing result, verbatim. Deliberately does not re-run any of the matching/growth
     *  logic -- there is nothing left to randomize structurally. A future mob/loot system rolling
     *  fresh random choices on every regenerate (explicit user spec: "Mob Spawn choices, loot box
     *  locations, loot pools, mob pools all remain randomized") has nothing to do with this record
     *  at all, by construction -- it was never saved here.
     *
     * @return {@code null} if no saved dungeon has this id.
     * @throws IllegalStateException if a referenced WyrldPrint no longer exists (renamed/deleted
     *     since the original generate) -- surfaced as a clear command failure rather than silently
     *     generating an incomplete dungeon. */
    public static GenerateResult regenerate(MinecraftServer server, UUID dungeonId) {
        return regenerate(server, dungeonId, null);
    }

    /** Same structural re-stamp as {@link #regenerate(MinecraftServer, UUID)}, but also re-runs the
     *  population pass against {@code recipe} -- exactly the explicit spec this class's own doc
     *  already quotes ("Mob Spawn choices, loot box locations, loot pools, mob pools all remain
     *  randomized"): the layout repeats, but what fills each marker is freshly rolled every time. */
    public static GenerateResult regenerate(MinecraftServer server, UUID dungeonId, WyrldRecipe recipe) {
        Optional<GeneratedDungeonRecord> saved = GeneratedDungeonStorage.get().load(dungeonId);
        if (saved.isEmpty()) {
            return null;
        }
        GeneratedDungeonRecord record = saved.get();

        List<Placement> placements = new ArrayList<>();
        for (GeneratedDungeonRecord.SavedPlacement savedPlacement : record.placements()) {
            WyrldPrintRecord piece = WyrldPrintStorage.get().load(savedPlacement.pieceName())
                    .filter(r -> r.type() == savedPlacement.pieceType())
                    .orElseThrow(() -> new IllegalStateException("WyrldPrint '" + savedPlacement.pieceName()
                            + "' (" + savedPlacement.pieceType() + ") no longer exists -- can't regenerate dungeon " + dungeonId));
            placements.add(new Placement(piece, savedPlacement.rotation(), savedPlacement.originForward(),
                    savedPlacement.originLateral(), savedPlacement.originY()));
        }
        Placement entrancePlacement = !placements.isEmpty() && placements.get(0).record().type().isAnchor()
                ? placements.get(0) : null;

        Map<LocalPos, BlockState> doorSeals = new HashMap<>();
        for (GeneratedDungeonRecord.SealedCell sealedCell : record.doorSeals()) {
            doorSeals.put(new LocalPos(sealedCell.forward(), sealedCell.lateral(), sealedCell.y()), sealedCell.state());
        }

        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                "OneOffGenerator: regenerated dungeon {} ({} piece(s))", dungeonId, placements.size());
        return stamp(server, placements, entrancePlacement, doorSeals, dungeonId, recipe);
    }

    /** Debug-only (see {@code DebugCommands}'s {@code selectiontest}): runs the exact same planning
     *  logic as {@link #generate} without ever touching a real level/Wyrld instance -- {@link
     *  #stamp} is the only part of {@link #generate} that needs one. Lets a selection-frequency
     *  diagnostic run hundreds of trials cheaply, added 2026-10-14 after a real report ("my room
     *  hasn't been selected once") that turned out to need actual counts, not assumptions, to
     *  investigate. @return each placed piece as {@code "<type>:<name>"}, or an empty list if no
     *  ROOM/ENTRANCE WyrldPrints are saved at all. */
    public static List<String> planOnceForDebug(int minRooms, int maxRooms) {
        PlanResult plan = planPlacements(minRooms, maxRooms, Optional.empty(), false, List.of(), 0,
                com.github.cerealklla.tinywyrlds.wyrldprint.recipe.ArenaSettings.NONE);
        if (plan == null) {
            return List.of();
        }
        return plan.placements().stream().map(p -> p.record().type() + ":" + p.record().name()).toList();
    }

    /** AND semantics, confirmed with the user, 2026-11-11 (the Tag system): a Prynt only matches a
     *  non-empty {@code requiredTags} request if it has every single one of them, not just one.
     *  Empty {@code requiredTags} (the generator asked for nothing in particular) matches anything,
     *  tagged or not; a non-empty request never matches an untagged Prynt, even one tag's worth --
     *  both explicit in the user's own spec. */
    private static boolean matchesTags(WyrldPrintRecord record, List<String> requiredTags) {
        // A DungeonEntrance-tagged print is only ever placed by the closing pass's own Dungeon
        // Entrance roll (see tryDungeonEntrance) -- never as an ordinary room/connector/anchor, or a
        // sewer's own ENTRANCE pick could land a player in the "way down" room instead.
        if (record.tags().contains(DUNGEON_ENTRANCE_TAG) && !requiredTags.contains(DUNGEON_ENTRANCE_TAG)) {
            return false;
        }
        if (requiredTags.isEmpty()) {
            return true;
        }
        if (record.tags().isEmpty()) {
            return false;
        }
        return record.tags().containsAll(requiredTags);
    }

    @SuppressWarnings("deprecation")
    private static PlanResult planPlacements(int minRooms, int maxRooms, Optional<String> entranceName,
                                               boolean useLatestTutorialPrint, List<String> requiredTags, int maxDungeonDepth,
                                               com.github.cerealklla.tinywyrlds.wyrldprint.recipe.ArenaSettings arena) {
        List<WyrldPrintRecord> dungeonEntrances = dungeonEntrancePool(requiredTags, maxDungeonDepth);
        List<WyrldPrintRecord> rooms = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ROOM).filter(r -> matchesTags(r, requiredTags)).toList();
        List<WyrldPrintRecord> connectors = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.CONNECTOR).filter(r -> matchesTags(r, requiredTags)).toList();
        List<WyrldPrintRecord> allEntrances = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ENTRANCE).filter(r -> matchesTags(r, requiredTags)).toList();
        List<WyrldPrintRecord> entrances;
        // WyrldPrintType#TUTORIAL's own resolution -- "whichever saved TUTORIAL is newest," never
        // a pinned name -- takes priority over (and is mutually exclusive with, in practice) the
        // entranceName pin below. Deliberately a HARD failure (return null), not a fallback to a
        // random ENTRANCE, if no TUTORIAL has ever been saved -- real incident, 2026-11-11: a
        // random substitute ENTRANCE has no tutorial content and no guaranteed exit (that's
        // player-placed only, and nobody places one inside a dungeon they never intended to
        // generate), so it silently traps whoever triggers it. Unlike entranceName's own
        // stale-reference fallback below, there is no safe substitute here.
        if (useLatestTutorialPrint) {
            Optional<WyrldPrintRecord> latestTutorial = WyrldPrintStorage.get().loadLatestOfType(WyrldPrintType.TUTORIAL);
            if (latestTutorial.isEmpty()) {
                com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.warn(
                        "OneOffGenerator: recipe wants the latest TUTORIAL print but none has ever been saved -- refusing to generate (no safe substitute)");
                return null;
            }
            entrances = List.of(latestTutorial.get());
        } else {
            // A recipe naming a specific entrance (e.g. Arryval's WelcomeTutorial, which must never
            // land a new player in an unrelated dungeon's entrance) gets pinned to just that one --
            // real bug found live, 2026-11-06: with more than one ENTRANCE WyrldPrint ever saved, every
            // recipe was picking uniformly at random among ALL of them, including ones meant for a
            // completely different recipe. Falls back to the saved piece's own type if the name exists
            // but isn't actually an ENTRANCE, and falls back to the full list (old random behavior) if
            // the name doesn't resolve at all -- logged, not a hard failure, since a stale/renamed
            // reference shouldn't brick generation entirely.
            entrances = allEntrances;
            if (entranceName.isPresent()) {
                List<WyrldPrintRecord> pinned = allEntrances.stream().filter(r -> r.name().equals(entranceName.get())).toList();
                if (pinned.isEmpty()) {
                    com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.warn(
                            "OneOffGenerator: recipe named entrance '{}' not found among saved ENTRANCE WyrldPrints -- falling back to random selection",
                            entranceName.get());
                } else {
                    entrances = pinned;
                }
            }
        }
        // "There should never be an unused/dead-end. there will be rooms with only 1 door, those
        // are how we will end those paths" (explicit user spec, 2026-10-14) -- a ROOM with exactly
        // one connector point is the dedicated closing piece for the second pass below. Attaching
        // one never opens a new frontier (its only point is the one being consumed), guaranteeing
        // the closing pass actually terminates rather than just relocating the dead end.
        List<WyrldPrintRecord> endcapRooms = rooms.stream().filter(r -> r.points().size() == 1).toList();
        // During growth, an endcap room is only tried as a last resort, never preferred over a
        // real multi-door room -- explicit user spec, 2026-10-14: "I don't want it to 'reserve
        // them for the closing pass', so long as it's not the last option and there are more
        // needed." Without this split, picking one by sheer chance while it's the only open
        // frontier could terminate a whole chain early (confirmed live: an entrance -> connector ->
        // 1-door room result that stopped at 1/10 rooms with attempt budget barely touched).
        List<WyrldPrintRecord> multiDoorRooms = rooms.stream().filter(r -> r.points().size() > 1).toList();
        if (rooms.isEmpty() && entrances.isEmpty()) {
            return null;
        }

        RandomSource random = RandomSource.create();
        int lowRooms = Math.min(minRooms, maxRooms);
        int highRooms = Math.max(minRooms, maxRooms);
        int targetRooms = lowRooms + random.nextInt(highRooms - lowRooms + 1);

        List<Placement> placements = new ArrayList<>();
        List<Frontier> openFrontiers = new ArrayList<>();
        Map<LocalPos, Boolean> occupied = new HashMap<>();
        // Every frontier that genuinely never got resolved -- not just "closing pass never got to
        // it," but "every candidate (connector, multi-door room, endcap room) was tried and nothing
        // fit," most often a corridor curling back close enough to already-placed structure that
        // nothing else can occupy the gap. Fed into the door-sealing pass below instead of being
        // silently discarded.
        List<Frontier> unresolvedFrontiers = new ArrayList<>();

        // "Treated same as a room, but there is only 1" (explicit user spec, 2026-10-14): an
        // ENTRANCE, when any are saved, is always the guaranteed anchor/first piece -- never a
        // random ROOM instead, and (since it's excluded from the `rooms` list by construction)
        // never placed anywhere else in the layout either. Falls back to a random ROOM when no
        // ENTRANCE is saved yet, so existing content/behavior keeps working.
        Placement first = new Placement(entrances.isEmpty() ? rooms.get(random.nextInt(rooms.size()))
                : entrances.get(random.nextInt(entrances.size())), Rotation.NONE, 0, 0, 0);
        placements.add(first);
        occupied.putAll(cellStates(first));
        addFrontiers(openFrontiers, first);
        Placement entrancePlacement = first.record().type().isAnchor() ? first : null;
        // The ENTRANCE does NOT count toward minRooms/maxRooms -- explicit user spec, 2026-10-14:
        // "Entrance is a brand new type of prynt, there is no 'always' in that context. Please
        // change it so that the entrance does not count against the room count. If I want the
        // possibility of only an entrance I'll set it to 0." Only counts here when no ENTRANCE was
        // saved and `first` fell back to a random ROOM instead (see above).
        int roomsPlaced = entrancePlacement == null ? 1 : 0;
        logPlacement(first);

        int attempts = 0;
        int attemptBudget = Math.max(50, targetRooms * 60);
        while (roomsPlaced < targetRooms && !openFrontiers.isEmpty() && attempts < attemptBudget) {
            attempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));

            Placement placed = null;
            // Connectors must always sit between two rooms, never chain to another connector --
            // explicit user spec, 2026-10-14. A frontier whose own piece IS a connector only ever
            // tries ROOM candidates; only a room's (or the Entrance's) own frontier gets the
            // connector preference at all.
            boolean frontierOwnedByRoom = frontier.ownerType() == WyrldPrintType.ROOM;
            boolean frontierOwnedByEntrance = frontier.ownerType().isAnchor();
            // "there should be a connector attached to the spawn room, not straight into a room"
            // (explicit user spec, 2026-10-14) -- unlike an ordinary ROOM's 65%-of-the-time
            // preference, the ENTRANCE's own frontier *always* tries a connector first (still
            // falling back to a direct room join below if no connector fits or none are saved).
            boolean tryConnectorFirst = frontierOwnedByEntrance || (frontierOwnedByRoom && random.nextDouble() < PREFER_CONNECTOR_CHANCE);
            if (tryConnectorFirst && !connectors.isEmpty()) {
                placed = tryPlace(frontier, shuffled(connectors, random), occupied, random);
            }
            if (placed == null) {
                placed = tryPlace(frontier, shuffled(multiDoorRooms, random), occupied, random);
            }
            if (placed == null) {
                // Last resort, not a preference -- see endcapRooms' own doc above.
                placed = tryPlace(frontier, shuffled(endcapRooms, random), occupied, random);
            }
            if (placed == null) {
                unresolvedFrontiers.add(frontier); // connector, multi-door room, and endcap room all failed -- genuinely nothing fits here.
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed);
            if (placed.record().type() == WyrldPrintType.ROOM) {
                roomsPlaced++;
            }
            logPlacement(placed);
        }

        // An arena, if the recipe asks for one, at the end of the longest branch (2026-11-30).
        maybePlaceArena(placements, openFrontiers, occupied, arenaPool(requiredTags, arena), arena.chance(), random, unresolvedFrontiers);

        // Closing pass: once growth stops (room target hit, or the growth budget ran out), every
        // *remaining* open frontier must still be resolved with a 1-door endcap room -- never left
        // as a real, unused door. Explicit user spec, 2026-10-14: "There should never be an unused/
        // dead-end... This inherently might allow a dungeon to exceed the max rooms, that is ok."
        // Deliberately never tries a CONNECTOR or a multi-door ROOM here -- either would just open
        // a new frontier instead of closing this one.
        int closingBudget = Math.max(50, openFrontiers.size() * 30);
        int closingAttempts = 0;
        while (!openFrontiers.isEmpty() && closingAttempts < closingBudget) {
            closingAttempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));
            Placement dungeonEntrance = tryDungeonEntrance(frontier, dungeonEntrances, occupied, random, unresolvedFrontiers);
            if (dungeonEntrance != null) {
                placements.add(dungeonEntrance);
                occupied.putAll(cellStates(dungeonEntrance));
                logPlacement(dungeonEntrance);
                continue;
            }
            if (endcapRooms.isEmpty()) {
                unresolvedFrontiers.add(frontier); // no 1-door room saved at all.
                continue;
            }
            Placement placed = tryPlace(frontier, shuffled(endcapRooms, random), occupied, random);
            if (placed == null) {
                unresolvedFrontiers.add(frontier); // couldn't fit any endcap room here either.
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed); // always zero new frontiers -- its one point was just consumed.
            roomsPlaced++; // endcapRooms are ROOM-type by construction.
            logPlacement(placed);
        }
        attempts += closingAttempts;

        // Door sealing: a wall-type CONNECTOR frontier that truly never found anything to attach
        // to (the "curled in on itself" case, confirmed live -- a corridor looping back close
        // enough to already-placed structure that nothing else can occupy the remaining gap)
        // shouldn't stand out as a real, functional, leads-nowhere door. Explicit user spec,
        // 2026-10-14: "I think in that case it should replace the Connector with whatever blocks
        // are surrounding it." This went through three rounds of directional/depth-scanning
        // heuristics first (sample the real neighboring world state through the door, then
        // sideways, then scanned outward several cells, then across the whole fill footprint
        // instead of just the door) -- each one fixed a real, live-confirmed gap and then another
        // live-confirmed gap turned up anyway, because "look nearby and hope something useful is
        // there" has an edge case for every possible nearby layout. Explicit user feedback, same
        // day: "If you think your design will work fine, but it's still not working" -- replaced
        // entirely with something that can't have a geometric edge case because it doesn't look
        // around at all: every unresolved cell in the point's own fill footprint gets sealed with
        // that *same piece's own* most common solid wall material (`representativeWallMaterial`,
        // computed directly from its own saved cells, rotated to match this placement) -- always
        // available for any normally-built piece, regardless of what is or isn't nearby.
        //
        // <p>Originally scoped to CONNECTOR-owned frontiers only -- real user report, same day,
        // found that wrong: "this latest one generated with at least 6 holes," traced to plenty of
        // unresolved ROOM-owned frontiers in the log (a multi-door room with some doors simply never
        // attached to anything). A ROOM's/ENTRANCE's own unused door is stripped to air by the
        // ordinary `isConnectorArtifact` rule exactly the same as a CONNECTOR's, so it needs the
        // exact same sealing -- there was never a real reason to restrict this to one owner type.
        // Scoped to wall-type only -- a floor point has no stored facing to know "through the door,"
        // and this version doesn't need that concept at all anymore, but a floor connector's own
        // vertical shaft shape makes an air opening far less likely to read as a dead end regardless.
        Map<LocalPos, BlockState> doorSeals = new HashMap<>();
        if (!unresolvedFrontiers.isEmpty()) {
            Map<LocalPos, BlockState> realBlocks = buildRealBlockMap(placements);
            for (Frontier frontier : unresolvedFrontiers) {
                if (!frontier.wall() || frontier.facing().isEmpty()) {
                    continue;
                }
                BlockState material = representativeWallMaterial(frontier.ownerPlacement().record());
                if (material == null) {
                    continue; // degenerate connector with no real solid material anywhere in its own geometry -- falls back to air.
                }
                BlockState rotated = material.rotate(frontier.ownerPlacement().rotation());
                for (LocalPos cell : wallFootprintCells(frontier)) {
                    BlockState existing = realBlocks.get(cell);
                    // Real, live-confirmed bug: the door's own 2 cells always fail this check,
                    // since their "existing" content is the connector door/trapdoor block itself --
                    // a genuinely real, non-air block, captured as-is (only the glass fill gets
                    // cleared to air at capture time, never the door). That's not "the player built
                    // something here, leave it alone" the way an overridden buffer cell is -- it's
                    // the exact artifact stamp()'s own isConnectorArtifact rule is about to strip to
                    // air regardless, which is *why* it needs a seal in the first place. Confirmed
                    // directly against the log: a MEDIUM/LARGE connector's door cells logged "no
                    // seal available" while its own buffer cells (genuinely air, correctly skipped
                    // past this check) got sealed fine in the same run. Only a cell whose real
                    // content is something *other* than a connector artifact is genuinely
                    // player-built-over and worth leaving alone.
                    if (existing != null && !existing.isAir() && !isConnectorArtifact(existing)) {
                        continue;
                    }
                    doorSeals.put(cell, rotated);
                }
            }
        }

        return new PlanResult(placements, roomsPlaced, targetRooms, attempts, entrancePlacement, doorSeals);
    }

    /** The most common real (non-air, non-connector-artifact) {@code BlockState} among a
     *  WyrldPrint's own captured cells -- used to seal an unresolved connector point (on any piece
     *  type -- ROOM, ENTRANCE, or CONNECTOR) with its own wall material, deliberately independent of
     *  whatever is or isn't nearby in the final generated layout (see the door-sealing pass's own
     *  doc for why). {@code null} only for
     *  a genuinely degenerate connector with no solid material anywhere in its own geometry. */
    private static BlockState representativeWallMaterial(WyrldPrintRecord record) {
        Map<BlockState, Integer> counts = new HashMap<>();
        for (WyrldPrintCell cell : record.cells()) {
            BlockState state = cell.state();
            if (state.isAir() || isConnectorArtifact(state)) {
                continue;
            }
            counts.merge(state, 1, Integer::sum);
        }
        BlockState best = null;
        int bestCount = -1;
        for (Map.Entry<BlockState, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        return best;
    }

    /** Every cell in a wall-type frontier's own fill footprint, in local planning space -- same
     *  shape {@code connector.ConnectorPointFill#fillWall} marks out in the real world (a door's own
     *  2 cells, {@code INCLUDED here} -- unlike that method's own footprint helper, which exists
     *  purely to skip them -- plus the surrounding buffer area for a MEDIUM/LARGE {@code
     *  ConnectorPointSize}), so the door-sealing pass above can treat every one of them uniformly
     *  instead of handling the door separately from its own buffer cells. A no-op footprint (just
     *  the 2 door cells) for {@code SMALL}. */
    private static List<LocalPos> wallFootprintCells(Frontier frontier) {
        List<LocalPos> result = new ArrayList<>();
        int footprint = frontier.size().footprint();
        Direction side = frontier.facing().get().getClockWise();
        int half = Math.max(footprint / 2, 0);
        for (int s = -half; s <= half; s++) {
            for (int y = 0; y < Math.max(footprint, 2); y++) {
                result.add(new LocalPos(frontier.worldForward() + side.getStepX() * s,
                        frontier.worldLateral() + side.getStepZ() * s, frontier.worldY() + y));
            }
        }
        return result;
    }

    /** Every real cell any placement would stamp, keyed by its final (pre-world-translation) local
     *  position, keeping the actual {@code BlockState} rather than just a solid/air flag -- used
     *  only by the door-sealing pass above, built fresh from the finished plan rather than
     *  repurposing the collision-planning {@code occupied} map, to keep that delicate, already
     *  carefully-tuned logic untouched. */
    @SuppressWarnings("deprecation")
    private static Map<LocalPos, BlockState> buildRealBlockMap(List<Placement> placements) {
        Map<LocalPos, BlockState> result = new HashMap<>();
        for (Placement placement : placements) {
            for (WyrldPrintCell cell : placement.record().cells()) {
                int[] rotatedFL = rotateForwardLateral(cell.relForward(), cell.relLateral(), placement.rotation());
                LocalPos pos = new LocalPos(placement.originForward() + rotatedFL[0], placement.originLateral() + rotatedFL[1],
                        placement.originY() + cell.relY());
                result.put(pos, cell.state().rotate(placement.rotation()));
            }
        }
        return result;
    }

    /** Diagnostic logging added 2026-10-14 alongside {@code tryPlace}'s own collision-sample
     *  logging -- that only captures FAILED attempts; this captures every real, accepted placement
     *  (including its real local bounding box), so a dead-ended layout's full picture (what's
     *  actually occupying the planning space, not just what collided) can be reconstructed from the
     *  log after the fact. */
    private static void logPlacement(Placement placement) {
        int[] box = worldBoundingBox(placement);
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                "OneOffGenerator: placed '{}' ({}) rotation={} origin=(f={},l={},y={}) bbox=(f=[{},{}),l=[{},{}),y=[{},{}))",
                placement.record().name(), placement.record().type(), placement.rotation(),
                placement.originForward(), placement.originLateral(), placement.originY(),
                box[0], box[1], box[2], box[3], box[4], box[5]);
    }

    private record PlanResult(List<Placement> placements, int roomsPlaced, int targetRooms, int attempts,
                               Placement entrancePlacement, Map<LocalPos, BlockState> doorSeals) {
    }

    /**
     * Tunnel generation -- added 2026-11-11, reworked the same day (before any live test) per
     * explicit correction: dead-end branches are completely fine in a Tunnel -- "all that defines it
     * as a tunnel is that there are 2 entrances and exits," not a strict single committed path. This
     * is now a genuine extension of {@link #planPlacements}'s own frontier-growth algorithm (the
     * same branching growth across every open frontier, the same closing pass, the same dead-end
     * door-sealing, all reused verbatim) -- seeded with one {@code ENTRANCE} anchor exactly like
     * normal generation, except growth isn't allowed to finish until a SECOND {@code ENTRANCE} has
     * also been woven in somewhere. That second entrance is tried opportunistically on every
     * frontier once {@code roomCount} real {@code ROOM}s have already been placed (never before, so
     * it can't short-circuit the room count by grabbing the first compatible frontier it sees), and
     * forced onto whatever's still open if growth runs out of frontiers/budget first. Reuses {@code
     * ENTRANCE}'s own existing guarantee (exactly 1 Exit Portal + 1+ Spawn Locations each) for free
     * -- 2 entrances placed inherently means 2 real entrances/exits, nothing extra to build.
     *
     * @return {@code null} if fewer than 2 ENTRANCE WyrldPrints exist at all (not literally checked
     *     up front -- it's simply impossible for the second one to ever find a home with only 1
     *     saved, since it would collide with itself), no CONNECTOR is saved (needed to join an
     *     ENTRANCE to anything else), (when {@code roomCount > 0}) no ROOM is saved, or the second
     *     ENTRANCE genuinely never finds anywhere left to attach.
     */
    private static TunnelPlanResult planTunnelPlacements(int roomCount, List<String> requiredTags, int entranceCount) {
        return planTunnelPlacements(roomCount, requiredTags, entranceCount, null, DepthRule.fixed(0));
    }

    /** @param dests real-world door positions, one per required entrance, in the exact order
     *  {@code stampTunnel} will later zip against -- used (for {@code entranceCount >= 3}) to shape
     *  generation so its underground layout's RELATIVE topology echoes the doors' own real-world
     *  arrangement, rather than being placed with no regard for it at all. {@code null} (or a size
     *  mismatch) falls straight through to the original shape-blind algorithm below, same as before
     *  this parameter existed. */
    private static TunnelPlanResult planTunnelPlacements(int roomCount, List<String> requiredTags, int entranceCount, List<GlobalPos> dests, DepthRule depthRule) {
        List<WyrldPrintRecord> rooms = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ROOM).filter(r -> matchesTags(r, requiredTags)).toList();
        List<WyrldPrintRecord> connectors = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.CONNECTOR).filter(r -> matchesTags(r, requiredTags)).toList();
        List<WyrldPrintRecord> entrances = WyrldPrintStorage.get().listAll().stream()
                .filter(r -> r.type() == WyrldPrintType.ENTRANCE).filter(r -> matchesTags(r, requiredTags)).toList();
        if (entrances.isEmpty() || connectors.isEmpty() || (roomCount > 0 && rooms.isEmpty())) {
            return null;
        }
        List<WyrldPrintRecord> endcapRooms = rooms.stream().filter(r -> r.points().size() == 1).toList();
        List<WyrldPrintRecord> multiDoorRooms = rooms.stream().filter(r -> r.points().size() > 1).toList();

        // Shape-preserving layout for every Tunnel whose real-world door positions are known
        // (rewritten 2026-11-30, see ShapedTunnelPlanner's own doc for the full history and the
        // explicit acceptance target). Falls through to the original shape-blind algorithm below
        // only if the planner can't produce anything at all (e.g. a tag set with no junction
        // pieces for a 3+ door group) -- a Tunnel failing to generate is never an acceptable price
        // for shape.
        if (dests != null && dests.size() == entranceCount && entranceCount >= 2) {
            List<WyrldPrintRecord> pieces = new ArrayList<>();
            pieces.addAll(rooms);
            pieces.addAll(connectors);
            pieces.addAll(entrances);
            List<double[]> doorsXZ = dests.stream().map(d -> new double[]{d.pos().getX(), d.pos().getZ()}).toList();
            long started = System.nanoTime();
            ShapedTunnelPlanner.Result shaped = ShapedTunnelPlanner.plan(pieces, doorsXZ, new java.util.Random());
            if (shaped != null) {
                com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                        "OneOffGenerator: shape-preserving Tunnel plan -- {} piece(s), {} open stub(s), {} door(s), worst door offset {} cell(s) over a {}-cell span, {} ms",
                        shaped.placed().size(), shaped.leftovers().size(), entranceCount,
                        String.format("%.1f", shaped.maxError()), String.format("%.0f", shaped.span()), (System.nanoTime() - started) / 1_000_000);
                return fromShapedPlan(shaped, endcapRooms, requiredTags, depthRule);
            }
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: shape-preserving Tunnel plan failed -- falling back to the shape-blind algorithm.");
        }

        RandomSource random = RandomSource.create();
        List<Placement> placements = new ArrayList<>();
        List<Frontier> openFrontiers = new ArrayList<>();
        Map<LocalPos, Boolean> occupied = new HashMap<>();
        List<Frontier> unresolvedFrontiers = new ArrayList<>();

        Placement firstEntrance = new Placement(entrances.get(random.nextInt(entrances.size())), Rotation.NONE, 0, 0, 0);
        placements.add(firstEntrance);
        occupied.putAll(cellStates(firstEntrance));
        addFrontiers(openFrontiers, firstEntrance);
        logPlacement(firstEntrance);

        List<Placement> entranceAnchors = new ArrayList<>();
        entranceAnchors.add(firstEntrance);

        // Explicit user spec, 2026-11-12, after the clustered-entrances concern raised once
        // frontier starvation was fixed above: "fork length based on number of rooms / number of
        // doors... but take 1/2 that value... that way one fork can be a little longer than
        // another and it won't seem stilted." A hard minimum would make every branch an identical,
        // rigid length (its own kind of unnatural); a *minimum* set to half the even-split average
        // still guarantees no branch is absurdly short while leaving real room for natural
        // variance above that floor from ordinary random growth. Integer division cleanly allows
        // 0 (e.g. a short Tunnel with few rooms relative to its entrance count), which was an
        // explicit requirement, not an oversight.
        int minBranchLength = (roomCount / entranceCount) / 2;

        int roomsPlaced = 0;
        int attempts = 0;
        int attemptBudget = Math.max(50, (roomCount + entranceCount) * 60);
        while ((roomsPlaced < roomCount || entranceAnchors.size() < entranceCount) && !openFrontiers.isEmpty() && attempts < attemptBudget) {
            attempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));

            Placement placed = null;
            // Real live bug, 2026-11-12: a group of 3+ real-world doors could finalize fine (the
            // doors themselves place without issue) but then fail every single generation attempt
            // forever, confirmed via Production's own log -- only 2 of the required 3 ENTRANCE
            // anchors ever got placed before openFrontiers ran dry, so generation returned null
            // every time a player touched any of the 3 doors. Root cause: every ENTRANCE is a dead
            // end (it consumes exactly one frontier and opens zero new ones), so opportunistically
            // cashing one in the instant room growth finishes greedily spent the open-frontier pool
            // down toward zero with no reservation for however many entrances were still needed --
            // fine for the original, already-live-tested 2-entrance case (there's never a "third"
            // slot to starve), but not for 3+. Now only spends a frontier on an entrance here if
            // enough frontiers would still remain afterward to cover however many entrances are
            // still needed past this one -- otherwise this frontier goes to a connector/room
            // instead (which usually opens MORE frontiers), building the pool back up before trying
            // again next iteration. Identical behavior to before whenever entranceCount <= 2 (the
            // slack check is always satisfied then), so the already-confirmed-live 2-door case is
            // unaffected.
            int entranceAnchorsStillNeededAfterThis = entranceCount - entranceAnchors.size() - 1;
            boolean enoughFrontierSlackToSpendOnEntranceNow = openFrontiers.size() >= entranceAnchorsStillNeededAfterThis;
            boolean branchLongEnoughForEntranceNow = frontier.branchDepth() >= minBranchLength;
            if (entranceAnchors.size() < entranceCount && roomsPlaced >= roomCount
                    && enoughFrontierSlackToSpendOnEntranceNow && branchLongEnoughForEntranceNow) {
                placed = tryPlace(frontier, shuffled(entrances, random), occupied, random);
                if (placed != null) {
                    entranceAnchors.add(placed);
                }
            }
            boolean frontierOwnedByRoom = frontier.ownerType() == WyrldPrintType.ROOM;
            boolean frontierOwnedByEntrance = frontier.ownerType().isAnchor();
            boolean tryConnectorFirst = frontierOwnedByEntrance || (frontierOwnedByRoom && random.nextDouble() < PREFER_CONNECTOR_CHANCE);
            if (placed == null && tryConnectorFirst && !connectors.isEmpty()) {
                placed = tryPlace(frontier, shuffled(connectors, random), occupied, random);
            }
            if (placed == null) {
                placed = tryPlace(frontier, shuffled(multiDoorRooms, random), occupied, random);
            }
            if (placed == null) {
                placed = tryPlace(frontier, shuffled(endcapRooms, random), occupied, random);
            }
            if (placed == null) {
                unresolvedFrontiers.add(frontier); // connector, multi-door room, endcap room (and the entrance attempt, if tried) all failed here.
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed, frontier.branchDepth());
            if (placed.record().type() == WyrldPrintType.ROOM) {
                roomsPlaced++;
            }
            logPlacement(placed);
        }

        // Every remaining required ENTRANCE is non-negotiable -- unlike an ordinary dungeon's room
        // target, which is allowed to fall short if growth runs dry -- so if fewer than
        // entranceCount landed opportunistically above, force the rest onto whatever's still open
        // before giving up entirely.
        while (entranceAnchors.size() < entranceCount && !openFrontiers.isEmpty()) {
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));
            Placement placed = tryPlace(frontier, shuffled(entrances, random), occupied, random);
            if (placed == null) {
                unresolvedFrontiers.add(frontier);
                continue;
            }
            entranceAnchors.add(placed);
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed); // always zero new frontiers -- only one entrance point is ever consumed per attempt here.
            logPlacement(placed);
        }
        if (entranceAnchors.size() < entranceCount) {
            return null; // genuinely nowhere left for every required entrance to attach -- can't call this a Tunnel.
        }

        int dungeonDepth = depthRule.depthFor(placements);
        List<WyrldPrintRecord> dungeonEntrances = dungeonEntrancePool(requiredTags, dungeonDepth);
        // Closing pass: identical to planPlacements' own -- every remaining open frontier gets a
        // 1-door endcap room instead of being left as a real, unused dead end.
        int closingBudget = Math.max(50, openFrontiers.size() * 30);
        int closingAttempts = 0;
        while (!openFrontiers.isEmpty() && closingAttempts < closingBudget) {
            closingAttempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));
            Placement dungeonEntrance = tryDungeonEntrance(frontier, dungeonEntrances, occupied, random, unresolvedFrontiers);
            if (dungeonEntrance != null) {
                placements.add(dungeonEntrance);
                occupied.putAll(cellStates(dungeonEntrance));
                logPlacement(dungeonEntrance);
                continue;
            }
            if (endcapRooms.isEmpty()) {
                unresolvedFrontiers.add(frontier);
                continue;
            }
            Placement placed = tryPlace(frontier, shuffled(endcapRooms, random), occupied, random);
            if (placed == null) {
                unresolvedFrontiers.add(frontier);
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed);
            logPlacement(placed);
        }

        Map<LocalPos, BlockState> doorSeals = sealUnresolvedFrontiers(unresolvedFrontiers, placements);
        return new TunnelPlanResult(placements, entranceAnchors, doorSeals, dungeonDepth);
    }

    /** Converts a {@link ShapedTunnelPlanner} layout into this class's own plan shape, then runs the
     *  same closing pass (endcap rooms onto every open stub where one fits) and door-sealing pass
     *  every other Tunnel/dungeon path uses. */
    private static TunnelPlanResult fromShapedPlan(ShapedTunnelPlanner.Result shaped, List<WyrldPrintRecord> endcapRooms,
                                                   List<String> requiredTags, DepthRule depthRule) {
        ShapedConversion conversion = convertShaped(shaped);
        List<Placement> placements = conversion.placements();
        int dungeonDepth = depthRule.depthFor(placements);
        List<WyrldPrintRecord> dungeonEntrances = dungeonEntrancePool(requiredTags, dungeonDepth);
        Map<LocalPos, Boolean> occupied = conversion.occupied();
        List<Placement> entranceAnchors = conversion.anchors();
        List<Frontier> openStubs = conversion.openStubs();
        RandomSource random = RandomSource.create();
        List<Frontier> unresolvedFrontiers = new ArrayList<>();
        for (Frontier frontier : openStubs) {
            Placement dungeonEntrance = tryDungeonEntrance(frontier, dungeonEntrances, occupied, random, unresolvedFrontiers);
            if (dungeonEntrance != null) {
                placements.add(dungeonEntrance);
                occupied.putAll(cellStates(dungeonEntrance));
                continue;
            }
            Placement placed = endcapRooms.isEmpty() ? null : tryPlace(frontier, shuffled(endcapRooms, random), occupied, random);
            if (placed == null) {
                unresolvedFrontiers.add(frontier);
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
        }
        Map<LocalPos, BlockState> doorSeals = sealUnresolvedFrontiers(unresolvedFrontiers, placements);
        return new TunnelPlanResult(placements, entranceAnchors, doorSeals, dungeonDepth);
    }

    /** A {@link ShapedTunnelPlanner} layout in this class's own terms: every placement, the
     *  per-door anchors (same order as the doors given to the planner), the occupied-cell map, and
     *  every connector point the planner left open. Mutable lists/map -- callers keep growing them. */
    private record ShapedConversion(List<Placement> placements, List<Placement> anchors, Map<LocalPos, Boolean> occupied,
                                    List<Frontier> openStubs) {
    }

    private static ShapedConversion convertShaped(ShapedTunnelPlanner.Result shaped) {
        Map<ShapedTunnelPlanner.Placed, Placement> converted = new java.util.IdentityHashMap<>();
        List<Placement> placements = new ArrayList<>();
        Map<LocalPos, Boolean> occupied = new HashMap<>();
        for (ShapedTunnelPlanner.Placed p : shaped.placed()) {
            Placement placement = new Placement(p.shape.record, p.shape.rotation, p.of, p.ol, p.oy,
                    p.consumed == null ? null : p.consumed.src());
            converted.put(p, placement);
            placements.add(placement);
            occupied.putAll(cellStates(placement));
        }
        List<Placement> anchors = new ArrayList<>();
        for (ShapedTunnelPlanner.Placed p : shaped.entranceByDoor()) {
            anchors.add(converted.get(p));
        }
        List<Frontier> openStubs = new ArrayList<>();
        for (ShapedTunnelPlanner.Open o : shaped.leftovers()) {
            openStubs.add(new Frontier(o.f(), o.l(), o.y(), o.wall(), Optional.ofNullable(o.facing()), o.ownerType(), o.size(),
                    converted.get(o.owner()), 0));
        }
        return new ShapedConversion(placements, anchors, occupied, openStubs);
    }

    /** Every piece pool one generation draws from -- all already filtered to the recipe's tags. */
    private record PiecePools(List<WyrldPrintRecord> entrances, List<WyrldPrintRecord> connectors, List<WyrldPrintRecord> rooms,
                              List<WyrldPrintRecord> multiDoorRooms, List<WyrldPrintRecord> endcapRooms,
                              List<WyrldPrintRecord> dungeonEntrances, List<WyrldPrintRecord> arenas, double arenaChance) {
        static PiecePools forRecipe(WyrldRecipe recipe) {
            List<WyrldPrintRecord> all = WyrldPrintStorage.get().listAll();
            List<WyrldPrintRecord> entrances = all.stream().filter(r -> r.type() == WyrldPrintType.ENTRANCE).filter(r -> matchesTags(r, recipe.tags())).toList();
            List<WyrldPrintRecord> connectors = all.stream().filter(r -> r.type() == WyrldPrintType.CONNECTOR).filter(r -> matchesTags(r, recipe.tags())).toList();
            List<WyrldPrintRecord> rooms = all.stream().filter(r -> r.type() == WyrldPrintType.ROOM).filter(r -> matchesTags(r, recipe.tags())).toList();
            return new PiecePools(entrances, connectors, rooms,
                    rooms.stream().filter(r -> r.points().size() > 1).toList(),
                    rooms.stream().filter(r -> r.points().size() == 1).toList(),
                    dungeonEntrancePool(recipe.tags(), recipe.maxDungeonDepth()),
                    arenaPool(recipe.tags(), recipe.arena()), recipe.arena().chance());
        }
    }

    /** Ordinary dungeon growth (same rules as {@link #planPlacements}: connectors only ever between
     *  rooms, 65% connector preference off a room, endcaps only as a last resort) from {@code
     *  openFrontiers} until {@code targetRooms} more ROOMs are placed, then the usual closing pass
     *  (Dungeon Entrance roll, else an endcap) over everything still open. Mutates {@code placements}
     *  and {@code occupied}. @return every frontier left unresolved, for {@link #sealUnresolvedFrontiers}. */
    private static List<Frontier> growThenClose(List<Placement> placements, List<Frontier> openFrontiers, Map<LocalPos, Boolean> occupied,
                                                PiecePools pools, int targetRooms, RandomSource random) {
        List<Frontier> unresolved = new ArrayList<>();
        int roomsPlaced = 0;
        int attempts = 0;
        int attemptBudget = Math.max(50, targetRooms * 60);
        while (roomsPlaced < targetRooms && !openFrontiers.isEmpty() && attempts < attemptBudget) {
            attempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));
            boolean ownedByRoom = frontier.ownerType() == WyrldPrintType.ROOM;
            boolean ownedByAnchor = frontier.ownerType().isAnchor();
            boolean tryConnectorFirst = ownedByAnchor || (ownedByRoom && random.nextDouble() < PREFER_CONNECTOR_CHANCE);
            Placement placed = null;
            if (tryConnectorFirst && !pools.connectors().isEmpty()) {
                placed = tryPlace(frontier, shuffled(pools.connectors(), random), occupied, random);
            }
            if (placed == null) {
                placed = tryPlace(frontier, shuffled(pools.multiDoorRooms(), random), occupied, random);
            }
            if (placed == null) {
                placed = tryPlace(frontier, shuffled(pools.endcapRooms(), random), occupied, random);
            }
            if (placed == null) {
                unresolved.add(frontier);
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed);
            if (placed.record().type() == WyrldPrintType.ROOM) {
                roomsPlaced++;
            }
        }
        maybePlaceArena(placements, openFrontiers, occupied, pools.arenas(), pools.arenaChance(), random, unresolved);
        int closingBudget = Math.max(50, openFrontiers.size() * 30);
        int closingAttempts = 0;
        while (!openFrontiers.isEmpty() && closingAttempts < closingBudget) {
            closingAttempts++;
            Frontier frontier = openFrontiers.remove(random.nextInt(openFrontiers.size()));
            Placement dungeonEntrance = tryDungeonEntrance(frontier, pools.dungeonEntrances(), occupied, random, unresolved);
            if (dungeonEntrance != null) {
                placements.add(dungeonEntrance);
                occupied.putAll(cellStates(dungeonEntrance));
                continue;
            }
            Placement placed = pools.endcapRooms().isEmpty() ? null : tryPlace(frontier, shuffled(pools.endcapRooms(), random), occupied, random);
            if (placed == null) {
                unresolved.add(frontier);
                continue;
            }
            placements.add(placed);
            occupied.putAll(cellStates(placed));
            addFrontiers(openFrontiers, placed);
        }
        unresolved.addAll(openFrontiers); // closing budget ran out -- seal rather than leave open.
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: grew {} extra room(s) (target {}) onto the skeleton", roomsPlaced, targetRooms);
        return unresolved;
    }

    /**
     * A shared lower dungeon floor -- explicit user spec, 2026-11-30: several Dungeon Entrance doors
     * on the floor above lead into ONE next floor, with "the doors still positioned relative to each
     * other, but allowing for more rooms than the previous floor which should dynamically generate
     * just like the normal dungeon does." So: the shape-preserving Tunnel planner first lays one
     * arrival room (ENTRANCE) per door, placed relative to each other like the doors above and joined
     * up; THEN ordinary dungeon growth adds the recipe's room count on top, branching off the
     * skeleton's spare openings (user confirmed: connecting pieces first, then the additional rooms);
     * then the normal closing pass. Stamped like a Tunnel, so each arrival room's exit portal leads
     * back to its own door. Falls back to the shape-blind multi-entrance growth if the planner can't
     * lay a skeleton at all.
     *
     * @param doors where each door's player should land when coming back up (in front of the door),
     *     in the doors' own role order -- spawn {@code i} of the result belongs to door {@code i}.
     * @return {@code null} if the recipe's tags leave no ENTRANCE/CONNECTOR to build from.
     */
    public static TunnelGenerateResult generateSharedFloor(MinecraftServer server, WyrldRecipe recipe, List<GlobalPos> doors) {
        PiecePools pools = PiecePools.forRecipe(recipe);
        if (pools.entrances().isEmpty() || pools.connectors().isEmpty()) {
            return null;
        }
        RandomSource random = RandomSource.create();
        int low = Math.min(recipe.minRooms(), recipe.maxRooms());
        int high = Math.max(recipe.minRooms(), recipe.maxRooms());
        int targetRooms = low + random.nextInt(high - low + 1);

        List<WyrldPrintRecord> pieces = new ArrayList<>();
        pieces.addAll(pools.rooms());
        pieces.addAll(pools.connectors());
        pieces.addAll(pools.entrances());
        List<double[]> doorsXZ = doors.stream().map(d -> new double[]{d.pos().getX(), d.pos().getZ()}).toList();
        ShapedTunnelPlanner.Result shaped = ShapedTunnelPlanner.plan(pieces, doorsXZ, new java.util.Random());
        TunnelPlanResult plan;
        if (shaped != null) {
            ShapedConversion skeleton = convertShaped(shaped);
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                    "OneOffGenerator: shared floor '{}' -- skeleton of {} piece(s) for {} arrival room(s), worst arrival offset {} cell(s)",
                    recipe.name(), skeleton.placements().size(), doors.size(), String.format("%.1f", shaped.maxError()));
            List<Frontier> unresolved = growThenClose(skeleton.placements(), skeleton.openStubs(), skeleton.occupied(), pools, targetRooms, random);
            plan = new TunnelPlanResult(skeleton.placements(), skeleton.anchors(), sealUnresolvedFrontiers(unresolved, skeleton.placements()), recipe.maxDungeonDepth());
        } else {
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: shared floor '{}' -- no shaped skeleton possible, using shape-blind growth", recipe.name());
            plan = planTunnelPlacements(targetRooms, recipe.tags(), doors.size(), null, DepthRule.fixed(recipe.maxDungeonDepth()));
        }
        if (plan == null) {
            return null;
        }
        return stampTunnel(server, plan, doors, com.github.cerealklla.tinywyrlds.instance.WyrldLifecycle.INSTANCED, recipe);
    }

    /** {@link #generate(MinecraftServer, WyrldRecipe)} for a private lower floor, with the step-back
     *  fallback (user's pick, 2026-11-30): if the recipe's (progressed) tags leave no ENTRANCE to
     *  arrive in, undo one progression step at a time ({@link WyrldRecipe#steppedBack}) and retry.
     *  A lower floor without an arrival room would have no way back up, so that counts as failure
     *  too. @return {@code null} once nothing is left to step back. */
    public static GenerateResult generateLowerFloor(MinecraftServer server, WyrldRecipe recipe) {
        WyrldRecipe attempt = recipe;
        while (attempt != null) {
            if (!PiecePools.forRecipe(attempt).entrances().isEmpty()) {
                GenerateResult result = generate(server, attempt);
                if (result != null && !result.spawnPoints().isEmpty()) {
                    logStepBack(recipe, attempt);
                    return result;
                }
                if (result != null) {
                    WyrldManager.deleteWyrld(server, result.instance().id());
                }
            }
            attempt = attempt.steppedBack().orElse(null);
        }
        return null;
    }

    /** Same step-back fallback as {@link #generateLowerFloor}, for {@link #generateSharedFloor}. */
    public static TunnelGenerateResult generateSharedLowerFloor(MinecraftServer server, WyrldRecipe recipe, List<GlobalPos> doors) {
        WyrldRecipe attempt = recipe;
        while (attempt != null) {
            TunnelGenerateResult result = generateSharedFloor(server, attempt, doors);
            if (result != null && result.spawns().size() == doors.size()) {
                logStepBack(recipe, attempt);
                return result;
            }
            if (result != null) {
                WyrldManager.deleteWyrld(server, result.instance().id());
            }
            attempt = attempt.steppedBack().orElse(null);
        }
        return null;
    }

    private static void logStepBack(WyrldRecipe wanted, WyrldRecipe used) {
        if (!wanted.tags().equals(used.tags())) {
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                    "OneOffGenerator: no pieces matched lower-floor tags {} -- stepped back to {}", wanted.tags(), used.tags());
        }
    }

    /** Identical sealing logic to {@link #planPlacements}'s own door-sealing pass (see its doc for
     *  the full rationale) -- factored out so the linear Tunnel chain above can reuse it exactly,
     *  rather than duplicating it a second time. */
    private static Map<LocalPos, BlockState> sealUnresolvedFrontiers(List<Frontier> unresolvedFrontiers, List<Placement> placements) {
        Map<LocalPos, BlockState> doorSeals = new HashMap<>();
        if (unresolvedFrontiers.isEmpty()) {
            return doorSeals;
        }
        Map<LocalPos, BlockState> realBlocks = buildRealBlockMap(placements);
        for (Frontier frontier : unresolvedFrontiers) {
            if (!frontier.wall() || frontier.facing().isEmpty()) {
                continue;
            }
            BlockState material = representativeWallMaterial(frontier.ownerPlacement().record());
            if (material == null) {
                continue;
            }
            BlockState rotated = material.rotate(frontier.ownerPlacement().rotation());
            for (LocalPos cell : wallFootprintCells(frontier)) {
                BlockState existing = realBlocks.get(cell);
                if (existing != null && !existing.isAir() && !isConnectorArtifact(existing)) {
                    continue;
                }
                doorSeals.put(cell, rotated);
            }
        }
        return doorSeals;
    }

    /** {@code dungeonDepth} -- the MaxDungeonDepth this layout ran its Dungeon Entrance roll with (see
     *  {@link DepthRule}); a Tunnel's is derived from its own size. */
    private record TunnelPlanResult(List<Placement> placements, List<Placement> entranceAnchors,
                                     Map<LocalPos, BlockState> doorSeals, int dungeonDepth) {
    }

    /** How deep Dungeon Entrances may lead from a layout. Explicit user spec, 2026-11-30: a sewer's floor
     *  count is "2% of the parent sewer's longest dimension", built into the code for every Tunnel rather
     *  than set per recipe -- {@link #perBlock} computes it from the placed layout's longest horizontal
     *  extent (rounded to the nearest floor) before the closing pass rolls for Dungeon Entrances, using
     *  the recipe's own {@code depth_per_block} (default 0.02; 0 turns floors off). Ordinary dungeons and
     *  lower floors use {@link #fixed} -- their recipe's own MaxDungeonDepth. */
    private record DepthRule(int fixedDepth, double perBlock) {
        static DepthRule fixed(int depth) {
            return new DepthRule(Math.max(0, depth), -1);
        }

        static DepthRule perBlock(double perBlock) {
            return new DepthRule(0, Math.max(0, perBlock));
        }

        int depthFor(List<Placement> placements) {
            if (perBlock < 0 || placements.isEmpty()) {
                return fixedDepth;
            }
            int minF = Integer.MAX_VALUE, maxF = Integer.MIN_VALUE, minL = Integer.MAX_VALUE, maxL = Integer.MIN_VALUE;
            for (Placement placement : placements) {
                int[] box = worldBoundingBox(placement);
                minF = Math.min(minF, box[0]);
                maxF = Math.max(maxF, box[1]);
                minL = Math.min(minL, box[2]);
                maxL = Math.max(maxL, box[3]);
            }
            return (int) Math.round(Math.max(maxF - minF, maxL - minL) * perBlock);
        }
    }

    /** @param instance the generated Tunnel's own Wyrld, already persisted with its lifecycle and
     *  every exit binding baked in (see {@code instance.WyrldManager#resolveExitDestination}).
     *  {@code spawns} is where a player lands entering through each real-world door, indexed by
     *  that door's own {@code roleIndex} -- the caller (the door's own right-click handler) picks
     *  whichever entry matches which door was actually clicked. */
    public record TunnelGenerateResult(WyrldInstanceRecord instance, List<BlockPos> spawns) {
    }

    /**
     * The real entry point for a Tunnel -- builds the whole thing (every anchor, the connecting
     * chain, and every exit-portal-to-main-world binding) in one generation. {@code recipe.minRooms()}
     * is read as the exact room count ({@code recipe.tunnel()} requires {@code minRooms ==
     * maxRooms}, enforced by the caller when the recipe is authored, not re-checked here).
     * {@code dests} is the list of real main-world door positions this Tunnel connects, one per
     * entrance anchor in generation order -- baked into the generated instance's own exit bindings
     * so each end's exit always leads back to its own door, never "wherever the player entered
     * from" (see {@code WyrldExitBinding}'s own doc for the explicit user reasoning). Widened from a
     * fixed two-door {@code destA}/{@code destB} pair to an arbitrary-length list, 2026-11-12, per
     * explicit user spec: "certain settlements could have multiple entrances to the same
     * underground sewer system." @return {@code null} if no valid chain could be built (see
     * {@link #planTunnelPlacements}). */
    public static TunnelGenerateResult generateTunnel(MinecraftServer server, WyrldRecipe recipe,
                                                        List<net.minecraft.core.GlobalPos> dests,
                                                        com.github.cerealklla.tinywyrlds.instance.WyrldLifecycle lifecycle) {
        // A Tunnel's floor count comes from its own size (DepthRule's doc); the layout's derived depth
        // then replaces the recipe's for this generation, so the Dungeon Entrance doors it links carry it.
        DepthRule depthRule = recipe.tunnel() ? DepthRule.perBlock(recipe.lowerFloors().depthPerBlock()) : DepthRule.fixed(recipe.maxDungeonDepth());
        TunnelPlanResult plan = planTunnelPlacements(recipe.minRooms(), recipe.tags(), dests.size(), dests, depthRule);
        if (plan != null && plan.dungeonDepth() != recipe.maxDungeonDepth()) {
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("OneOffGenerator: Tunnel '{}' sized for {} dungeon floor(s) below", recipe.name(), plan.dungeonDepth());
            recipe = recipe.withMaxDungeonDepth(plan.dungeonDepth());
        }
        if (plan == null) {
            return null;
        }
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                "OneOffGenerator: generated Tunnel '{}' -- {} piece(s), {} room(s) between {} entrances, lifecycle={}",
                recipe.name(), plan.placements().size(), recipe.minRooms(), dests.size(), lifecycle);
        return stampTunnel(server, plan, dests, lifecycle, recipe);
    }

    @SuppressWarnings("deprecation")
    private static TunnelGenerateResult stampTunnel(MinecraftServer server, TunnelPlanResult plan,
                                                      List<net.minecraft.core.GlobalPos> dests,
                                                      com.github.cerealklla.tinywyrlds.instance.WyrldLifecycle lifecycle, WyrldRecipe recipe) {
        int minF = Integer.MAX_VALUE, maxF = Integer.MIN_VALUE, minL = Integer.MAX_VALUE, maxL = Integer.MIN_VALUE;
        for (Placement placement : plan.placements()) {
            int[] box = worldBoundingBox(placement);
            minF = Math.min(minF, box[0]);
            maxF = Math.max(maxF, box[1]);
            minL = Math.min(minL, box[2]);
            maxL = Math.max(maxL, box[3]);
        }

        WyrldInstanceRecord instance = WyrldManager.createWyrld(server, (maxF - minF) + 2 * MARGIN, (maxL - minL) + 2 * MARGIN, lifecycle);
        ServerLevel level = server.getLevel(WyrldSpaceDimension.KEY);
        if (level == null) {
            return new TunnelGenerateResult(instance, java.util.Collections.nCopies(plan.entranceAnchors().size(), BlockPos.ZERO));
        }
        FreeRect inner = instance.innerRect();
        int worldForwardOffset = inner.x1() + MARGIN - minF;
        int worldLateralOffset = inner.z1() + MARGIN - minL;

        Map<Placement, List<com.github.cerealklla.tinywyrlds.arena.ArenaData.Spot>> arenaSpots = new java.util.IdentityHashMap<>();
        record PendingCell(BlockPos pos, BlockState state, int y, LocalPos localPos) {
        }
        List<PendingCell> pending = new ArrayList<>();
        List<MarkerSpot> markerSpots = new ArrayList<>();
        for (Placement placement : plan.placements()) {
            for (WyrldPrintCell cell : placement.record().cells()) {
                int[] rotatedFL = rotateForwardLateral(cell.relForward(), cell.relLateral(), placement.rotation());
                int localForward = placement.originForward() + rotatedFL[0];
                int localLateral = placement.originLateral() + rotatedFL[1];
                int localY = placement.originY() + cell.relY();
                int worldX = worldForwardOffset + localForward;
                int worldZ = worldLateralOffset + localLateral;
                int worldY = WyrldManager.BASELINE_Y + localY;
                LocalPos localPos = new LocalPos(localForward, localLateral, localY);
                BlockState seal = plan.doorSeals().get(localPos);
                BlockState finalState;
                if (seal != null) {
                    finalState = seal;
                } else {
                    BlockState rotated = cell.state().rotate(placement.rotation());
                    finalState = isConnectorArtifact(rotated) ? Blocks.AIR.defaultBlockState() : rotated;
                }
                BlockPos worldPos = new BlockPos(worldX, worldY, worldZ);
                if (placement.record().type() == WyrldPrintType.ARENA && finalState.getBlock() instanceof MarkerBlock arenaMarker
                        && (arenaMarker.kind() == MarkerKind.ENEMY || arenaMarker.kind() == MarkerKind.FRIENDLY)) {
                    arenaSpots.computeIfAbsent(placement, p -> new ArrayList<>())
                            .add(new com.github.cerealklla.tinywyrlds.arena.ArenaData.Spot(worldPos, arenaMarker.kind().name(), cell.tag().orElse("")));
                    finalState = Blocks.AIR.defaultBlockState();
                } else if (recipe != null && finalState.getBlock() instanceof MarkerBlock marker) {
                    markerSpots.add(new MarkerSpot(worldPos, marker.kind()));
                    finalState = Blocks.AIR.defaultBlockState();
                }
                pending.add(new PendingCell(worldPos, finalState, worldY, localPos));
            }
        }
        pending.sort(Comparator.comparingInt(PendingCell::y));
        for (PendingCell cell : pending) {
            level.setBlock(cell.pos(), cell.state(), 3);
        }
        registerArenas(server, instance, plan.placements(), arenaSpots, worldForwardOffset, worldLateralOffset, recipe);
        int dungeonEntranceCount = linkDungeonEntrances(level, pending.stream().map(PendingCell::pos).toList(), recipe);
        List<BlockPos> enemySpots = markerSpots.stream().filter(s -> s.kind() == MarkerKind.ENEMY).map(MarkerSpot::pos).toList();

        List<java.util.Set<LocalPos>> anchorCellSets = new ArrayList<>();
        for (Placement anchor : plan.entranceAnchors()) {
            anchorCellSets.add(cellStates(anchor).keySet());
        }
        List<List<BlockPos>> exitCellsPerAnchor = new ArrayList<>();
        for (int i = 0; i < anchorCellSets.size(); i++) {
            exitCellsPerAnchor.add(new ArrayList<>());
        }
        for (PendingCell cell : pending) {
            if (cell.state().getBlock() != ModBlocks.EXIT_PORTAL.get()) {
                continue;
            }
            for (int i = 0; i < anchorCellSets.size(); i++) {
                if (anchorCellSets.get(i).contains(cell.localPos())) {
                    exitCellsPerAnchor.get(i).add(cell.pos());
                    break;
                }
            }
        }
        for (List<BlockPos> exitCells : exitCellsPerAnchor) {
            spawnExitPortalPingMarkers(level, exitCells);
        }

        if (recipe != null) {
            populate(level, markerSpots, recipe);
        }

        BlockPos genericCenter = new BlockPos((int) Math.floor(inner.centerX()), instance.baselineY(), (int) Math.floor(inner.centerZ()));
        List<BlockPos> spawns = new ArrayList<>();
        for (Placement anchor : plan.entranceAnchors()) {
            spawns.add(tunnelSpawnPos(anchor, worldForwardOffset, worldLateralOffset).orElse(genericCenter));
        }

        List<com.github.cerealklla.tinywyrlds.instance.WyrldExitBinding> bindings = new ArrayList<>();
        for (int i = 0; i < exitCellsPerAnchor.size(); i++) {
            net.minecraft.core.GlobalPos dest = dests.get(i);
            for (BlockPos pos : exitCellsPerAnchor.get(i)) {
                bindings.add(new com.github.cerealklla.tinywyrlds.instance.WyrldExitBinding(pos, dest));
            }
        }
        // See the identical comment in stamp() -- same WyrldInstanceRecord#placements, so "what
        // room is this position in" works the same for a Tunnel as for an ordinary dungeon.
        List<GeneratedDungeonRecord.SavedPlacement> savedPlacements = plan.placements().stream()
                .map(p -> new GeneratedDungeonRecord.SavedPlacement(p.record().name(), p.record().type(), p.rotation(),
                        p.originForward(), p.originLateral(), p.originY()))
                .toList();
        WyrldInstanceRecord finalInstance = instance.withExitBindings(bindings).withTunnelSpawns(spawns).withPlacements(savedPlacements)
                .withSewer(instance.sewer().withStamped(dungeonEntranceCount, enemySpots,
                        exitCellsPerAnchor.stream().flatMap(List::stream).toList()));
        com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(server).putInstance(finalInstance);

        return new TunnelGenerateResult(finalInstance, spawns);
    }

    /** @param minCorner/@param maxCornerExclusive the piece's own real-world AABB inside Wyrld
     *  Space, in the same coordinate space {@code worldPos} was given in. */
    public record CurrentPieceInfo(String pieceName, WyrldPrintType pieceType, BlockPos minCorner, BlockPos maxCornerExclusive) {
    }

    /** Resolves which of {@code instance}'s own saved {@link WyrldInstanceRecord#placements}
     *  contains {@code worldPos} (a real block position inside the {@code tinywyrlds:wyrld_space}
     *  dimension), and that piece's own real-world AABB -- built for Lyfe's minimap (explicit user
     *  request, 2026-11-12: "show only the full room/connector/entrance/tunnel room that we are
     *  inside," switching as the player moves between pieces, instead of a normal scrolling-radius
     *  view).
     *
     * <p>Deliberately recomputes the local-to-world offset from the saved placements themselves
     * (re-deriving {@code minF}/{@code minL} across all of them, exactly like {@link #stamp}/
     * {@link #stampTunnel} do before ever creating the Wyrld) rather than persisting that offset
     * separately -- it's a pure, deterministic function of the already-saved placement data, so
     * there's nothing to keep in sync by storing it twice. Re-fetches each placement's own {@link
     * WyrldPrintRecord} by name/type (same as {@link #regenerate}'s own re-stamp path) -- a saved
     * WyrldPrint edited/renamed/deleted since this instance was generated is skipped rather than
     * failing the whole lookup, since a stale read shouldn't be able to break something as minor
     * as the minimap.
     *
     * @return empty if {@code instance} has no saved placements at all (every instance from before
     * this feature existed), or {@code worldPos} isn't inside any single one of them (e.g. a
     * connecting corridor cell that was never really "inside" any one room's own footprint to
     * begin with -- the caller falls back to whatever it already does for that case). */
    /** The current Wyrld instance's own whole usable placement area ({@code innerRect}, already in
     *  real world coordinates -- no placement lookup or local/world offset math needed at all) --
     *  added 2026-11-13 after Lyfe's minimap special case (see {@link #resolveCurrentPiece}'s own
     *  doc) turned out to be clipped too tightly: the user's actual complaint about "neighboring
     *  Wyrlds" was about a completely different, unrelated generated instance bleeding through, not
     *  about the *other* rooms/connectors within the same tunnel the player is walking through.
     *  {@code innerRect} is exactly the boundary that distinguishes those two cases correctly --
     *  every instance gets its own non-overlapping rect from {@link
     *  com.github.cerealklla.tinywyrlds.space.WyrldSpaceAllocator}, so clipping to it still can't
     *  leak a different instance's content, while no longer cutting off the rest of the player's
     *  own tunnel. */
    public static CurrentPieceInfo resolveCurrentInstanceBounds(WyrldInstanceRecord instance) {
        com.github.cerealklla.tinywyrlds.space.FreeRect inner = instance.innerRect();
        BlockPos min = new BlockPos(inner.x1(), instance.baselineY(), inner.z1());
        BlockPos max = new BlockPos(inner.x2(), instance.baselineY(), inner.z2());
        return new CurrentPieceInfo("(whole instance)", null, min, max);
    }

    public static Optional<CurrentPieceInfo> resolveCurrentPiece(WyrldInstanceRecord instance, BlockPos worldPos) {
        if (instance.placements().isEmpty()) {
            return Optional.empty();
        }
        List<Placement> placements = new ArrayList<>();
        for (GeneratedDungeonRecord.SavedPlacement saved : instance.placements()) {
            WyrldPrintStorage.get().load(saved.pieceName())
                    .filter(r -> r.type() == saved.pieceType())
                    .ifPresent(piece -> placements.add(new Placement(piece, saved.rotation(),
                            saved.originForward(), saved.originLateral(), saved.originY())));
        }
        if (placements.isEmpty()) {
            return Optional.empty();
        }

        int minF = Integer.MAX_VALUE, minL = Integer.MAX_VALUE;
        for (Placement placement : placements) {
            int[] box = worldBoundingBox(placement);
            minF = Math.min(minF, box[0]);
            minL = Math.min(minL, box[2]);
        }
        FreeRect inner = instance.innerRect();
        int worldForwardOffset = inner.x1() + MARGIN - minF;
        int worldLateralOffset = inner.z1() + MARGIN - minL;

        int localForward = worldPos.getX() - worldForwardOffset;
        int localLateral = worldPos.getZ() - worldLateralOffset;
        int localY = worldPos.getY() - WyrldManager.BASELINE_Y;

        for (Placement placement : placements) {
            int[] box = worldBoundingBox(placement);
            if (localForward >= box[0] && localForward < box[1]
                    && localLateral >= box[2] && localLateral < box[3]
                    && localY >= box[4] && localY < box[5]) {
                BlockPos min = new BlockPos(worldForwardOffset + box[0], WyrldManager.BASELINE_Y + box[4], worldLateralOffset + box[2]);
                BlockPos max = new BlockPos(worldForwardOffset + box[1], WyrldManager.BASELINE_Y + box[5], worldLateralOffset + box[3]);
                return Optional.of(new CurrentPieceInfo(placement.record().name(), placement.record().type(), min, max));
            }
        }
        return Optional.empty();
    }

    private static Optional<BlockPos> tunnelSpawnPos(Placement anchor, int worldForwardOffset, int worldLateralOffset) {
        if (anchor.record().spawnPoints().isEmpty()) {
            return Optional.empty();
        }
        WyrldPrintSpawn spawn = anchor.record().spawnPoints().get(0);
        int[] rotatedFL = rotateForwardLateral(spawn.relForward(), spawn.relLateral(), anchor.rotation());
        int worldX = worldForwardOffset + anchor.originForward() + rotatedFL[0];
        int worldZ = worldLateralOffset + anchor.originLateral() + rotatedFL[1];
        int worldY = WyrldManager.BASELINE_Y + anchor.originY() + spawn.relY();
        return Optional.of(new BlockPos(worldX, worldY, worldZ));
    }

    /** @param spawnPoints every real-world spot a player could land -- the ENTRANCE's own captured
     *  {@code WyrldPrintSpawn} marker(s), translated into real world coordinates. More than one is
     *  expected and fine (explicit user spec, 2026-10-14: "if a party arrives they all need their
     *  own spawn point"); empty if no ENTRANCE was available/placed (caller falls back to the
     *  Wyrld's own generic inner-rect center). {@code dungeonId} is {@code null} when this result
     *  came from {@link #regenerate} -- re-saving an already-saved layout under a new id would just
     *  accumulate duplicate files for no reason. */
    /** @param spawnedEnemyIds every entity UUID the recipe-driven population pass spawned from an
     *  ENEMY pool (never FRIENDLY) -- empty when {@code recipe} was null, see {@link #stamp}'s own
     *  doc. Lets an external caller (e.g. Myssions' entrance-quest bridge) track "defeat this
     *  specific dungeon's guardian" without this mod needing to know what a quest even is. */
    public record GenerateResult(WyrldInstanceRecord instance, List<BlockPos> spawnPoints, UUID dungeonId, List<UUID> spawnedEnemyIds) {
    }

    /**
     * Tries every candidate (in the given, already-shuffled order) and every rotation, returning
     * the first placement that both matches {@code frontier} and doesn't collide with anything
     * already placed.
     *
     * <p><b>Joined pieces touch, they don't overlap (explicit user spec, 2026-10-14: "connectors
     * of two prynts should touch, not overlap")</b>: a wall-type join no longer aligns the new
     * piece's own door to land in the *same cell* as the existing door -- that forced the two
     * pieces' entire shared wall plane into coincidence (every wall cell along that plane had to
     * agree, not just the door), which made spurious collisions far more likely than necessary
     * (e.g. a round room's curved-away corner cell landing on top of a straight piece's solid wall
     * cell one step further along the same plane, even though the actual doorway itself lined up
     * fine). The new piece's door is instead aligned 1 cell further out, along the existing door's
     * own real-world outward {@code facing} ({@code worldForward}/{@code worldLateral} are
     * literally real-world +X/EAST and +Z/SOUTH -- see {@code WyrldPrintArea.FRONT_DIRECTION}'s own
     * doc -- so {@code Direction#getStepX/Z} map onto this local space with no extra conversion),
     * so the two doors land in genuinely adjacent cells instead of the identical one. Floor-type
     * joins are unaffected (no {@code facing} to shift along -- a floor connector's own vertical
     * extent already keeps the two pieces from overlapping without needing one).
     *
     * <p><b>Collision rule, and why it's still air/solid-aware, not a flat "no shared cells"
     * rule</b>: even with pieces only touching now, a position is only a genuine problem if one
     * piece wants it *solid* and the other wants it *air* -- that's the one case that can silently
     * block a passage or erase content depending on stamp order. Solid-vs-solid and air-vs-air are
     * both harmless and explicitly allowed; this still matters for the (now much rarer, but not
     * impossible) case of a piece's geometry bulging into a neighboring piece's own footprint
     * beyond just the touching doorway.
     */
    private static Placement tryPlace(Frontier frontier, List<WyrldPrintRecord> candidates, Map<LocalPos, Boolean> occupied, RandomSource random) {
        int noMatchingKindPoint = 0;
        int facingMismatches = 0;
        int collisions = 0;
        boolean sampleLogged = false;
        for (WyrldPrintRecord candidate : candidates) {
            List<WyrldPrintPoint> ownPoints = shuffled(candidate.points().stream()
                    .filter(p -> p.wall() == frontier.wall() && p.size() == frontier.size()).toList(), random);
            if (ownPoints.isEmpty()) {
                noMatchingKindPoint++;
                continue;
            }
            for (WyrldPrintPoint point : ownPoints) {
                for (Rotation rotation : ALL_ROTATIONS) {
                    if (frontier.wall()) {
                        if (point.facing().isEmpty() || frontier.facing().isEmpty()) {
                            facingMismatches++;
                            continue;
                        }
                        if (rotation.rotate(point.facing().get()) != frontier.facing().get().getOpposite()) {
                            facingMismatches++;
                            continue;
                        }
                    }
                    // Two joined wall pieces should touch at their doorways, not overlap along the
                    // whole shared wall plane -- explicit user spec, 2026-10-14: "connectors of two
                    // prynts should touch, not overlap." Shift the alignment target 1 cell further
                    // out along the existing door's own outward-facing direction (worldForward is
                    // real-world +X/EAST, worldLateral is real-world +Z/SOUTH -- see
                    // WyrldPrintArea.FRONT_DIRECTION's own doc -- so Direction#getStepX/Z map
                    // directly onto this local space with no extra conversion needed), so the two
                    // doors land in adjacent cells instead of the same one.
                    int targetForward = frontier.worldForward();
                    int targetLateral = frontier.worldLateral();
                    if (frontier.wall()) {
                        Direction outward = frontier.facing().get();
                        targetForward += outward.getStepX();
                        targetLateral += outward.getStepZ();
                    }
                    int[] rotatedFL = rotateForwardLateral(point.relForward(), point.relLateral(), rotation);
                    int originForward = targetForward - rotatedFL[0];
                    int originLateral = targetLateral - rotatedFL[1];
                    int originY = frontier.worldY() - point.relY();
                    Placement candidatePlacement = new Placement(candidate, rotation, originForward, originLateral, originY, point);
                    List<LocalPos> conflicts = findCollisions(candidatePlacement, occupied);
                    if (conflicts.isEmpty()) {
                        return candidatePlacement;
                    }
                    collisions++;
                    // Diagnostic logging added 2026-10-14 after a real report of every candidate
                    // colliding for an L-Bend connector's second point -- logs the exact geometry
                    // of the FIRST failed attempt (candidate, rotation, origin, up to 3 real
                    // conflicting positions) so the actual overlap can be seen instead of guessed.
                    if (!sampleLogged) {
                        sampleLogged = true;
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < Math.min(3, conflicts.size()); i++) {
                            LocalPos p = conflicts.get(i);
                            sb.append(String.format("(f=%d,l=%d,y=%d) ", p.forward(), p.lateral(), p.y()));
                        }
                        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                                "tryPlace: first collision sample -- candidate='{}' rotation={} origin=(f={},l={},y={}) "
                                        + "ownPoint=(f={},l={},y={}) frontierWorld=(f={},l={},y={}) {} conflict(s), first few: {}",
                                candidate.name(), rotation, originForward, originLateral, originY,
                                point.relForward(), point.relLateral(), point.relY(),
                                frontier.worldForward(), frontier.worldLateral(), frontier.worldY(),
                                conflicts.size(), sb.toString().trim());
                    }
                }
            }
        }
        // Diagnostic logging added 2026-10-14 after a real report of a generate call dead-ending
        // almost immediately (target 10 rooms, got 1) -- without this, "no match" gave no way to
        // tell apart a facing/kind mismatch (expected, benign) from every real candidate colliding
        // (which would suggest a real geometry/collision bug worth chasing).
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(
                "tryPlace: no match for frontier (wall={}, facing={}, ownerType={}) among {} candidate(s) "
                        + "-- {} had no {}-kind point, {} facing mismatch(es), {} collision(s)",
                frontier.wall(), frontier.facing(), frontier.ownerType(), candidates.size(),
                noMatchingKindPoint, frontier.wall() ? "wall" : "floor", facingMismatches, collisions);
        return null;
    }

    private static List<LocalPos> findCollisions(Placement placement, Map<LocalPos, Boolean> occupied) {
        List<LocalPos> conflicts = new ArrayList<>();
        for (Map.Entry<LocalPos, Boolean> entry : cellStates(placement).entrySet()) {
            Boolean existing = occupied.get(entry.getKey());
            if (existing != null && !existing.equals(entry.getValue())) {
                conflicts.add(entry.getKey());
            }
        }
        return conflicts;
    }

    /** Every cell this placement would occupy, mapped to whether it's solid (not air). */
    private static Map<LocalPos, Boolean> cellStates(Placement placement) {
        Map<LocalPos, Boolean> result = new HashMap<>(placement.record().cells().size() * 2);
        for (WyrldPrintCell cell : placement.record().cells()) {
            int[] rotatedFL = rotateForwardLateral(cell.relForward(), cell.relLateral(), placement.rotation());
            LocalPos pos = new LocalPos(placement.originForward() + rotatedFL[0], placement.originLateral() + rotatedFL[1],
                    placement.originY() + cell.relY());
            result.put(pos, !cell.state().isAir());
        }
        return result;
    }

    /** {@code [minForward, maxForwardExclusive, minLateral, maxLateralExclusive, minY, maxYExclusive]} in world space. */
    private static int[] worldBoundingBox(Placement placement) {
        int[] local = localBounds(placement.record());
        int[] c1 = rotateForwardLateral(local[0], local[2], placement.rotation());
        int[] c2 = rotateForwardLateral(local[1], local[2], placement.rotation());
        int[] c3 = rotateForwardLateral(local[0], local[3], placement.rotation());
        int[] c4 = rotateForwardLateral(local[1], local[3], placement.rotation());
        int minF = Math.min(Math.min(c1[0], c2[0]), Math.min(c3[0], c4[0]));
        int maxF = Math.max(Math.max(c1[0], c2[0]), Math.max(c3[0], c4[0]));
        int minL = Math.min(Math.min(c1[1], c2[1]), Math.min(c3[1], c4[1]));
        int maxL = Math.max(Math.max(c1[1], c2[1]), Math.max(c3[1], c4[1]));
        return new int[]{
                placement.originForward() + minF, placement.originForward() + maxF + 1,
                placement.originLateral() + minL, placement.originLateral() + maxL + 1,
                placement.originY() + placement.record().minY(), placement.originY() + placement.record().maxY() + 1
        };
    }

    /** {@code [minForward, maxForward, minLateral, maxLateral]}, scanned once from cells+points. */
    private static int[] localBounds(WyrldPrintRecord record) {
        int minF = Integer.MAX_VALUE, maxF = Integer.MIN_VALUE, minL = Integer.MAX_VALUE, maxL = Integer.MIN_VALUE;
        for (WyrldPrintCell cell : record.cells()) {
            minF = Math.min(minF, cell.relForward());
            maxF = Math.max(maxF, cell.relForward());
            minL = Math.min(minL, cell.relLateral());
            maxL = Math.max(maxL, cell.relLateral());
        }
        for (WyrldPrintPoint point : record.points()) {
            minF = Math.min(minF, point.relForward());
            maxF = Math.max(maxF, point.relForward());
            minL = Math.min(minL, point.relLateral());
            maxL = Math.max(maxL, point.relLateral());
        }
        return new int[]{minF, maxF, minL, maxL};
    }

    /** Standard Minecraft Y-axis rotation of a (forward, lateral) offset pair, matching {@link
     *  Rotation#rotate(Direction)}'s own convention (confirmed against its real source: {@code
     *  CLOCKWISE_90} == {@code Direction#getClockWise()}). */
    static int[] rotateForwardLateral(int forward, int lateral, Rotation rotation) {
        return switch (rotation) {
            case NONE -> new int[]{forward, lateral};
            case CLOCKWISE_90 -> new int[]{-lateral, forward};
            case CLOCKWISE_180 -> new int[]{-forward, -lateral};
            case COUNTERCLOCKWISE_90 -> new int[]{lateral, -forward};
        };
    }

    /** Adds every one of {@code placement}'s own connector points as a new open frontier, except
     *  the one it was just attached with ({@code placement.consumedPoint()}, identified by
     *  identity). Used to compare world positions against the old, now-consumed frontier instead --
     *  that broke the moment joined pieces stopped sharing the same cell (see {@code tryPlace}'s own
     *  "touch, not overlap" doc): the newly placed piece's own door is now a cell away from where
     *  the old frontier was, so it could never match by position again, and every wall-type join
     *  started silently re-opening its own just-used door as a brand new frontier -- a real,
     *  confirmed-live bug (a generate call repeatedly re-placing the identical piece at the
     *  identical spot, inflating the reported room count with duplicates of itself). */
    private static void addFrontiers(List<Frontier> frontiers, Placement placement) {
        addFrontiers(frontiers, placement, 0);
    }

    /** @param parentBranchDepth the {@link Frontier#branchDepth()} of the frontier {@code placement}
     *  was just attached to (0 for a root placement with no parent, e.g. the first piece of a plan).
     *  Every ordinary (non-Tunnel) caller just uses the 2-arg overload above -- branch depth is only
     *  ever consulted by Tunnel generation, so passing a real value elsewhere would be inert anyway. */
    private static void addFrontiers(List<Frontier> frontiers, Placement placement, int parentBranchDepth) {
        boolean isFork = placement.record().points().size() > 2;
        int childBranchDepth = isFork ? 0 : parentBranchDepth + 1;
        for (WyrldPrintPoint point : placement.record().points()) {
            if (point == placement.consumedPoint()) {
                continue; // this is the point that was just used to attach -- not a new frontier.
            }
            int[] rotatedFL = rotateForwardLateral(point.relForward(), point.relLateral(), placement.rotation());
            int worldForward = placement.originForward() + rotatedFL[0];
            int worldLateral = placement.originLateral() + rotatedFL[1];
            int worldY = placement.originY() + point.relY();
            Optional<Direction> worldFacing = point.facing().map(f -> placement.rotation().rotate(f));
            frontiers.add(new Frontier(worldForward, worldLateral, worldY, point.wall(), worldFacing, placement.record().type(), point.size(), placement, childBranchDepth));
        }
    }

    private static <T> List<T> shuffled(List<T> source, RandomSource random) {
        List<T> copy = new ArrayList<>(source);
        for (int i = copy.size() - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            Collections.swap(copy, i, j);
        }
        return copy;
    }

    /** {@code BlockState#rotate(Rotation)} (no level/position context) is deprecated in favor of a
     *  context-aware overload -- not needed here, since every block this mod ever captures
     *  (doors, cobblestone, wool, candles, etc.) rotates correctly with no world context.
     *
     * <p>When {@code recipe} is non-null, every marker block (see {@code
     * wyrldprint.marker.MarkerKind}) is cleared to air during stamping and handed to {@link
     * #populate} afterward instead -- a LOOT_* marker becomes a real chest holding one item picked
     * from that tier's pool (or stays air if the pool is empty), ENEMY/FRIENDLY become a real
     * spawned entity picked from the matching pool (or stay air if empty), and INTERACTIVE always
     * becomes a plain lever -- the simplest literal reading of the spec's own "buttons, switches,
     * etc." example, not something a recipe's pools need to pick between. When {@code recipe} is
     * null (the plain {@code generate}/{@code regenerate} overloads), marker blocks are left
     * exactly as captured -- unchanged, pre-existing behavior. */
    @SuppressWarnings("deprecation")
    private static GenerateResult stamp(MinecraftServer server, List<Placement> placements, Placement entrancePlacement,
                                         Map<LocalPos, BlockState> doorSeals, UUID dungeonId, WyrldRecipe recipe) {
        int minF = Integer.MAX_VALUE, maxF = Integer.MIN_VALUE, minL = Integer.MAX_VALUE, maxL = Integer.MIN_VALUE;
        for (Placement placement : placements) {
            int[] box = worldBoundingBox(placement);
            minF = Math.min(minF, box[0]);
            maxF = Math.max(maxF, box[1]);
            minL = Math.min(minL, box[2]);
            maxL = Math.max(maxL, box[3]);
        }

        WyrldInstanceRecord instance = WyrldManager.createWyrld(server, (maxF - minF) + 2 * MARGIN, (maxL - minL) + 2 * MARGIN);
        ServerLevel level = server.getLevel(WyrldSpaceDimension.KEY);
        if (level == null) {
            return new GenerateResult(instance, List.of(), dungeonId, List.of());
        }
        FreeRect inner = instance.innerRect();
        int worldForwardOffset = inner.x1() + MARGIN - minF;
        int worldLateralOffset = inner.z1() + MARGIN - minL;

        record PendingCell(BlockPos pos, BlockState state, int y, java.util.Optional<String> tag) {
        }
        List<PendingCell> pending = new ArrayList<>();
        List<MarkerSpot> markerSpots = new ArrayList<>();
        Map<Placement, List<com.github.cerealklla.tinywyrlds.arena.ArenaData.Spot>> arenaSpots = new java.util.IdentityHashMap<>();
        for (Placement placement : placements) {
            for (WyrldPrintCell cell : placement.record().cells()) {
                int[] rotatedFL = rotateForwardLateral(cell.relForward(), cell.relLateral(), placement.rotation());
                int localForward = placement.originForward() + rotatedFL[0];
                int localLateral = placement.originLateral() + rotatedFL[1];
                int localY = placement.originY() + cell.relY();
                int worldX = worldForwardOffset + localForward;
                int worldZ = worldLateralOffset + localLateral;
                int worldY = WyrldManager.BASELINE_Y + localY;
                BlockState seal = doorSeals.get(new LocalPos(localForward, localLateral, localY));
                BlockState finalState;
                if (seal != null) {
                    finalState = seal;
                } else {
                    BlockState rotated = cell.state().rotate(placement.rotation());
                    finalState = isConnectorArtifact(rotated) ? Blocks.AIR.defaultBlockState() : rotated;
                }
                BlockPos worldPos = new BlockPos(worldX, worldY, worldZ);
                if (placement.record().type() == WyrldPrintType.ARENA && finalState.getBlock() instanceof MarkerBlock arenaMarker
                        && (arenaMarker.kind() == MarkerKind.ENEMY || arenaMarker.kind() == MarkerKind.FRIENDLY)) {
                    // Arena enemy/NPC markers never spawn on generation -- only the arena's own rules spawn
                    // them, by group (2026-11-30, see arena.ArenaManager). Loot/interactive markers fill as usual.
                    arenaSpots.computeIfAbsent(placement, p -> new ArrayList<>())
                            .add(new com.github.cerealklla.tinywyrlds.arena.ArenaData.Spot(worldPos, arenaMarker.kind().name(), cell.tag().orElse("")));
                    finalState = Blocks.AIR.defaultBlockState();
                } else if (recipe != null && finalState.getBlock() instanceof MarkerBlock marker) {
                    markerSpots.add(new MarkerSpot(worldPos, marker.kind()));
                    finalState = Blocks.AIR.defaultBlockState();
                }
                pending.add(new PendingCell(worldPos, finalState, worldY, cell.tag()));
            }
        }
        pending.sort(Comparator.comparingInt(PendingCell::y));
        for (PendingCell cell : pending) {
            level.setBlock(cell.pos(), cell.state(), 3);
            // A tag captured off a TaggedInteractiveBlockEntity in the crafting zone (see
            // WyrldPrintCapture's own doc) -- the one moment this specific placed block gets a real
            // dungeonInstanceId, since no generated instance existed yet when the tag was authored.
            if (cell.tag().isPresent()
                    && level.getBlockEntity(cell.pos()) instanceof com.github.cerealklla.tinywyrlds.wyrldprint.interactive.TaggedInteractiveBlockEntity tagged) {
                tagged.setTagAndInstance(cell.tag().get(), instance.id());
            }
        }
        registerArenas(server, instance, placements, arenaSpots, worldForwardOffset, worldLateralOffset, recipe);
        int dungeonEntranceCount = linkDungeonEntrances(level, pending.stream().map(PendingCell::pos).toList(), recipe);
        List<BlockPos> enemySpots = markerSpots.stream().filter(s -> s.kind() == MarkerKind.ENEMY).map(MarkerSpot::pos).toList();

        List<BlockPos> exitPortalCells = new ArrayList<>();
        for (PendingCell cell : pending) {
            if (cell.state().getBlock() == ModBlocks.EXIT_PORTAL.get()) {
                exitPortalCells.add(cell.pos());
            }
        }
        spawnExitPortalPingMarkers(level, exitPortalCells);

        List<UUID> spawnedEnemyIds = recipe != null ? populate(level, markerSpots, recipe) : List.of();

        List<BlockPos> spawnPoints = new ArrayList<>();
        if (entrancePlacement != null) {
            for (WyrldPrintSpawn spawn : entrancePlacement.record().spawnPoints()) {
                int[] rotatedFL = rotateForwardLateral(spawn.relForward(), spawn.relLateral(), entrancePlacement.rotation());
                int worldX = worldForwardOffset + entrancePlacement.originForward() + rotatedFL[0];
                int worldZ = worldLateralOffset + entrancePlacement.originLateral() + rotatedFL[1];
                int worldY = WyrldManager.BASELINE_Y + entrancePlacement.originY() + spawn.relY();
                spawnPoints.add(new BlockPos(worldX, worldY, worldZ));
            }
        }

        // Saved onto the instance itself (not just the GeneratedDungeonRecord savedPlacements was
        // already built from) so "what room is this position in" works for every instance
        // uniformly -- see WyrldInstanceRecord#placements' own doc, built for Lyfe's minimap.
        List<GeneratedDungeonRecord.SavedPlacement> savedPlacements = placements.stream()
                .map(p -> new GeneratedDungeonRecord.SavedPlacement(p.record().name(), p.record().type(), p.rotation(),
                        p.originForward(), p.originLateral(), p.originY()))
                .toList();
        WyrldInstanceRecord finalInstance = instance.withPlacements(savedPlacements)
                .withSewer(instance.sewer().withStamped(dungeonEntranceCount, enemySpots, exitPortalCells));
        com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(server).putInstance(finalInstance);

        return new GenerateResult(finalInstance, spawnPoints, dungeonId, spawnedEnemyIds);
    }

    /**
     * One {@link ExitPortalPingMarkerEntity} per connected {@code ExitPortalBlock} sheet actually
     * placed by this generation -- a captured Entrance's exit portal is just raw {@code
     * WyrldPrintCell} state like any other block, stamped above with no special handling at all, so
     * (unlike {@code ExitPortalItem#useOn}'s own authoring-time spawn) nothing here would otherwise
     * ever create the marker a real generated instance actually needs. Flood-fills face-adjacent
     * cells (same connectivity concept {@code ExitPortalBlock#breakConnectedNeighbors} already uses
     * for the opposite purpose) purely to dedupe a multi-cell 3x3/5x5 sheet down to exactly one
     * marker, not one per cell.
     */
    private static void spawnExitPortalPingMarkers(ServerLevel level, List<BlockPos> exitPortalCells) {
        java.util.Set<BlockPos> remaining = new java.util.HashSet<>(exitPortalCells);
        while (!remaining.isEmpty()) {
            BlockPos start = remaining.iterator().next();
            java.util.Deque<BlockPos> queue = new java.util.ArrayDeque<>();
            queue.add(start);
            remaining.remove(start);
            while (!queue.isEmpty()) {
                BlockPos current = queue.poll();
                for (Direction direction : Direction.values()) {
                    BlockPos neighbor = current.relative(direction);
                    if (remaining.remove(neighbor)) {
                        queue.add(neighbor);
                    }
                }
            }
            ExitPortalPingMarkerEntity.create(level, start);
        }
    }

    /** A real generated dungeon never shows the raw Connector Point door/trapdoor or its glass
     *  fill -- explicit user spec, 2026-10-14: "the connector door and glass need to NOT be built
     *  into the world." Those are purely authoring-time matching/visual aids; once the generator
     *  has used a point to join two pieces, the real stamped result should just be an open passage
     *  (air) there instead. In practice the glass half of this is already a no-op for any normally
     *  captured record (`WyrldPrintCapture` already clears it back to air at save time), but this
     *  check stays defense-in-depth rather than relying on that alone. Only reached for a door cell
     *  that isn't already overridden by {@code doorSeals} -- a door that never found anything to
     *  join gets real neighboring material instead of air (see {@code planPlacements}'s own
     *  door-sealing pass). */
    private static boolean isConnectorArtifact(BlockState state) {
        if (state.getBlock() instanceof ConnectorArrowBlock || state.getBlock() instanceof FloorConnectorPointBlock) {
            return true;
        }
        for (ConnectorPointSize size : ConnectorPointSize.values()) {
            if (state.getBlock() == size.glassBlock()) {
                return true;
            }
        }
        return false;
    }

    /** {@code consumedPoint} is the exact {@code WyrldPrintPoint} instance (from {@code
     *  record.points()}) that was used to attach this placement to whatever frontier it joined --
     *  {@code null} for the very first/anchor placement, which wasn't attached to anything.
     *  Identity, not a recomputed world position, is what {@code addFrontiers} uses to recognize
     *  "this door is already spoken for" -- see that method's own doc for why a position comparison
     *  stopped working once joined pieces only touch instead of sharing the same cell. */
    private record Placement(WyrldPrintRecord record, Rotation rotation, int originForward, int originLateral, int originY,
                              WyrldPrintPoint consumedPoint) {
        Placement(WyrldPrintRecord record, Rotation rotation, int originForward, int originLateral, int originY) {
            this(record, rotation, originForward, originLateral, originY, null);
        }
    }

    /** {@code ownerType} is the type of the piece this point belongs to -- used to enforce
     *  connectors always sitting between two rooms (see the main planning loop). {@code size} is
     *  the connector point's own gauge -- only a candidate point of the exact same {@code
     *  ConnectorPointSize} is ever tried against this frontier (explicit user spec, 2026-10-14:
     *  "enforce connector size matches" -- a small door can no longer join a large one). {@code
     *  ownerPlacement} is the real placement this point belongs to -- used by the door-sealing pass
     *  to find the connector's own wall material when the point never gets consumed. */
    /** {@code branchDepth} is how many non-forking (<=2-door) pieces separate this frontier from
     *  the nearest fork (a 3+-door piece) or the tunnel's own root -- reset to 0 the moment a fork
     *  is placed, incremented by 1 for every ordinary pass-through piece otherwise. Only meaningful
     *  for (and only ever consulted by) {@code planTunnelPlacements}'s own minimum-branch-length
     *  check -- irrelevant, always 0, for ordinary (non-Tunnel) generation. */
    private record Frontier(int worldForward, int worldLateral, int worldY, boolean wall, Optional<Direction> facing,
                             WyrldPrintType ownerType, ConnectorPointSize size, Placement ownerPlacement, int branchDepth) {
    }

    /** A single cell position in the shared local (forward, lateral, Y) planning space every
     *  placement is computed in -- not yet a real {@code BlockPos}, see {@code stamp}. */
    private record LocalPos(int forward, int lateral, int y) {
    }

    /** A marker block's real world position, captured during {@code stamp} and handed to {@link
     *  #populate} once every ordinary cell is placed. */
    private record MarkerSpot(BlockPos pos, MarkerKind kind) {
    }

    /** The actual WyrldRecipe-driven content pass -- see {@code stamp}'s own doc for what each
     *  {@code MarkerKind} becomes. A fresh {@code RandomSource} per call (not shared with planning)
     *  is deliberate: which specific item/entity gets picked should vary between a {@code generate}
     *  and a later {@code regenerate} of the same layout, per the explicit spec {@code regenerate}'s
     *  own doc already quotes. @return every entity UUID spawned from an ENEMY pool specifically
     *  (never FRIENDLY) -- see {@code GenerateResult#spawnedEnemyIds}' own doc for why. */
    private static List<UUID> populate(ServerLevel level, List<MarkerSpot> spots, WyrldRecipe recipe) {
        RandomSource random = RandomSource.create();
        List<UUID> spawnedEnemyIds = new ArrayList<>();
        for (MarkerSpot spot : spots) {
            switch (spot.kind()) {
                case LOOT_COMMON -> placeLoot(level, spot.pos(), recipe.commonLoot(), random);
                case LOOT_RARE -> placeLoot(level, spot.pos(), recipe.rareLoot(), random);
                case LOOT_EPIC -> placeLoot(level, spot.pos(), recipe.epicLoot(), random);
                case ENEMY -> {
                    // hasMobs (2026-11-30) replaced the old HasMobs/MobFree Tags -- see WyrldRecipe.
                    if (recipe.hasMobs()) {
                        spawnFromPool(level, spot.pos(), recipe.enemyPool(), random).ifPresent(spawnedEnemyIds::add);
                    }
                }
                case FRIENDLY -> spawnFromPool(level, spot.pos(), recipe.friendlyPool(), random);
                case INTERACTIVE -> level.setBlock(spot.pos(), Blocks.LEVER.defaultBlockState(), 3);
            }
        }
        return spawnedEnemyIds;
    }

    /** An empty pool leaves the marker's position as the air {@code stamp} already cleared it to --
     *  no recipe content for that tier yet is a real, valid state, not an error. */
    private static void placeLoot(ServerLevel level, BlockPos pos, List<WyrldLootEntry> pool, RandomSource random) {
        if (pool.isEmpty()) {
            return;
        }
        WyrldLootEntry picked = pickWeighted(pool, WyrldLootEntry::weight, random);
        level.setBlock(pos, Blocks.CHEST.defaultBlockState(), 3);
        if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
            chest.setItem(0, picked.item().copy());
        }
    }

    /** Same "empty pool leaves it air" rule as {@link #placeLoot} -- also skips quietly if the
     *  stored entity type id no longer resolves to a real registered entity (renamed/removed since
     *  the recipe was authored), same defensive lookup Myssions' own {@code QuestMobSpawnTicker}
     *  uses for the identical {@code Identifier}-to-{@code EntityType} resolution. */
    private static Optional<UUID> spawnFromPool(ServerLevel level, BlockPos pos, List<WyrldEntityEntry> pool, RandomSource random) {
        if (pool.isEmpty()) {
            return Optional.empty();
        }
        WyrldEntityEntry picked = pickWeighted(pool, WyrldEntityEntry::weight, random);
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(picked.entityTypeId()).orElse(null);
        if (type == null) {
            return Optional.empty();
        }
        Entity entity = type.create(level, EntitySpawnReason.MOB_SUMMONED);
        if (entity == null) {
            return Optional.empty();
        }
        entity.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
        level.addFreshEntity(entity);
        return Optional.of(entity.getUUID());
    }

    private static <T> T pickWeighted(List<T> pool, java.util.function.ToIntFunction<T> weightOf, RandomSource random) {
        int totalWeight = 0;
        for (T entry : pool) {
            totalWeight += Math.max(0, weightOf.applyAsInt(entry));
        }
        if (totalWeight <= 0) {
            return pool.get(random.nextInt(pool.size()));
        }
        int roll = random.nextInt(totalWeight);
        int cumulative = 0;
        for (T entry : pool) {
            cumulative += Math.max(0, weightOf.applyAsInt(entry));
            if (roll < cumulative) {
                return entry;
            }
        }
        return pool.get(pool.size() - 1);
    }
}
