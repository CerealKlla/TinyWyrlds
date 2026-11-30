package com.github.cerealklla.tinywyrlds.instance;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.registration.ModAttachments;
import com.github.cerealklla.tinywyrlds.space.FreeRect;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceAllocator;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceData;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationRecord;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationStorage;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/**
 * Orchestrates a Wyrld's whole lifecycle: reserve space ({@link #createWyrld}), teleport a player
 * in/out ({@link #enter}/{@link #leave}), and the periodic idle-staleness/deletion sweep ({@link
 * #tick}, driven by {@code WyrldLifecycleTicker}). No room/recipe content exists yet -- see {@link
 * WyrldInstanceRecord}'s own doc for what's intentionally not here.
 */
public final class WyrldManager {

    private WyrldManager() {
    }

    /** Baseline Y every Wyrld starts stamping from. The custom {@code wyrld_space} dimension_type
     *  runs {@code min_y=0}..{@code height=2032}, so this sits comfortably inside that with
     *  headroom on both sides for tall generated layouts. */
    public static final int BASELINE_Y = 512;

    /** No player present in an instance for this long (ticks) marks it STALE. */
    public static final int STALE_AFTER_TICKS = 20 * 60 * 5; // 5 minutes.
    /** STALE for this much longer (ticks) with still nobody entering gets it wiped and freed. */
    public static final int DELETE_AFTER_TICKS = 20 * 60 * 15; // 15 minutes.

    /** Fixed vertical range cleared on wipe, centered on {@link #BASELINE_Y} -- a placeholder until
     *  real room/recipe content exists and can report its own actual vertical extent to clear. */
    private static final int CLEAR_BELOW_BASELINE = 16;
    private static final int CLEAR_ABOVE_BASELINE = 256;

    public static WyrldInstanceRecord createWyrld(MinecraftServer server, int innerWidth, int innerLength) {
        return createWyrld(server, innerWidth, innerLength, WyrldLifecycle.INSTANCED);
    }

    /** {@code lifecycle} added 2026-11-11 for Tunnels -- see {@link WyrldLifecycle}'s own doc. A
     *  {@code PUBLIC} instance is otherwise created exactly the same way; the only difference is
     *  what {@link #tick} does with it afterward. */
    public static WyrldInstanceRecord createWyrld(MinecraftServer server, int innerWidth, int innerLength, WyrldLifecycle lifecycle) {
        WyrldSpaceData data = WyrldSpaceData.get(server);
        WyrldSpaceAllocator allocator = data.allocator();
        WyrldSpaceAllocator.Reservation reservation = allocator.allocate(innerWidth, innerLength)
                .orElseThrow(() -> new IllegalStateException("WyrldSpaceAllocator could not find room for a "
                        + innerWidth + "x" + innerLength + " Wyrld -- should not happen given the allocator's universe size."));
        data.commitAllocator(allocator);

        long gameTime = server.overworld().getGameTime();
        WyrldInstanceRecord instance = new WyrldInstanceRecord(UUID.randomUUID(), reservation.full(), reservation.inner(),
                BASELINE_Y, WyrldState.ACTIVE, gameTime, lifecycle, java.util.List.of(), java.util.List.of(), java.util.List.of(), SewerLink.NONE, false);
        data.putInstance(instance);
        TinyWyrldsMod.LOGGER.info("Created Wyrld {} ({}x{} inner, {}x{} padded, {})", instance.id(),
                innerWidth, innerLength, reservation.full().width(), reservation.full().length(), lifecycle);
        return instance;
    }

    /** Teleports {@code player} into {@code wyrldId}'s inner footprint (its generic center),
     *  recording where they came from so {@link #leave} can send them back. Reviving a STALE
     *  instance back to ACTIVE. */
    public static boolean enter(ServerPlayer player, UUID wyrldId) {
        return enterAt(player, wyrldId, null);
    }

    /** Same as {@link #enter}, but teleports to {@code exactPos} instead of the inner footprint's
     *  generic center when {@code exactPos} is non-null -- added 2026-10-14 for {@code
     *  generate.OneOffGenerator}'s real Spawn Location marker ("a 'spawn location' block ... for
     *  where the players will actually arrive"), so a generated dungeon's ENTRANCE piece lands the
     *  player exactly where its author placed that marker, not just somewhere in the middle of the
     *  whole reserved footprint. */
    public static boolean enterAt(ServerPlayer player, UUID wyrldId, BlockPos exactPos) {
        MinecraftServer server = player.level().getServer();
        Optional<WyrldInstanceRecord> maybeInstance = WyrldSpaceData.get(server).getInstance(wyrldId);
        if (maybeInstance.isEmpty()) {
            return false;
        }
        ServerLevel wyrldLevel = server.getLevel(WyrldSpaceDimension.KEY);
        if (wyrldLevel == null) {
            return false;
        }
        WyrldInstanceRecord instance = maybeInstance.get();

        GlobalPos from = GlobalPos.of(player.level().dimension(), player.blockPosition());
        PlayerWyrldData current = player.getData(ModAttachments.WYRLD_DATA);
        // Entering from inside Wyrld Space (another Wyrld, or the crafting area) nests: the current
        // level is pushed onto PlayerWyrldData#parents so leaving this one returns there still
        // tracked -- see its own doc. Re-entering the Wyrld you're already in changes nothing.
        boolean nested = player.level().dimension().equals(WyrldSpaceDimension.KEY);
        boolean sameWyrld = current.currentWyrldId().equals(Optional.of(wyrldId));
        player.setData(ModAttachments.WYRLD_DATA, sameWyrld ? current : current.enteringWyrld(wyrldId, from, nested));

        BlockPos spawnBlockPos;
        double x, y, z;
        if (exactPos != null) {
            spawnBlockPos = exactPos;
            x = exactPos.getX() + 0.5;
            y = exactPos.getY();
            z = exactPos.getZ() + 0.5;
        } else {
            FreeRect inner = instance.innerRect();
            spawnBlockPos = new BlockPos((int) Math.floor(inner.centerX()), instance.baselineY(), (int) Math.floor(inner.centerZ()));
            x = inner.centerX() + 0.5;
            y = instance.baselineY();
            z = inner.centerZ() + 0.5;
        }
        // Explicit user spec, 2026-10-15: "if a player dies [in a Wyrld] they should respawn at
        // the Spawn Point they were given when entering" -- remembered here (not cleared on leave,
        // see PlayerWyrldData's own doc), read back by WyrldRespawnListener.
        player.setData(ModAttachments.WYRLD_DATA, player.getData(ModAttachments.WYRLD_DATA).withWyrldSpawnPos(spawnBlockPos));
        player.teleportTo(wyrldLevel, x, y, z, Set.of(), player.getYRot(), player.getXRot(), true);

        reviveIfStale(server, instance);
        return true;
    }

    /** Shared by {@link #leave} and {@code wyrldprint.entrance.ExitPortalBlock}'s own {@code
     *  Portal#getPortalDestination} -- resolves where a leave should land (and clears the player's
     *  own Wyrld-tracking state) without actually performing the teleport, so the portal block can
     *  hand the resulting {@code TeleportTransition} back to vanilla's own portal-standing system
     *  instead of teleporting directly itself. @return {@code null} if {@code player} isn't
     *  currently tracked as being inside any Wyrld. */
    public static LeaveDestination resolveLeaveDestination(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        PlayerWyrldData current = player.getData(ModAttachments.WYRLD_DATA);
        if (current.returnPos().isEmpty()) {
            return null;
        }
        GlobalPos returnPos = current.returnPos().get();
        PlayerWyrldData next = current.leavingWyrld();
        // Going back up into an enclosing Wyrld that no longer exists (deleted by an admin
        // command, say) would land the player in empty void -- keep going out through that
        // level's own return point instead, until reaching one that still exists.
        WyrldSpaceData data = WyrldSpaceData.get(server);
        while (next.currentWyrldId().isPresent() && data.getInstance(next.currentWyrldId().get()).isEmpty()
                && next.returnPos().isPresent()) {
            returnPos = next.returnPos().get();
            next = next.leavingWyrld();
        }
        ServerLevel returnLevel = server.getLevel(returnPos.dimension());
        if (returnLevel == null) {
            return null;
        }
        player.setData(ModAttachments.WYRLD_DATA, next);
        return new LeaveDestination(returnLevel, returnPos.pos());
    }

    public record LeaveDestination(ServerLevel level, BlockPos pos) {
    }

    /** Same as {@link #resolveLeaveDestination}, but checks {@code wyrldId}'s own {@link
     *  WyrldInstanceRecord#exitBindings} for {@code exitPortalPos} first -- a Tunnel's exit portal
     *  is statically bound to its own real-world door at generation time (see {@code
     *  generate.OneOffGenerator#generateTunnel}), so it must always lead back there regardless of
     *  which of the Tunnel's two doors this particular player actually entered through. Explicit
     *  user spec: "the player could turn around mid way through the tunnel and come back out the
     *  same entrance they entered" -- entry-history tracking alone would get that wrong. Falls back
     *  to {@link #resolveLeaveDestination} unchanged for every other exit (not part of any bound
     *  pairing) -- that fallback is kept exactly as-is, explicit user instruction, for an admin
     *  teleported into the craft zone, a debug command, or anything else with no real-world door of
     *  its own to bind to. */
    public static LeaveDestination resolveExitDestination(ServerPlayer player, UUID wyrldId, BlockPos exitPortalPos) {
        MinecraftServer server = player.level().getServer();
        Optional<WyrldInstanceRecord> maybeInstance = WyrldSpaceData.get(server).getInstance(wyrldId);
        if (maybeInstance.isPresent()) {
            Optional<net.minecraft.core.GlobalPos> bound = maybeInstance.get().exitDestinationFor(exitPortalPos);
            if (bound.isPresent()) {
                net.minecraft.core.GlobalPos destination = bound.get();
                ServerLevel destLevel = server.getLevel(destination.dimension());
                if (destLevel != null) {
                    PlayerWyrldData current = player.getData(ModAttachments.WYRLD_DATA);
                    // A bound exit that lands outside Wyrld Space leaves every nested level at once;
                    // one that lands inside it is just going back up a level.
                    player.setData(ModAttachments.WYRLD_DATA, destination.dimension().equals(WyrldSpaceDimension.KEY)
                            ? current.leavingWyrld() : current.leavingAllWyrlds());
                    return new LeaveDestination(destLevel, destination.pos());
                }
            }
        }
        return resolveLeaveDestination(player);
    }

    /** Teleports {@code player} back to wherever they entered their current Wyrld from -- kept
     *  for {@code /tinywyrlds leave} and the (deliberately still-registered, just no longer
     *  auto-granted on entry) {@code wyrldprint.entrance.WyrldReturnItem}. The real player-facing
     *  exit mechanic is now {@code wyrldprint.entrance.ExitPortalBlock}, which uses {@link
     *  #resolveLeaveDestination} directly instead of this method. */
    public static boolean leave(ServerPlayer player) {
        LeaveDestination destination = resolveLeaveDestination(player);
        if (destination == null) {
            return false;
        }
        BlockPos pos = destination.pos();
        player.teleportTo(destination.level(), pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot(), true);
        return true;
    }

    private static void reviveIfStale(MinecraftServer server, WyrldInstanceRecord instance) {
        if (instance.state() != WyrldState.STALE) {
            return;
        }
        WyrldSpaceData.get(server).putInstance(instance.withState(WyrldState.ACTIVE, server.overworld().getGameTime()));
    }

    /** Periodic sweep -- see {@code WyrldLifecycleTicker}. Marks an idle ACTIVE instance STALE,
     *  and wipes+frees a STALE instance nobody's returned to within {@link #DELETE_AFTER_TICKS}. */
    public static void tick(MinecraftServer server) {
        WyrldSpaceData data = WyrldSpaceData.get(server);
        Set<UUID> occupiedWyrlds = occupiedWyrldIds(server);
        Set<UUID> referencedTunnelWyrlds = referencedTunnelWyrldIds();
        long now = server.overworld().getGameTime();

        for (WyrldInstanceRecord instance : data.allInstances().values()) {
            // Arenas' `resetonleave` (2026-11-30): gone the moment nobody is in it (or deeper), so the next
            // entrant gets a fresh floor -- ahead of every exemption below, PUBLIC included.
            if (instance.resetOnLeave() && !occupiedWyrlds.contains(instance.id())) {
                deleteWyrld(server, instance.id());
                continue;
            }
            // PUBLIC instances (Tunnels -- see WyrldLifecycle's own doc) are meant to just always
            // exist, the same way a real-world passage doesn't disappear when nobody's using it --
            // explicit user spec ("permanent"). Exempt from the whole idle sweep, not just given a
            // longer timer -- but ONLY as long as some real Tunnel door's own file still actually
            // references it (added 2026-11-12, closing the one real gap deleting that file by hand
            // couldn't on its own: nothing runs at the moment of a raw filesystem delete, so an
            // orphaned PUBLIC instance would otherwise sit allocated forever). The occupancy check
            // right below still protects it exactly like any other instance the instant this
            // exemption no longer applies -- a Tunnel that's still genuinely in use when its file
            // happens to get deleted is never touched while anyone's actually inside it, only once
            // it goes properly idle for the same 5+15 minutes every other instance already gets.
            if (instance.lifecycle() == WyrldLifecycle.PUBLIC && referencedTunnelWyrlds.contains(instance.id())) {
                continue;
            }
            if (occupiedWyrlds.contains(instance.id())) {
                if (instance.state() != WyrldState.ACTIVE || instance.lastActiveGameTime() != now) {
                    data.putInstance(instance.withState(WyrldState.ACTIVE, now));
                }
                continue;
            }
            long idleTicks = now - instance.lastActiveGameTime();
            if (instance.state() == WyrldState.ACTIVE && idleTicks >= STALE_AFTER_TICKS) {
                data.putInstance(instance.withState(WyrldState.STALE, now));
            } else if (instance.state() == WyrldState.STALE && idleTicks >= STALE_AFTER_TICKS + DELETE_AFTER_TICKS) {
                deleteWyrld(server, instance.id());
            }
        }
    }

    private static Set<UUID> occupiedWyrldIds(MinecraftServer server) {
        Set<UUID> result = new HashSet<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerWyrldData playerData = player.getData(ModAttachments.WYRLD_DATA);
            playerData.currentWyrldId().ifPresent(result::add);
            // Enclosing levels (PlayerWyrldData#parents) count as occupied too, so an outer floor
            // isn't wiped while someone is deeper in -- but only while the player is really still
            // in Wyrld Space, so a stack left behind by some unrelated teleport out can't pin
            // those instances forever.
            if (player.level().dimension().equals(WyrldSpaceDimension.KEY)) {
                result.addAll(playerData.allOccupiedWyrldIds());
            }
        }
        return result;
    }

    /** Every Wyrld a {@code TunnelGenerationRecord} file on disk still names -- see this method's
     *  one call site's own doc for why the PUBLIC exemption is conditioned on this. */
    private static Set<UUID> referencedTunnelWyrldIds() {
        Set<UUID> result = new HashSet<>();
        for (TunnelGenerationRecord record : TunnelGenerationStorage.get().listAll()) {
            result.add(record.wyrldInstanceId());
        }
        return result;
    }

    /** Wipes an instance's inner footprint to air, removes non-player entities inside it, and
     *  frees its reserved space back to the allocator. Does not evict a player still inside --
     *  callers (the stale sweep) only ever reach this once nobody's occupying the instance. */
    public static void deleteWyrld(MinecraftServer server, UUID wyrldId) {
        WyrldSpaceData data = WyrldSpaceData.get(server);
        Optional<WyrldInstanceRecord> maybeInstance = data.getInstance(wyrldId);
        if (maybeInstance.isEmpty()) {
            return;
        }
        WyrldInstanceRecord instance = maybeInstance.get();
        com.github.cerealklla.tinywyrlds.arena.ArenaData.get(server).removeForWyrld(wyrldId);
        // Drop any shared lower dungeon floor pointer ("floor:<group>", 2026-11-30) aimed here, so
        // swept floors don't leave stale entries piling up in the save.
        data.allTunnelAssignments().entrySet().stream()
                .filter(e -> e.getValue().equals(wyrldId) && e.getKey().startsWith("floor:"))
                .map(java.util.Map.Entry::getKey).toList()
                .forEach(data::removeTunnelAssignment);
        ServerLevel wyrldLevel = server.getLevel(WyrldSpaceDimension.KEY);
        if (wyrldLevel != null) {
            clearRect(wyrldLevel, instance.innerRect(), instance.baselineY());
        }
        WyrldSpaceAllocator allocator = data.allocator();
        allocator.release(instance.fullRect());
        data.commitAllocator(allocator);
        data.removeInstance(wyrldId);
        TinyWyrldsMod.LOGGER.info("Wiped and freed Wyrld {}", wyrldId);
    }

    private static void clearRect(ServerLevel level, FreeRect rect, int baselineY) {
        int minY = baselineY - CLEAR_BELOW_BASELINE;
        int maxY = baselineY + CLEAR_ABOVE_BASELINE;
        BlockPos.betweenClosed(rect.x1(), minY, rect.z1(), rect.x2() - 1, maxY, rect.z2() - 1)
                .forEach(pos -> {
                    if (!level.getBlockState(pos).isAir()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                });
        AABB bounds = new AABB(rect.x1(), minY, rect.z1(), rect.x2(), maxY, rect.z2());
        for (Entity entity : level.getEntitiesOfClass(Entity.class, bounds, e -> !(e instanceof ServerPlayer))) {
            entity.discard();
        }
    }
}
