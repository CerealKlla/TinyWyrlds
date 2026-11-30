package com.github.cerealklla.tinywyrlds.wyrldprint.entrance;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.instance.WyrldManager;
import com.github.cerealklla.tinywyrlds.registration.ModBlockEntities;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceData;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipe;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * The baked-in half of a {@link DungeonEntranceBlock}: the full {@link WyrldRecipe} of the floor
 * below (derived via {@link WyrldRecipe#forDungeonBelow} when the parent was generated -- room count
 * grown, tags progressed -- never looked up by name, so it survives any later recipe edit/delete).
 *
 * <p>Two kinds of door (user's pick, 2026-11-30, the per-recipe "mix"):
 * <ul>
 * <li><b>Private</b> ({@code groupId == null}) -- leads to its own lower floor. Remembers that
 * floor's instance + arrival spot and reuses it while it exists (so a party through the same door
 * lands together), otherwise generates a fresh layout via {@code OneOffGenerator#generateLowerFloor}.</li>
 * <li><b>Shared</b> -- one of several doors on the same floor that all lead into ONE next floor, each
 * to its own arrival room (positioned relative to each other like the doors are), built by {@code
 * OneOffGenerator#generateSharedLowerFloor}. Whichever door is used first generates it; the live
 * instance is found by group id in {@code WyrldSpaceData}'s assignment map ({@code "floor:<group>"}),
 * so every door of the group finds it without touching the others. {@code roleIndex} picks this
 * door's arrival room; each arrival room's exit portal leads back to its own door.</li>
 * </ul>
 * Lower floors are ordinary INSTANCED Wyrlds, idle-swept once nobody is in them or deeper (see {@code
 * instance.PlayerWyrldData#parents}); the next use simply generates a new one. Entering nests, so
 * coming back up returns the player to this floor still tracked as inside it.
 */
public class DungeonEntranceBlockEntity extends BlockEntity {

    private static final String SHARED_FLOOR_KEY_PREFIX = "floor:";

    private WyrldRecipe lowerLevelRecipe;
    // Private doors.
    private UUID lowerLevelWyrldId;
    private BlockPos lowerLevelSpawn;
    // Shared doors.
    private UUID groupId;
    private List<GlobalPos> groupLandings = List.of();
    private int roleIndex;

    public DungeonEntranceBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.DUNGEON_ENTRANCE.get(), pos, state);
    }

    public void configurePrivate(WyrldRecipe lowerLevelRecipe) {
        this.lowerLevelRecipe = lowerLevelRecipe;
        this.lowerLevelWyrldId = null;
        this.lowerLevelSpawn = null;
        this.groupId = null;
        this.groupLandings = List.of();
        this.roleIndex = 0;
        setChanged();
    }

    /** @param landings where each door of the group should land a player coming back up, in role
     *  order -- this door's own is {@code landings.get(roleIndex)}. */
    public void configureShared(WyrldRecipe lowerLevelRecipe, UUID groupId, List<GlobalPos> landings, int roleIndex) {
        configurePrivate(lowerLevelRecipe);
        this.groupId = groupId;
        this.groupLandings = List.copyOf(landings);
        this.roleIndex = roleIndex;
        setChanged();
    }

    public boolean isConfigured() {
        return lowerLevelRecipe != null;
    }

    public void enter(ServerPlayer player) {
        if (lowerLevelRecipe == null || level == null) {
            player.sendSystemMessage(Component.literal("This Dungeon Entrance doesn't lead anywhere yet."));
            return;
        }
        Optional<Destination> destination = resolveDestination(player.level().getServer());
        if (destination.isEmpty()) {
            player.sendSystemMessage(Component.literal("The way down is blocked."));
            return;
        }
        WyrldManager.enterAt(player, destination.get().wyrldId(), destination.get().spawn());
    }

    /** Where this door leads right now: the live lower floor if it still exists, otherwise a freshly
     *  generated one (private or shared -- see the class doc). Shared by {@link #enter} and the
     *  {@code /tinywyrlds dungeonentrance test} admin command, so both build floors identically.
     *  @return empty when no floor could be generated even after stepping tags back. */
    public Optional<Destination> resolveDestination(MinecraftServer server) {
        if (lowerLevelRecipe == null) {
            return Optional.empty();
        }
        return groupId != null ? resolveShared(server) : resolvePrivate(server);
    }

    /** @param wyrldId the lower floor; @param spawn this door's arrival spot in it; @param freshlyGenerated
     *  whether this call built it. */
    public record Destination(UUID wyrldId, BlockPos spawn, boolean freshlyGenerated) {
    }

    private Optional<Destination> resolvePrivate(MinecraftServer server) {
        if (lowerLevelWyrldId != null && WyrldSpaceData.get(server).getInstance(lowerLevelWyrldId).isPresent()) {
            return Optional.of(new Destination(lowerLevelWyrldId, lowerLevelSpawn, false));
        }
        OneOffGenerator.GenerateResult result = OneOffGenerator.generateLowerFloor(server, lowerLevelRecipe);
        if (result == null) {
            logBlocked();
            return Optional.empty();
        }
        lowerLevelWyrldId = result.instance().id();
        inheritRootSewer(server, lowerLevelWyrldId);
        lowerLevelSpawn = result.spawnPoints().get(0);
        setChanged();
        TinyWyrldsMod.LOGGER.info("DungeonEntranceBlockEntity at {}: generated private lower floor {} from '{}' (depth left {}).",
                worldPosition, lowerLevelWyrldId, lowerLevelRecipe.name(), lowerLevelRecipe.maxDungeonDepth());
        return Optional.of(new Destination(lowerLevelWyrldId, lowerLevelSpawn, true));
    }

    private Optional<Destination> resolveShared(MinecraftServer server) {
        WyrldSpaceData data = WyrldSpaceData.get(server);
        String key = SHARED_FLOOR_KEY_PREFIX + groupId;
        Optional<UUID> existing = data.getTunnelAssignment(key);
        if (existing.isPresent()) {
            Optional<BlockPos> spawn = data.getInstance(existing.get()).flatMap(instance -> instance.tunnelSpawn(roleIndex));
            if (spawn.isPresent()) {
                return Optional.of(new Destination(existing.get(), spawn.get(), false));
            }
            data.removeTunnelAssignment(key); // that floor was swept -- build a fresh one below.
        }
        OneOffGenerator.TunnelGenerateResult result = OneOffGenerator.generateSharedLowerFloor(server, lowerLevelRecipe, groupLandings);
        if (result == null || roleIndex >= result.spawns().size()) {
            logBlocked();
            return Optional.empty();
        }
        data.putTunnelAssignment(key, result.instance().id());
        inheritRootSewer(server, result.instance().id());
        TinyWyrldsMod.LOGGER.info("DungeonEntranceBlockEntity at {}: generated shared lower floor {} for {} door(s) from '{}' (depth left {}).",
                worldPosition, result.instance().id(), groupLandings.size(), lowerLevelRecipe.name(), lowerLevelRecipe.maxDungeonDepth());
        return Optional.of(new Destination(result.instance().id(), result.spawns().get(roleIndex), true));
    }

    /** A new floor belongs to the same sewer as the Wyrld this door sits in (2026-11-30, for sewer
     *  quests) -- copies that instance's root Tunnel group onto the floor, if it has one. */
    private void inheritRootSewer(MinecraftServer server, UUID floorId) {
        WyrldSpaceData data = WyrldSpaceData.get(server);
        data.instanceAt(worldPosition.getX(), worldPosition.getZ())
                .filter(parent -> parent.sewer().rootTunnelGroup().isPresent())
                .ifPresent(parent -> data.getInstance(floorId).ifPresent(floor ->
                        data.putInstance(floor.withSewer(floor.sewer().withRootTunnelGroup(
                                parent.sewer().rootTunnelGroup().get(), parent.sewer().floorDepth() + 1)))));
    }

    private void logBlocked() {
        TinyWyrldsMod.LOGGER.warn("DungeonEntranceBlockEntity at {}: no lower floor could be generated from '{}' (tags {}), even after stepping "
                + "progressed tags back -- no saved ENTRANCE/CONNECTOR/ROOM WyrldPrints carry those tags.", worldPosition, lowerLevelRecipe.name(), lowerLevelRecipe.tags());
    }

    /** For the admin test command. */
    public String describe() {
        if (lowerLevelRecipe == null) {
            return "unlinked";
        }
        return (groupId == null ? "private" : "shared (door " + (roleIndex + 1) + " of " + groupLandings.size() + ")")
                + ", recipe '" + lowerLevelRecipe.name() + "', rooms " + lowerLevelRecipe.minRooms() + "-" + lowerLevelRecipe.maxRooms()
                + ", tags " + lowerLevelRecipe.tags() + ", hasMobs " + lowerLevelRecipe.hasMobs();
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        lowerLevelRecipe = input.read("LowerLevelRecipe", WyrldRecipe.CODEC).orElse(null);
        lowerLevelWyrldId = input.read("LowerLevelWyrldId", UUIDUtil.CODEC).orElse(null);
        lowerLevelSpawn = input.read("LowerLevelSpawn", BlockPos.CODEC).orElse(null);
        groupId = input.read("SharedFloorGroup", UUIDUtil.CODEC).orElse(null);
        groupLandings = input.read("SharedFloorLandings", GlobalPos.CODEC.listOf()).orElse(List.of());
        roleIndex = input.getIntOr("SharedFloorRole", 0);
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.storeNullable("LowerLevelRecipe", WyrldRecipe.CODEC, lowerLevelRecipe);
        output.storeNullable("LowerLevelWyrldId", UUIDUtil.CODEC, lowerLevelWyrldId);
        output.storeNullable("LowerLevelSpawn", BlockPos.CODEC, lowerLevelSpawn);
        output.storeNullable("SharedFloorGroup", UUIDUtil.CODEC, groupId);
        if (!groupLandings.isEmpty()) {
            output.store("SharedFloorLandings", GlobalPos.CODEC.listOf(), groupLandings);
        }
        output.putInt("SharedFloorRole", roleIndex);
    }
}
