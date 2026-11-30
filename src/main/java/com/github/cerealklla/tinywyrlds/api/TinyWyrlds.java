package com.github.cerealklla.tinywyrlds.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.github.cerealklla.tinywyrlds.instance.WyrldExitHandler;
import com.github.cerealklla.tinywyrlds.instance.WyrldLifecycle;
import com.github.cerealklla.tinywyrlds.registration.ModBlocks;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.EntranceEnterResult;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.EntranceEnterResults;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.TunnelDoorBlock;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.TunnelDoorBlockEntity;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.WyrldEntranceEntity;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldEntityEntry;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipe;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipeStorage;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * This mod's first public cross-mod facade -- same "thin wrapper over real internals" convention
 * as every other {@code api.X} in this suite (e.g. {@code api.Myssions}, {@code api.Blueprynts}).
 * The listening mod (e.g. Myssions, for the quest-triggered Entrance variant -- see
 * design-document.md's Entrance-generation subsystem) owns its own {@code bridge.X} wrapper around
 * this, guarded by {@code ModList.get().isLoaded("tinywyrlds")}; this mod never references the
 * caller back.
 */
public final class TinyWyrlds {

    private TinyWyrlds() {
    }

    /** Places a real, per-player-visible {@code WyrldEntranceEntity} at {@code pos} -- {@code
     *  entranceId} is the caller's own identity for it (e.g. a Myssions quest instance's {@code
     *  instanceId}), {@code recipeName} is which saved {@code WyrldRecipe} it generates from the
     *  first time someone enters, and {@code ownerPlayerId} is the one player who can currently see
     *  it at all (per the original spec: "only be visible to players with that quest's UUID
     *  accepted" -- party-sharing more than one owner is real, deferred follow-up work, no party
     *  system exists anywhere in this suite yet). */
    public static void spawnEntrance(ServerLevel level, BlockPos pos, UUID entranceId, String recipeName, UUID ownerPlayerId) {
        WyrldEntranceEntity.create(level, pos, entranceId, recipeName, ownerPlayerId);
    }

    /** Removes every {@code WyrldEntranceEntity} matching {@code entranceId} within a generous
     *  search radius of {@code nearPos} -- for a caller to clean up after itself once its own
     *  entrance is no longer needed (e.g. the quest it belongs to finished or was abandoned). */
    public static void despawnEntrance(ServerLevel level, BlockPos nearPos, UUID entranceId) {
        double radius = 256.0;
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(
                nearPos.getX() - radius, level.getMinY(), nearPos.getZ() - radius,
                nearPos.getX() + radius, level.getMaxY(), nearPos.getZ() + radius);
        for (WyrldEntranceEntity entrance : level.getEntitiesOfClass(WyrldEntranceEntity.class, box,
                e -> entranceId.equals(e.entranceId()))) {
            entrance.discard();
        }
    }

    /** Entity-free entry: generates (or reuses) a Wyrld from {@code recipeName} and teleports
     *  {@code player} straight in, with nothing placed in the world at all -- for a caller that
     *  needs a one-shot "put this player into a Wyrld right now" event rather than a standing,
     *  walk-into-it entrance (e.g. Arryval's new-player onboarding). {@code entranceId} is still the
     *  caller's own identity for this entry, same as {@link #spawnEntrance}'s, so {@link
     *  #getEnterResult} keeps working identically either way. See {@code
     *  WyrldEntranceEntity#enterDirect}'s own doc for why this exists.
     *  @return {@code false} on the same failure cases {@link #spawnEntrance}'s own entity would log
     *      and refuse on (missing recipe, no usable WyrldPrint content, Wyrld Space not loaded). */
    public static boolean enterEntranceDirect(ServerPlayer player, UUID entranceId, String recipeName) {
        return WyrldEntranceEntity.enterDirect(player, entranceId, recipeName);
    }

    /** What the last real entry through this entrance id produced, if any -- a plain synchronous
     *  read against {@code EntranceEnterResults} (see its own doc), so a caller like Myssions'
     *  {@code bridge.TinyWyrldsEntranceBridge} can poll for "has a player entered yet, and what
     *  entity did the ENEMY pool spawn" from its own periodic ticker, matching this suite's own
     *  established bridge-polls-the-source-mod convention rather than needing any shared event. */
    public static Optional<EntranceEnterResult> getEnterResult(UUID entranceId) {
        return EntranceEnterResults.get(entranceId);
    }

    /** See {@link WyrldExitHandler}'s own doc -- a chance to intercept/claim a player's exit from a Wyrld before the real teleport happens. */
    public static void registerExitHandler(WyrldExitHandler handler) {
        com.github.cerealklla.tinywyrlds.instance.WyrldExitHooks.register(handler);
    }

    /**
     * A genuine toggle of the lever/button tagged {@code tag} within dungeon instance {@code
     * dungeonInstanceId} -- on becomes off, off becomes on, unconditionally (see {@code
     * interactive.TaggedInteractiveBlockEntity#toggle}'s own doc for why it must never silently
     * fail to flip). {@code dungeonInstanceId} is the real generated Wyrld's own id (a {@link
     * EntranceEnterResult#wyrldId}, not the entrance id passed to {@link #spawnEntrance}). Added
     * 2026-11-06, explicit user design: "a way for a quest to target a specific lever" -- the tag
     * is authored once, directly onto the block, while building the room (see {@code
     * interactive.TaggedInteractiveBlockEntity}'s own doc for the full design and why there's
     * deliberately no position-keyed lookup table anywhere in this). A no-op if nothing's currently
     * registered under that (instance, tag) pair -- e.g. the tag doesn't exist in this recipe's own
     * WyrldPrint, or (very unlikely in practice) the tagged block's chunk isn't currently loaded.
     */
    public static void toggleState(UUID dungeonInstanceId, String tag) {
        com.github.cerealklla.tinywyrlds.wyrldprint.interactive.TaggedInteractiveRegistry.find(dungeonInstanceId, tag)
                .ifPresent(com.github.cerealklla.tinywyrlds.wyrldprint.interactive.TaggedInteractiveBlockEntity::toggle);
    }

    /**
     * Clears {@code player}'s own "I'm currently inside a Wyrld" tracking state -- real fix,
     * 2026-11-06, for a serious live bug (Arryval's own exit-portal picker): a {@link
     * WyrldExitHandler} that claims an exit and teleports the player itself (rather than letting the
     * real {@code wyrldprint.entrance.ExitPortalBlock} portal mechanism run) was never calling
     * {@code instance.WyrldManager#resolveLeaveDestination} at all, since that only happens inside
     * the vanilla {@code Portal#getPortalDestination} path this exact claim mechanism exists to
     * bypass. Left unresolved, the player's own {@code instance.PlayerWyrldData#currentWyrldId}
     * stayed permanently set to the Wyrld they'd just left -- so {@code instance.WyrldRespawnListener}
     * (which keys purely off that persisted field, not the player's real current dimension) incorrectly
     * sent them back into that Wyrld on their *next* death, anywhere, including a death that happened
     * nowhere near a Wyrld at all. Call this immediately after performing any such direct teleport, in
     * addition to -- not instead of -- the real teleport itself; the discarded return value ({@code
     * instance.WyrldManager.LeaveDestination}) is irrelevant here since the caller already knows
     * exactly where the player is really going.
     */
    public static void markLeftWyrld(ServerPlayer player) {
        com.github.cerealklla.tinywyrlds.instance.WyrldManager.resolveLeaveDestination(player);
    }

    /**
     * Ensures a {@code WyrldRecipe} named {@code name} exists AND has at least the given friendly/
     * enemy content -- creates it from scratch if missing entirely, but also tops up either pool on
     * an *already-existing* recipe if that specific pool is still empty. Added 2026-11-09, explicit
     * user instruction, after this exact gap bit a real player twice: the previously-documented
     * one-time manual admin setup ({@code /tinywyrlds recipe create/addfriendly/setentrance}) had to
     * be run by hand against Production, then had to be run AGAIN for a fresh singleplayer world,
     * since a {@code WyrldRecipe} is per-world persisted data like everything else this mod owns --
     * there is no way to "pre-ship" one.
     *
     * <p><b>Real follow-up bug, same day</b>: the first version of this method only ever checked
     * "does a recipe with this name exist at all," and skipped everything else if so -- a real live
     * report ("still no zombies") traced back to this: a player's own game instance had already
     * created this exact recipe during an earlier test, before an {@code enemy_pool} was ever added
     * to it server-side, so every later fix to Production's own copy was irrelevant to that
     * player's own already-existing, now-permanently-stale local copy -- this method's own "exists"
     * check was satisfied forever regardless. Checking each pool independently, and topping up
     * whichever one is still empty, means a content addition like this self-heals on every instance
     * it's missing from, not just the very first one it's ever run against. Idempotent and safe to
     * call on every server boot (same "generate once if missing," now extended to "and keep
     * reconciled," shape every other {@code nuclyus.server.PersistedServerStore} consumer in this
     * suite otherwise follows) -- a caller like Arryval's own tutorial bootstrap should call this
     * unconditionally at {@code ServerStartingEvent}, every boot, on every world, so neither the
     * recipe nor its intended content can ever go missing again regardless of how the world/server
     * came to exist or what it already had saved from an earlier version of this method's intent.
     *
     * <p>{@code useLatestTutorialPrint} replaced a {@code String entranceName} parameter of the
     * same name/position, 2026-11-11 -- the only real caller (Arryval's tutorial recipe) always
     * passed a fixed {@code ENTRANCE} name, which needed a new one-time {@code /tinywyrlds recipe
     * setentrance} admin command every time the room was re-captured. {@code true} here instead
     * sets {@link WyrldRecipe#useLatestTutorialPrint()} (see {@link WyrldPrintType#TUTORIAL}'s own
     * doc), which self-heals the exact same stale-local-copy way the pool top-up above does: an
     * already-existing recipe that still has this flag {@code false} (e.g. one created before this
     * change) gets flipped to {@code true} on the very next boot, no re-creation needed.
     */
    public static void ensureRecipeExists(String name, int minRooms, int maxRooms,
            Identifier friendlyEntityType, int friendlyWeight,
            Identifier enemyEntityType, int enemyWeight, boolean useLatestTutorialPrint) {
        Optional<WyrldRecipe> existing = WyrldRecipeStorage.get().load(name);
        WyrldRecipe recipe = existing.orElseGet(() -> WyrldRecipe.empty(name, minRooms, maxRooms).withUseLatestTutorialPrint(useLatestTutorialPrint));
        boolean changed = existing.isEmpty();
        if (recipe.friendlyPool().isEmpty()) {
            recipe = recipe.withFriendlyAdded(new WyrldEntityEntry(friendlyEntityType, friendlyWeight));
            changed = true;
        }
        if (recipe.enemyPool().isEmpty()) {
            recipe = recipe.withEnemyAdded(new WyrldEntityEntry(enemyEntityType, enemyWeight));
            changed = true;
        }
        if (useLatestTutorialPrint && !recipe.useLatestTutorialPrint()) {
            recipe = recipe.withUseLatestTutorialPrint(true);
            changed = true;
        }
        if (changed) {
            WyrldRecipeStorage.get().save(recipe);
        }
    }

    /**
     * Tops up an already-existing recipe's {@link com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LootTier
     * #COMMON} loot pool with {@code item} (weight {@code weight}) if that pool is still empty --
     * same self-healing "top up whichever pool is still empty" shape {@link #ensureRecipeExists}
     * already uses for the friendly/enemy pools, just for a guaranteed common-loot item instead of a
     * weighted random one. A no-op if {@code name} doesn't exist at all (call {@link
     * #ensureRecipeExists} first) or already has at least one common-loot entry. Added 2026-11-11
     * for Arryval's tutorial recipe, which seeds the "Kyngdoms, A History" welcome book here instead
     * of granting it as a Kyt (explicit user instruction, same incident as {@code
     * WyrldEntranceEntity#enterDirect}'s own doc).
     */
    public static void ensureCommonLootExists(String name, net.minecraft.world.item.ItemStack item, int weight) {
        WyrldRecipeStorage.get().load(name).ifPresent(recipe -> {
            if (recipe.commonLoot().isEmpty()) {
                WyrldRecipeStorage.get().save(recipe.withLootAdded(
                        com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LootTier.COMMON,
                        new com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldLootEntry(item, weight)));
            }
        });
    }

    /** Every settlement Tunnel (automatic natural-village placement and Mayor-placed Tunnel
     *  Stakes alike -- both route through {@link #ensureTunnelRecipeExists}) requires exactly this
     *  tag set, explicit user spec 2026-11-11: "alter the settlement tunnel required tags to be
     *  'Human', 'WellLit', and 'CitySewer'." Confirmed against the real saved WyrldPrints before
     *  applying this: a "Human"-themed Room/Connector/Entrance already exists with all three tags,
     *  separate from an untagged/"Natural" variant, so this is a real, satisfiable content split,
     *  not a guess that happens to brick generation. */
    private static final List<String> SETTLEMENT_TUNNEL_REQUIRED_TAGS = List.of("Human", "WellLit", "CitySewer");

    /** Same self-healing creates-if-missing idempotent shape as {@link #ensureRecipeExists}, but
     *  for a bare Tunnel recipe with no loot/mob pools at all -- the exact shape {@code
     *  zone.NaturalSettlementTunnelPlacer}'s own "a town's internal shortcut has no loot, no
     *  mobs" use case needs (see {@link WyrldLifecycle}'s own doc, point 1: a stake-placed pair
     *  "might always be no loot, no mobs, public"). Safe to call on every server boot. Also tops up
     *  {@link #SETTLEMENT_TUNNEL_REQUIRED_TAGS} onto an already-existing recipe whose own tags are
     *  still empty -- same "top up, never overwrite something already customized" shape {@link
     *  #ensureRecipeExists} already uses for its loot/enemy pools, since no real way to customize a
     *  Tunnel recipe's own tags exists yet. */
    public static void ensureTunnelRecipeExists(String name, int roomCount) {
        Optional<WyrldRecipe> existing = WyrldRecipeStorage.get().load(name);
        WyrldRecipe recipe = existing.orElseGet(() -> WyrldRecipe.empty(name, roomCount, roomCount).withTunnel(true));
        boolean changed = existing.isEmpty();
        if (recipe.tags().isEmpty()) {
            recipe = recipe.withTags(SETTLEMENT_TUNNEL_REQUIRED_TAGS);
            changed = true;
        }
        if (changed) {
            WyrldRecipeStorage.get().save(recipe);
        }
    }

    /** One real-world door to place as part of a Tunnel group -- see {@link #createTunnelDoorGroup}. */
    public record TunnelDoorSpec(ServerLevel level, BlockPos pos, Direction facing) {
    }

    /**
     * Places every real-world door of a Tunnel at once -- see {@code
     * generate.OneOffGenerator#generateTunnel}'s own doc for the full mechanic. {@code recipeName}
     * must already name (or be ensured via {@link #ensureRecipeExists}-style bootstrap) a {@code
     * WyrldRecipe} with {@code tunnel = true} and {@code minRooms == maxRooms} (the exact room
     * count between every door). {@code lifecycle} is the caller's own choice per this specific
     * group (see {@link WyrldLifecycle}'s own doc -- not a fixed property of the recipe). Nothing
     * is generated yet by this call -- the connecting Wyrld itself is built lazily, the first time
     * any door in the group is actually used (explicit user instruction, "whichever is easier/less
     * performance heavy on the server").
     *
     * <p>Widened from a fixed two-door pair to an arbitrary-length {@code doors} list, 2026-11-12,
     * per explicit user spec: "certain settlements could have multiple entrances to the same
     * underground sewer system... multiple entrances to, say, a mountain mineshaft themed tunnel."
     * Each spec's own {@code facing} orients that door's placeholder visual to face back toward
     * whatever direction makes sense for its own placement (e.g. outward from the room it sits in)
     * -- this call doesn't try to guess one from the other doors' positions. Requires at least 2
     * doors.
     */
    /** @return the new group's id (2026-11-30 -- previously void, so no caller could ever refer back to its sewer). */
    public static UUID createTunnelDoorGroup(List<TunnelDoorSpec> doors, String recipeName, WyrldLifecycle lifecycle) {
        if (doors.size() < 2) {
            throw new IllegalArgumentException("A Tunnel needs at least 2 real-world doors, got " + doors.size());
        }
        UUID groupId = UUID.randomUUID();
        List<GlobalPos> groupPositions = doors.stream()
                .map(spec -> GlobalPos.of(spec.level().dimension(), spec.pos()))
                .toList();

        for (int i = 0; i < doors.size(); i++) {
            TunnelDoorSpec spec = doors.get(i);
            spec.level().setBlock(spec.pos(), ModBlocks.TUNNEL_DOOR.get().defaultBlockState().setValue(TunnelDoorBlock.FACING, spec.facing()), 3);
            if (spec.level().getBlockEntity(spec.pos()) instanceof TunnelDoorBlockEntity door) {
                door.configure(groupId, i, groupPositions, recipeName, lifecycle);
            }
        }
        com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(doors.get(0).level().getServer())
                .recordTunnelGroup(new com.github.cerealklla.tinywyrlds.space.TunnelGroupInfo(groupId, recipeName, groupPositions));
        return groupId;
    }

    /** {@code true} if {@code dimension} is this mod's one shared Wyrld Space dimension -- for a
     *  caller (e.g. Lyfe's minimap) that needs to special-case behavior while a player is inside
     *  any Wyrld (Tunnel, tutorial dungeon, or otherwise), without needing to know this mod's raw
     *  dimension id itself. */
    public static boolean isWyrldSpace(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        return dimension.equals(com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension.KEY);
    }

    /** Which real saved piece (room/connector/entrance/Tunnel piece) {@code player} is currently
     *  standing inside, and that piece's own real-world AABB in Wyrld Space -- built for Lyfe's
     *  minimap (explicit user request, 2026-11-12: show only the current piece, switching as the
     *  player moves between them, instead of a normal scrolling-radius view). See {@code
     *  generate.OneOffGenerator#resolveCurrentPiece}'s own doc for exactly how this is resolved and
     *  when it returns empty (not inside any Wyrld at all, this Wyrld predates the feature, or the
     *  position isn't inside any single piece's own footprint).
     *  @return empty if {@code player} isn't currently inside a Wyrld at all. */
    public static Optional<com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator.CurrentPieceInfo> getCurrentPiece(ServerPlayer player) {
        Optional<UUID> wyrldId = player.getData(com.github.cerealklla.tinywyrlds.registration.ModAttachments.WYRLD_DATA).currentWyrldId();
        if (wyrldId.isEmpty()) {
            return Optional.empty();
        }
        return com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(player.level().getServer()).getInstance(wyrldId.get())
                .flatMap(instance -> com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator.resolveCurrentPiece(instance, player.blockPosition()));
    }

    /** The whole current Wyrld instance's own real-world bounds (every room/connector/entrance it
     *  contains, not just whichever single one {@code player} happens to be standing in) -- added
     *  2026-11-13, see {@code generate.OneOffGenerator#resolveCurrentInstanceBounds}'s own doc for
     *  why this is the one Lyfe's minimap actually wants, not {@link #getCurrentPiece}.
     *  @return empty if {@code player} isn't currently inside a Wyrld at all. */
    public static Optional<com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator.CurrentPieceInfo> getCurrentInstanceBounds(ServerPlayer player) {
        Optional<UUID> wyrldId = player.getData(com.github.cerealklla.tinywyrlds.registration.ModAttachments.WYRLD_DATA).currentWyrldId();
        if (wyrldId.isEmpty()) {
            return Optional.empty();
        }
        return com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(player.level().getServer()).getInstance(wyrldId.get())
                .map(com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator::resolveCurrentInstanceBounds);
    }

    // ---------------------------------------------------------------------------------------------
    // Sewer queries -- added 2026-11-30 for Myssions' sewer quests (explicit user request: town NPCs
    // "check if a dungeon got generated below the sewer and grant quests to do things in the
    // sewers"). A "sewer" is a Tunnel door group; see space.TunnelGroupInfo and instance.SewerLink.
    // ---------------------------------------------------------------------------------------------

    /** One sewer (Tunnel door group): its id, recipe, and where every real-world door is. */
    public record SewerInfo(UUID groupId, String recipeName, List<GlobalPos> doors) {
    }

    /** Where a quest can be pinned down inside one generated Wyrld instance of a sewer.
     *  @param floorDepth 0 = the sewer itself, 1+ = floors below a Dungeon Entrance.
     *  @param spots ENEMY marker positions stamped there (the dungeon's own mob spots), else its arrival spots.
     *  @param minCorner/@param maxCornerExclusive the instance's whole allocated footprint, full height.
     *  @param exitPortals every exit portal cell there (the ways back up). */
    public record SewerInstanceInfo(UUID instanceId, UUID sewerGroupId, int floorDepth, List<BlockPos> spots,
                                    BlockPos minCorner, BlockPos maxCornerExclusive, List<BlockPos> exitPortals) {
    }

    /** Every sewer this server knows about. Includes sewers placed before this registry existed once
     *  any of their doors' chunks has loaded. */
    public static List<SewerInfo> listSewers(net.minecraft.server.MinecraftServer server) {
        return com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(server).allTunnelGroups().stream()
                .map(g -> new SewerInfo(g.groupId(), g.recipeName(), g.doors()))
                .toList();
    }

    /** "The sewer has a way down": its layout has been generated (sewers are only built the first time
     *  someone uses a door) and that layout contains at least one linked Dungeon Entrance door. */
    public static boolean sewerHasWayDown(net.minecraft.server.MinecraftServer server, UUID sewerGroupId) {
        com.github.cerealklla.tinywyrlds.space.WyrldSpaceData data = com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(server);
        for (com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationRecord record
                : com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationStorage.get().listAll()) {
            if (record.groupId().equals(sewerGroupId)
                    && data.getInstance(record.wyrldInstanceId()).map(i -> i.sewer().dungeonEntranceCount() > 0).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    /** The sewer (and which floor of it) at {@code pos}, if {@code level} is Wyrld Space and that spot
     *  is inside a generated instance belonging to a sewer. Works for a dead mob's position as well as
     *  a player's. */
    public static Optional<SewerInstanceInfo> sewerInstanceAt(ServerLevel level, BlockPos pos) {
        if (!isWyrldSpace(level.dimension())) {
            return Optional.empty();
        }
        return com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(level.getServer()).instanceAt(pos.getX(), pos.getZ())
                .filter(instance -> instance.sewer().rootTunnelGroup().isPresent())
                .map(TinyWyrlds::toSewerInstanceInfo);
    }

    /** Every currently generated instance (the sewer itself and any live floors below it) of {@code
     *  sewerGroupId}. Floors are temporary -- rebuilt after they sit empty -- so this is "right now". */
    public static List<SewerInstanceInfo> liveSewerInstances(net.minecraft.server.MinecraftServer server, UUID sewerGroupId) {
        return com.github.cerealklla.tinywyrlds.space.WyrldSpaceData.get(server).allInstances().values().stream()
                .filter(instance -> instance.sewer().rootTunnelGroup().map(sewerGroupId::equals).orElse(false))
                .map(TinyWyrlds::toSewerInstanceInfo)
                .toList();
    }

    private static SewerInstanceInfo toSewerInstanceInfo(com.github.cerealklla.tinywyrlds.instance.WyrldInstanceRecord instance) {
        List<BlockPos> spots = !instance.sewer().enemySpots().isEmpty() ? instance.sewer().enemySpots() : instance.tunnelSpawns();
        com.github.cerealklla.tinywyrlds.space.FreeRect rect = instance.fullRect();
        return new SewerInstanceInfo(instance.id(), instance.sewer().rootTunnelGroup().orElseThrow(), instance.sewer().floorDepth(), spots,
                new BlockPos(rect.x1(), 0, rect.z1()), new BlockPos(rect.x2(), 2032, rect.z2()), instance.sewer().exitPortals());
    }
}
