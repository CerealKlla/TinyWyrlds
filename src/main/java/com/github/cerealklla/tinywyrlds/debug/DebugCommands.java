package com.github.cerealklla.tinywyrlds.debug;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;

import com.github.cerealklla.tinywyrlds.instance.WyrldInstanceRecord;
import com.github.cerealklla.tinywyrlds.instance.WyrldManager;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceData;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintArea;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintCapture;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintPlacement;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintStorage;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintType;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintValidator;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.WyrldEntranceEntity;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.OneOffGenerator;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationRecord;
import com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelGenerationStorage;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LootTier;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldEntityEntry;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldLootEntry;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipe;
import com.github.cerealklla.tinywyrlds.wyrldprint.recipe.WyrldRecipeStorage;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/**
 * DEBUG ONLY -- deliberately no permission gate, same precedent as every other sibling mod's own
 * {@code debug.DebugCommands}. No real player-facing content (room blueprints, WyrldRecipes,
 * quest/settlement-plot Entrances) exists yet, so these commands are the only way to exercise the
 * space-allocation/lifecycle slice at all right now.
 */
public final class DebugCommands {

    private DebugCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("tinywyrlds")
                .requires(source -> true)
                .then(Commands.literal("create")
                        .then(Commands.argument("width", IntegerArgumentType.integer(1))
                                .then(Commands.argument("length", IntegerArgumentType.integer(1))
                                        .executes(ctx -> createAndEnter(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "width"),
                                                IntegerArgumentType.getInteger(ctx, "length"))))))
                .then(Commands.literal("leave")
                        .executes(ctx -> leave(ctx.getSource())))
                .then(Commands.literal("toggle")
                        .then(Commands.argument("instanceId", StringArgumentType.string())
                                .then(Commands.argument("tag", StringArgumentType.string())
                                        .executes(ctx -> toggleState(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "instanceId"),
                                                StringArgumentType.getString(ctx, "tag"))))))
                .then(Commands.literal("craftzone")
                        .executes(ctx -> enterCraftZone(ctx.getSource())))
                .then(Commands.literal("wyrldprint")
                        .then(Commands.literal("save")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("type", StringArgumentType.word())
                                                .executes(ctx -> saveWyrldPrint(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "type"))))))
                        .then(Commands.literal("load")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> loadWyrldPrint(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name")))))
                        .then(Commands.literal("list")
                                .executes(ctx -> listWyrldPrints(ctx.getSource())))
                        .then(Commands.literal("clear")
                                .executes(ctx -> clearCraftZone(ctx.getSource())))
                        .then(Commands.literal("validateall")
                                .executes(ctx -> validateAllWyrldPrints(ctx.getSource()))))
                .then(Commands.literal("generate")
                        // 0 is a real, intentional value here now that an ENTRANCE doesn't count
                        // toward this target -- explicit user spec, 2026-10-14: "If I want the
                        // possibility of only an entrance I'll set it to 0."
                        .then(Commands.argument("minRooms", IntegerArgumentType.integer(0))
                                .then(Commands.argument("maxRooms", IntegerArgumentType.integer(0))
                                        .executes(ctx -> generateOneOff(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "minRooms"),
                                                IntegerArgumentType.getInteger(ctx, "maxRooms"))))))
                .then(Commands.literal("selectiontest")
                        .then(Commands.argument("trials", IntegerArgumentType.integer(1))
                                .then(Commands.argument("minRooms", IntegerArgumentType.integer(0))
                                        .then(Commands.argument("maxRooms", IntegerArgumentType.integer(0))
                                                .executes(ctx -> selectionTest(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "trials"),
                                                        IntegerArgumentType.getInteger(ctx, "minRooms"),
                                                        IntegerArgumentType.getInteger(ctx, "maxRooms")))))))
                .then(Commands.literal("regenerate")
                        .then(Commands.argument("id", StringArgumentType.greedyString())
                                .executes(ctx -> regenerateDungeon(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "id")))))
                // 2026-11-30: builds (or finds) the floor below a Dungeon Entrance door without needing a
                // player to walk through it -- run via "execute in tinywyrlds:wyrld_space run ..." from RCON.
                .then(Commands.literal("dungeonentrance")
                        .then(Commands.literal("test")
                                .then(Commands.argument("pos", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                        .executes(ctx -> testDungeonEntrance(ctx.getSource(),
                                                net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(ctx, "pos"))))))
                // Arenas (2026-11-30, design-document.md "Arenas"): edit an ARENA WyrldPrint's rule list and
                // per-group settings; saved straight onto the print. `live` shows running arenas.
                .then(Commands.literal("arena")
                        .then(Commands.literal("rule")
                                .then(Commands.literal("add")
                                        .then(Commands.argument("print", StringArgumentType.string())
                                                .then(Commands.argument("id", StringArgumentType.word())
                                                        .then(Commands.argument("rule", StringArgumentType.greedyString())
                                                                .executes(ctx -> arenaAddRule(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "print"),
                                                                        StringArgumentType.getString(ctx, "id"),
                                                                        StringArgumentType.getString(ctx, "rule")))))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("print", StringArgumentType.string())
                                                .then(Commands.argument("id", StringArgumentType.word())
                                                        .executes(ctx -> arenaRemoveRule(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "print"),
                                                                StringArgumentType.getString(ctx, "id")))))))
                        .then(Commands.literal("rules")
                                .then(Commands.argument("print", StringArgumentType.string())
                                        .executes(ctx -> arenaListRules(ctx.getSource(), StringArgumentType.getString(ctx, "print")))))
                        .then(Commands.literal("mob")
                                .then(Commands.argument("print", StringArgumentType.string())
                                        .then(Commands.argument("group", StringArgumentType.word())
                                                .then(Commands.argument("entityType", StringArgumentType.string())
                                                        .executes(ctx -> arenaSetMob(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "print"),
                                                                StringArgumentType.getString(ctx, "group"),
                                                                StringArgumentType.getString(ctx, "entityType")))))))
                        .then(Commands.literal("boss")
                                .then(Commands.argument("print", StringArgumentType.string())
                                        .then(Commands.argument("group", StringArgumentType.word())
                                                .then(Commands.argument("entityType", StringArgumentType.string())
                                                        .then(Commands.argument("health", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(1.0, 100000.0))
                                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                                        .executes(ctx -> arenaSetBoss(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "print"),
                                                                                StringArgumentType.getString(ctx, "group"),
                                                                                StringArgumentType.getString(ctx, "entityType"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "health"),
                                                                                StringArgumentType.getString(ctx, "name")))))))))
                        .then(Commands.literal("npc")
                                .then(Commands.argument("print", StringArgumentType.string())
                                        .then(Commands.argument("group", StringArgumentType.word())
                                                .then(Commands.argument("name", StringArgumentType.string())
                                                        .then(Commands.argument("personality", StringArgumentType.greedyString())
                                                                .executes(ctx -> arenaSetNpc(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "print"),
                                                                        StringArgumentType.getString(ctx, "group"),
                                                                        StringArgumentType.getString(ctx, "name"),
                                                                        StringArgumentType.getString(ctx, "personality"))))))))
                        .then(Commands.literal("live")
                                .executes(ctx -> arenaLive(ctx.getSource()))))
                .then(Commands.literal("recipe")
                        .then(Commands.literal("create")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("minRooms", IntegerArgumentType.integer(0))
                                                .then(Commands.argument("maxRooms", IntegerArgumentType.integer(0))
                                                        .executes(ctx -> createRecipe(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "name"),
                                                                IntegerArgumentType.getInteger(ctx, "minRooms"),
                                                                IntegerArgumentType.getInteger(ctx, "maxRooms")))))))
                        .then(Commands.literal("addloot")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("tier", StringArgumentType.word())
                                                .then(Commands.argument("item", StringArgumentType.string())
                                                        .then(Commands.argument("weight", IntegerArgumentType.integer(1))
                                                                .executes(ctx -> addRecipeLoot(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "name"),
                                                                        StringArgumentType.getString(ctx, "tier"),
                                                                        StringArgumentType.getString(ctx, "item"),
                                                                        IntegerArgumentType.getInteger(ctx, "weight"))))))))
                        .then(Commands.literal("addenemy")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("entityType", StringArgumentType.string())
                                                .then(Commands.argument("weight", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> addRecipeEntity(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "name"),
                                                                StringArgumentType.getString(ctx, "entityType"),
                                                                IntegerArgumentType.getInteger(ctx, "weight"), false))))))
                        .then(Commands.literal("addfriendly")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("entityType", StringArgumentType.string())
                                                .then(Commands.argument("weight", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> addRecipeEntity(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "name"),
                                                                StringArgumentType.getString(ctx, "entityType"),
                                                                IntegerArgumentType.getInteger(ctx, "weight"), true))))))
                        .then(Commands.literal("setquest")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("questId", StringArgumentType.greedyString())
                                                .executes(ctx -> setRecipeQuest(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "questId"))))))
                        .then(Commands.literal("setentrance")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("entranceName", StringArgumentType.greedyString())
                                                .executes(ctx -> setRecipeEntrance(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "entranceName"))))))
                        .then(Commands.literal("sethasmobs")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("hasMobs", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                .executes(ctx -> setRecipeHasMobs(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "hasMobs"))))))
                        .then(Commands.literal("addprogression")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("tags", StringArgumentType.greedyString())
                                                .executes(ctx -> addRecipeProgression(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "tags"))))))
                        .then(Commands.literal("clearprogressions")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(ctx -> clearRecipeProgressions(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name")))))
                        .then(Commands.literal("setdepthpercent")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("percent", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0.0, 100.0))
                                                .executes(ctx -> setRecipeDepthPercent(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "percent"))))))
                        .then(Commands.literal("setarena")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("chance", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0.0, 1.0))
                                                .executes(ctx -> setRecipeArena(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "chance"), ""))
                                                .then(Commands.argument("tags", StringArgumentType.greedyString())
                                                        .executes(ctx -> setRecipeArena(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "name"),
                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "chance"),
                                                                StringArgumentType.getString(ctx, "tags")))))))
                        .then(Commands.literal("setsharedchance")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("chance", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0.0, 1.0))
                                                .executes(ctx -> setRecipeSharedChance(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "chance"))))))
                        .then(Commands.literal("setmaxdepth")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("depth", IntegerArgumentType.integer(0))
                                                .executes(ctx -> setRecipeMaxDungeonDepth(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        IntegerArgumentType.getInteger(ctx, "depth"))))))
                        .then(Commands.literal("addtag")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("tag", StringArgumentType.greedyString())
                                                .executes(ctx -> addRecipeTag(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "tag"))))))
                        .then(Commands.literal("removetag")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("tag", StringArgumentType.greedyString())
                                                .executes(ctx -> removeRecipeTag(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "tag"))))))
                        .then(Commands.literal("list")
                                .executes(ctx -> listRecipes(ctx.getSource()))))
                .then(Commands.literal("generaterecipe")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> generateFromRecipe(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("entrance")
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("recipeName", StringArgumentType.word())
                                        .executes(ctx -> spawnEntranceHere(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "recipeName")))))
                        .then(Commands.literal("enter")
                                .executes(ctx -> enterNearestEntrance(ctx.getSource()))))
                .then(Commands.literal("tunnel")
                        .then(Commands.literal("clear")
                                .executes(ctx -> clearAllTunnelGenerations(ctx.getSource())))
                        // 2026-11-30: the sewer registry (for Myssions' sewer quests) at a glance.
                        .then(Commands.literal("sewers")
                                .executes(ctx -> listSewers(ctx.getSource())))
                        // Dev-only end-to-end check for the shape-preserving Tunnel planner (2026-11-30):
                        // generates + stamps a real Tunnel for the given door positions ("x,z;x,z;..." or
                        // "x,y,z;..."), then reports the stamped result -- see testGenerateTunnel.
                        .then(Commands.literal("testgen")
                                .then(Commands.argument("doors", StringArgumentType.greedyString())
                                        .executes(ctx -> testGenerateTunnel(ctx.getSource(), StringArgumentType.getString(ctx, "doors")))))));
    }

    private static int saveWyrldPrint(CommandSourceStack source, String name, String typeArg) {
        ServerLevel level = source.getServer().getLevel(com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension.KEY);
        if (level == null) {
            source.sendFailure(Component.literal("Wyrld Space isn't loaded."));
            return 0;
        }
        WyrldPrintType type;
        try {
            type = WyrldPrintType.valueOf(typeArg.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("Type must be 'room', 'connector', 'entrance', 'tutorial', or 'arena'."));
            return 0;
        }
        String author = source.getEntity() instanceof ServerPlayer player ? player.getName().getString() : "Generator";
        WyrldPrintCapture.CaptureResult result = WyrldPrintCapture.capture(level, name, author, type);
        if (result.error().isPresent()) {
            source.sendFailure(Component.literal(result.error().get()));
            return 0;
        }
        WyrldPrintStorage.get().save(result.record().get());
        source.sendSuccess(() -> Component.literal("Saved " + type.name() + " WyrldPrint '" + name + "' ("
                + result.record().get().cells().size() + " cells, " + result.record().get().points().size() + " connector points)."), false);
        return 1;
    }

    private static int loadWyrldPrint(CommandSourceStack source, String name) {
        ServerLevel level = source.getServer().getLevel(com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension.KEY);
        if (level == null) {
            source.sendFailure(Component.literal("Wyrld Space isn't loaded."));
            return 0;
        }
        var found = WyrldPrintStorage.get().load(name);
        if (found.isEmpty()) {
            source.sendFailure(Component.literal("No WyrldPrint named '" + name + "'."));
            return 0;
        }
        WyrldPrintPlacement.loadIntoCraftingZone(level, found.get());
        source.sendSuccess(() -> Component.literal("Loaded '" + name + "' into the crafting zone."), false);
        return 1;
    }

    private static int clearCraftZone(CommandSourceStack source) {
        ServerLevel level = source.getServer().getLevel(com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension.KEY);
        if (level == null) {
            source.sendFailure(Component.literal("Wyrld Space isn't loaded."));
            return 0;
        }
        WyrldPrintPlacement.clearCraftingZone(level);
        source.sendSuccess(() -> Component.literal("Cleared the crafting zone."), false);
        return 1;
    }

    private static int validateAllWyrldPrints(CommandSourceStack source) {
        int broken = 0;
        for (WyrldPrintRecord record : WyrldPrintStorage.get().listAll()) {
            WyrldPrintValidator.Result result = WyrldPrintValidator.checkConnectivity(record);
            if (!result.connected()) {
                broken++;
            }
            String line = (result.connected() ? "OK   " : "FAIL ") + record.name() + " (" + record.type() + "): " + result.message();
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(line);
        }
        int finalBroken = broken;
        source.sendSuccess(() -> Component.literal("Validated all WyrldPrints -- " + finalBroken + " broken (see server log for the full per-piece report)."), false);
        return broken;
    }

    private static int listWyrldPrints(CommandSourceStack source) {
        var names = WyrldPrintStorage.get().listNames();
        source.sendSuccess(() -> Component.literal(names.isEmpty() ? "No WyrldPrints saved yet." : String.join(", ", names)), false);
        return names.size();
    }

    private static int generateOneOff(CommandSourceStack source, int minRooms, int maxRooms) {
        OneOffGenerator.GenerateResult result = OneOffGenerator.generate(source.getServer(), minRooms, maxRooms);
        if (result == null) {
            source.sendFailure(Component.literal("Not enough saved WyrldPrints to generate a dungeon -- need at least 1 room or entrance."));
            return 0;
        }
        WyrldInstanceRecord instance = result.instance();
        if (source.getEntity() instanceof ServerPlayer player) {
            // Multiple spawn points are meant for a whole party arriving together (explicit user
            // spec, 2026-10-14) -- this single-player debug command just uses the first one; a
            // real party-aware entry point (assigning each player their own marker) is future work.
            if (!result.spawnPoints().isEmpty()) {
                WyrldManager.enterAt(player, instance.id(), result.spawnPoints().get(0));
            } else {
                WyrldManager.enter(player, instance.id());
            }
            source.sendSuccess(() -> Component.literal("Generated and entered a one-off Wyrld " + instance.id()
                    + " -- layout saved as " + result.dungeonId() + " (regenerate with /tinywyrlds regenerate "
                    + result.dungeonId() + ")"), false);
        } else {
            source.sendSuccess(() -> Component.literal("Generated a one-off Wyrld " + instance.id()
                    + " (no player to enter -- run from RCON/console) -- layout saved as " + result.dungeonId()), false);
        }
        return 1;
    }

    /** Explicit user spec, 2026-10-14: "add a command to regenerate <ID>" -- re-stamps a
     *  previously saved layout ({@code generate}'s own "GeneratedDungeon" save) into a fresh Wyrld
     *  instance, same pieces/rotations/door-sealing, verbatim. */
    private static int regenerateDungeon(CommandSourceStack source, String idArg) {
        java.util.UUID id;
        try {
            id = java.util.UUID.fromString(idArg);
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("'" + idArg + "' isn't a valid dungeon id."));
            return 0;
        }
        OneOffGenerator.GenerateResult result;
        try {
            result = OneOffGenerator.regenerate(source.getServer(), id);
        } catch (IllegalStateException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        if (result == null) {
            source.sendFailure(Component.literal("No saved dungeon with id " + id + "."));
            return 0;
        }
        WyrldInstanceRecord instance = result.instance();
        if (source.getEntity() instanceof ServerPlayer player) {
            if (!result.spawnPoints().isEmpty()) {
                WyrldManager.enterAt(player, instance.id(), result.spawnPoints().get(0));
            } else {
                WyrldManager.enter(player, instance.id());
            }
            source.sendSuccess(() -> Component.literal("Regenerated dungeon " + id + " as Wyrld " + instance.id()), false);
        } else {
            source.sendSuccess(() -> Component.literal("Regenerated dungeon " + id + " as Wyrld " + instance.id()
                    + " (no player to enter -- run from RCON/console)."), false);
        }
        return 1;
    }

    private static int enterCraftZone(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only a player can run this."));
            return 0;
        }
        boolean entered = WyrldPrintArea.teleportPlayerIn(player);
        source.sendSuccess(() -> Component.literal(entered
                ? "Sent to the WyrldPrint crafting area."
                : "Could not enter the WyrldPrint crafting area."), false);
        return entered ? 1 : 0;
    }

    private static int createAndEnter(CommandSourceStack source, int width, int length) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only a player can run this."));
            return 0;
        }
        WyrldInstanceRecord instance = WyrldManager.createWyrld(source.getServer(), width, length);
        WyrldManager.enter(player, instance.id());
        source.sendSuccess(() -> Component.literal("Created and entered Wyrld " + instance.id()), false);
        return 1;
    }

    private static int leave(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only a player can run this."));
            return 0;
        }
        boolean left = WyrldManager.leave(player);
        source.sendSuccess(() -> Component.literal(left ? "Left the Wyrld." : "You're not inside a Wyrld."), false);
        return 1;
    }

    /** Debug-only: directly exercises {@code api.TinyWyrlds#toggleState} with no quest/mod-side
     *  chain involved -- added 2026-11-06 to isolate whether the tag-registry/lever-activation
     *  mechanism itself works, independent of whatever's calling into it. */
    private static int toggleState(CommandSourceStack source, String instanceId, String tag) {
        java.util.UUID id;
        try {
            id = java.util.UUID.fromString(instanceId);
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("'" + instanceId + "' isn't a valid instance UUID."));
            return 0;
        }
        boolean found = com.github.cerealklla.tinywyrlds.wyrldprint.interactive.TaggedInteractiveRegistry.find(id, tag).isPresent();
        com.github.cerealklla.tinywyrlds.api.TinyWyrlds.toggleState(id, tag);
        source.sendSuccess(() -> Component.literal(found
                ? "Found and toggled '" + tag + "' in instance " + id + "."
                : "Nothing registered under tag '" + tag + "' in instance " + id + " -- check it's really tagged, and that this is the right instance id."), false);
        return 1;
    }

    /** Debug-only: runs {@code OneOffGenerator}'s planning logic {@code trials} times with no real
     *  Wyrld creation (see {@code OneOffGenerator.planOnceForDebug}'s own doc) and tallies how many
     *  times each saved piece actually got placed -- added 2026-10-14 after a real report ("my room
     *  hasn't been selected once") to get hard counts instead of guessing from a handful of manual
     *  {@code generate} calls. Full per-piece counts go to the server log (can be long); chat gets
     *  a short summary. */
    private static int selectionTest(CommandSourceStack source, int trials, int minRooms, int maxRooms) {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        int emptyPlans = 0;
        for (int i = 0; i < trials; i++) {
            var names = OneOffGenerator.planOnceForDebug(minRooms, maxRooms);
            if (names.isEmpty()) {
                emptyPlans++;
                continue;
            }
            for (String name : names) {
                counts.merge(name, 1, Integer::sum);
            }
        }
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("selectiontest: {} trial(s), {} empty plan(s) (no ROOM WyrldPrints saved)", trials, emptyPlans);
        counts.forEach((name, count) -> com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info("selectiontest:   {} -> placed in {} trial(s)", name, count));
        int finalEmptyPlans = emptyPlans;
        source.sendSuccess(() -> Component.literal("Ran " + trials + " trial(s) (" + finalEmptyPlans
                + " empty) across " + counts.size() + " distinct piece(s) -- see server log for full per-piece counts."), false);
        return trials;
    }

    private static int createRecipe(CommandSourceStack source, String name, int minRooms, int maxRooms) {
        WyrldRecipeStorage.get().save(WyrldRecipe.empty(name, minRooms, maxRooms));
        source.sendSuccess(() -> Component.literal("Created WyrldRecipe '" + name + "' (" + minRooms + "-" + maxRooms + " rooms)."), false);
        return 1;
    }

    private static int addRecipeLoot(CommandSourceStack source, String name, String tierArg, String itemArg, int weight) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        LootTier tier;
        try {
            tier = LootTier.valueOf(tierArg.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("Tier must be 'common', 'rare', or 'epic'."));
            return 0;
        }
        Item item = BuiltInRegistries.ITEM.getOptional(Identifier.parse(itemArg)).orElse(null);
        if (item == null) {
            source.sendFailure(Component.literal("'" + itemArg + "' isn't a real item id."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withLootAdded(tier, new WyrldLootEntry(new ItemStack(item), weight)));
        source.sendSuccess(() -> Component.literal("Added " + itemArg + " (weight " + weight + ") to " + name + "'s " + tier.name() + " loot pool."), false);
        return 1;
    }

    private static int addRecipeEntity(CommandSourceStack source, String name, String entityArg, int weight, boolean friendly) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        Identifier entityId = Identifier.parse(entityArg);
        if (BuiltInRegistries.ENTITY_TYPE.getOptional(entityId).isEmpty()) {
            source.sendFailure(Component.literal("'" + entityArg + "' isn't a real entity type id."));
            return 0;
        }
        WyrldEntityEntry entry = new WyrldEntityEntry(entityId, weight);
        WyrldRecipeStorage.get().save(friendly ? recipe.withFriendlyAdded(entry) : recipe.withEnemyAdded(entry));
        source.sendSuccess(() -> Component.literal("Added " + entityArg + " (weight " + weight + ") to " + name
                + "'s " + (friendly ? "friendly" : "enemy") + " pool."), false);
        return 1;
    }

    private static int setRecipeQuest(CommandSourceStack source, String name, String questId) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withQuestId(questId));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s quest tie-in to '" + questId + "'."), false);
        return 1;
    }

    /** Pins {@code name}'s recipe to generate only from the saved ENTRANCE WyrldPrint called {@code entranceName} -- see {@code generate.OneOffGenerator#planPlacements}'s own doc for why this exists (a real bug: with more than one ENTRANCE ever saved, every recipe picked uniformly at random among all of them). Doesn't validate the name resolves to a real ENTRANCE here -- the generator itself logs a warning and falls back to random selection if it doesn't. */
    private static int setRecipeEntrance(CommandSourceStack source, String name, String entranceName) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withEntranceName(entranceName));
        source.sendSuccess(() -> Component.literal("Pinned " + name + "'s entrance to '" + entranceName + "'."), false);
        return 1;
    }

    // ---- Arenas (2026-11-30) ------------------------------------------------------------------------------

    private static java.util.Optional<com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord> arenaPrint(CommandSourceStack source, String name) {
        var record = com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintStorage.get().load(name);
        if (record.isEmpty()) {
            source.sendFailure(Component.literal("No WyrldPrint named '" + name + "'."));
            return java.util.Optional.empty();
        }
        if (record.get().type() != WyrldPrintType.ARENA) {
            source.sendFailure(Component.literal("'" + name + "' is a " + record.get().type().name().toLowerCase(java.util.Locale.ROOT)
                    + ", not an arena -- save it with type 'arena' first."));
            return java.util.Optional.empty();
        }
        return record;
    }

    private static void saveArena(com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord record,
                                  com.github.cerealklla.tinywyrlds.arena.ArenaSpec spec) {
        com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintStorage.get().save(record.withArena(spec));
    }

    private static int arenaAddRule(CommandSourceStack source, String print, String id, String text) {
        var record = arenaPrint(source, print);
        if (record.isEmpty()) {
            return 0;
        }
        com.github.cerealklla.tinywyrlds.arena.ArenaRule rule;
        try {
            rule = com.github.cerealklla.tinywyrlds.arena.ArenaRule.parse(id, text);
        } catch (com.github.cerealklla.tinywyrlds.arena.ArenaRule.ParseException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        saveArena(record.get(), record.get().arena().withRule(rule));
        source.sendSuccess(() -> Component.literal("Arena " + print + " -- " + rule.describe()), false);
        return 1;
    }

    private static int arenaRemoveRule(CommandSourceStack source, String print, String id) {
        var record = arenaPrint(source, print);
        if (record.isEmpty()) {
            return 0;
        }
        if (record.get().arena().rule(id).isEmpty()) {
            source.sendFailure(Component.literal("Arena " + print + " has no rule '" + id + "'."));
            return 0;
        }
        saveArena(record.get(), record.get().arena().withoutRule(id));
        source.sendSuccess(() -> Component.literal("Removed rule " + id + " from arena " + print + "."), false);
        return 1;
    }

    private static int arenaListRules(CommandSourceStack source, String print) {
        var record = arenaPrint(source, print);
        if (record.isEmpty()) {
            return 0;
        }
        var spec = record.get().arena();
        source.sendSuccess(() -> Component.literal("Arena " + print + ": " + spec.rules().size() + " rule(s)"), false);
        spec.rules().forEach(r -> source.sendSuccess(() -> Component.literal("  " + r.describe()), false));
        spec.groupMobs().forEach((g, t) -> source.sendSuccess(() -> Component.literal("  group " + g + " spawns " + t), false));
        spec.bosses().forEach((g, b) -> source.sendSuccess(() -> Component.literal("  group " + g + " boss: " + b.name() + " (" + b.entityType() + ", " + b.health() + " hp)"), false));
        spec.npcs().forEach((g, n) -> source.sendSuccess(() -> Component.literal("  group " + g + " npc: " + n.name()), false));
        return spec.rules().size();
    }

    private static java.util.Optional<net.minecraft.resources.Identifier> entityTypeId(CommandSourceStack source, String text) {
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(text.contains(":") ? text : "minecraft:" + text);
        if (id == null || net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(id).isEmpty()) {
            source.sendFailure(Component.literal("Unknown entity type '" + text + "'."));
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(id);
    }

    private static int arenaSetMob(CommandSourceStack source, String print, String group, String entityType) {
        var record = arenaPrint(source, print);
        var type = record.isPresent() ? entityTypeId(source, entityType) : java.util.Optional.<net.minecraft.resources.Identifier>empty();
        if (record.isEmpty() || type.isEmpty()) {
            return 0;
        }
        saveArena(record.get(), record.get().arena().withGroupMob(group, type.get()));
        source.sendSuccess(() -> Component.literal("Arena " + print + ": group " + group + " spawns " + type.get() + "."), false);
        return 1;
    }

    private static int arenaSetBoss(CommandSourceStack source, String print, String group, String entityType, double health, String name) {
        var record = arenaPrint(source, print);
        var type = record.isPresent() ? entityTypeId(source, entityType) : java.util.Optional.<net.minecraft.resources.Identifier>empty();
        if (record.isEmpty() || type.isEmpty()) {
            return 0;
        }
        saveArena(record.get(), record.get().arena().withBoss(group, new com.github.cerealklla.tinywyrlds.arena.ArenaSpec.BossSpec(type.get(), health, name)));
        source.sendSuccess(() -> Component.literal("Arena " + print + ": group " + group + " is the boss " + name + " (" + type.get() + ", " + health + " hp)."), false);
        return 1;
    }

    private static int arenaSetNpc(CommandSourceStack source, String print, String group, String name, String personality) {
        var record = arenaPrint(source, print);
        if (record.isEmpty()) {
            return 0;
        }
        saveArena(record.get(), record.get().arena().withNpc(group, new com.github.cerealklla.tinywyrlds.arena.ArenaSpec.NpcSpec(name, personality)));
        source.sendSuccess(() -> Component.literal("Arena " + print + ": group " + group + " NPC is " + name + "."), false);
        return 1;
    }

    private static int arenaLive(CommandSourceStack source) {
        var arenas = com.github.cerealklla.tinywyrlds.arena.ArenaData.get(source.getServer()).all();
        if (arenas.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No generated arenas."), false);
            return 0;
        }
        for (var arena : arenas) {
            source.sendSuccess(() -> Component.literal(arena.printName + " in Wyrld " + arena.wyrldId + " at " + arena.min.toShortString()
                    + ": fired " + arena.firedAt.keySet() + ", spawned " + arena.spawned.keySet()), false);
        }
        return arenas.size();
    }

    /** MaxDungeonDepth (2026-11-30) -- how many levels of Dungeon Entrance may lead deeper from a
     *  dungeon generated by this recipe; 0 turns the Dungeon Entrance roll off. See {@code
     *  WyrldRecipe#forDungeonBelow} for what each lower level inherits. */
    private static int testDungeonEntrance(CommandSourceStack source, net.minecraft.core.BlockPos pos) {
        net.minecraft.server.level.ServerLevel level = source.getLevel();
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlock)) {
            source.sendFailure(Component.literal("No Dungeon Entrance door at " + pos.toShortString() + " in " + level.dimension().identifier() + "."));
            return 0;
        }
        net.minecraft.core.BlockPos lower = state.getValue(net.minecraft.world.level.block.DoorBlock.HALF)
                == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER ? pos : pos.below();
        if (!(level.getBlockEntity(lower) instanceof com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlockEntity door)) {
            source.sendFailure(Component.literal("That door has no block entity."));
            return 0;
        }
        String description = door.describe();
        var destination = door.resolveDestination(source.getServer());
        if (destination.isEmpty()) {
            source.sendFailure(Component.literal("Door: " + description + " -- the way down is blocked (see the log)."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Door: " + description + " -> "
                + (destination.get().freshlyGenerated() ? "generated" : "existing") + " floor " + destination.get().wyrldId()
                + ", arrival " + destination.get().spawn().toShortString()), false);
        return 1;
    }

    /** Tag progression (2026-11-30): "WellLit SemiDark Dark" (spaces, commas or "->" between tags) adds
     *  one ordered chain. Each floor down, every chain whose current tag the dungeon has steps forward
     *  one tag with a 50% chance. See wyrldprint.recipe.LowerFloorSettings. */
    private static int addRecipeProgression(CommandSourceStack source, String name, String tagsText) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        java.util.List<String> parsed = java.util.Arrays.stream(tagsText.split("\s*(->|,|\s)\s*"))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (parsed.size() < 2) {
            source.sendFailure(Component.literal("A progression needs at least two tags, e.g. \"WellLit SemiDark Dark\"."));
            return 0;
        }
        java.util.List<String> chain = parsed.stream()
                .map(t -> com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LowerFloorSettings.isNoTag(t)
                        ? com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LowerFloorSettings.NO_TAG : t)
                .toList();
        int noTagAt = chain.indexOf(com.github.cerealklla.tinywyrlds.wyrldprint.recipe.LowerFloorSettings.NO_TAG);
        if (noTagAt >= 0 && noTagAt != chain.size() - 1 || noTagAt == 0) {
            source.sendFailure(Component.literal("\"null\" (drop the tag) can only be the last step of a progression, e.g. \"CitySewer -> Tunnel -> null\"."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withLowerFloors(recipe.lowerFloors().withProgressionAdded(chain)));
        source.sendSuccess(() -> Component.literal("Added progression " + String.join(" -> ", chain) + " to " + name + "."), false);
        return 1;
    }

    private static int clearRecipeProgressions(CommandSourceStack source, String name) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withLowerFloors(recipe.lowerFloors().withoutProgressions()));
        source.sendSuccess(() -> Component.literal("Cleared every tag progression on " + name + "."), false);
        return 1;
    }

    /** Tunnel floor count (2026-11-30): floors below = this % of the generated Tunnel's longest dimension,
     *  rounded (default 2). 0 turns Dungeon Entrances off for this Tunnel. */
    private static int setRecipeDepthPercent(CommandSourceStack source, String name, double percent) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withLowerFloors(recipe.lowerFloors().withDepthPerBlock(percent / 100.0)));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s floor depth to " + percent + "% of its longest dimension"
                + (recipe.tunnel() ? "." : " -- note this only applies to Tunnel recipes; ordinary dungeons use setmaxdepth.")), false);
        return 1;
    }

    /** Arena placement (2026-11-30, design-document.md "Arenas"): chance (0-1) that a dungeon from this recipe
     *  includes an arena; optional tags an arena must carry. Lower floors inherit it. */
    private static int setRecipeArena(CommandSourceStack source, String name, double chance, String tagsText) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        java.util.List<String> tags = java.util.Arrays.stream(tagsText.split("[\s,]+")).filter(s -> !s.isBlank()).toList();
        WyrldRecipeStorage.get().save(recipe.withArena(new com.github.cerealklla.tinywyrlds.wyrldprint.recipe.ArenaSettings(chance, tags)));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s arena chance to " + chance
                + (tags.isEmpty() ? " (any arena)." : " (arenas tagged " + String.join(", ", tags) + ").")), false);
        return 1;
    }

    /** Shared-floor chance (2026-11-30): when a floor gets several Dungeon Entrances, the chance each
     *  door leads into the floor's one shared next floor instead of its own private branch. */
    private static int setRecipeSharedChance(CommandSourceStack source, String name, double chance) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withLowerFloors(recipe.lowerFloors().withSharedFloorChance(chance)));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s shared-floor chance to " + chance + "."), false);
        return 1;
    }

    /** hasMobs (2026-11-30) -- replaced the old HasMobs/MobFree Tags. When false, ENEMY markers spawn
     *  nothing even if the recipe has an enemy pool. */
    private static int setRecipeHasMobs(CommandSourceStack source, String name, boolean hasMobs) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withHasMobs(hasMobs));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s HasMobs to " + hasMobs
                + (hasMobs && recipe.enemyPool().isEmpty() ? " -- note it has no enemy pool yet, so nothing will spawn until one is added." : ".")), false);
        return 1;
    }

    private static int setRecipeMaxDungeonDepth(CommandSourceStack source, String name, int depth) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withMaxDungeonDepth(depth));
        source.sendSuccess(() -> Component.literal("Set " + name + "'s MaxDungeonDepth to " + depth
                + (depth > 0 ? " -- newly generated layouts may now include a Dungeon Entrance." : " -- no Dungeon Entrances will generate.")
                + (recipe.tunnel() ? " (Note: this is a Tunnel -- its floor count is derived from its size; use setdepthpercent.)" : "")), false);
        return 1;
    }

    /** The real integration point the Tag system's own spec asks for -- tags live on the recipe,
     *  same shape as {@code entranceName}/loot pools, not a one-off generate-command argument. */
    private static int addRecipeTag(CommandSourceStack source, String name, String tag) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withTagsAdded(tag));
        source.sendSuccess(() -> Component.literal("Added tag '" + tag + "' to " + name + "."), false);
        return 1;
    }

    private static int removeRecipeTag(CommandSourceStack source, String name, String tag) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        WyrldRecipeStorage.get().save(recipe.withTagRemoved(tag));
        source.sendSuccess(() -> Component.literal("Removed tag '" + tag + "' from " + name + "."), false);
        return 1;
    }

    private static int listRecipes(CommandSourceStack source) {
        var names = WyrldRecipeStorage.get().listNames();
        source.sendSuccess(() -> Component.literal(names.isEmpty() ? "No WyrldRecipes saved yet." : String.join(", ", names)), false);
        return names.size();
    }

    private static int generateFromRecipe(CommandSourceStack source, String name) {
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(name).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("No WyrldRecipe named '" + name + "'."));
            return 0;
        }
        OneOffGenerator.GenerateResult result = OneOffGenerator.generate(source.getServer(), recipe);
        if (result == null) {
            source.sendFailure(Component.literal("Not enough saved WyrldPrints to generate a dungeon -- need at least 1 room or entrance."));
            return 0;
        }
        WyrldInstanceRecord instance = result.instance();
        if (source.getEntity() instanceof ServerPlayer player) {
            if (!result.spawnPoints().isEmpty()) {
                WyrldManager.enterAt(player, instance.id(), result.spawnPoints().get(0));
            } else {
                WyrldManager.enter(player, instance.id());
            }
            source.sendSuccess(() -> Component.literal("Generated and entered a one-off Wyrld " + instance.id()
                    + " from recipe '" + name + "' -- layout saved as " + result.dungeonId()
                    + " (regenerate with /tinywyrlds regenerate " + result.dungeonId() + ")"), false);
        } else {
            source.sendSuccess(() -> Component.literal("Generated a one-off Wyrld " + instance.id()
                    + " from recipe '" + name + "' (no player to enter -- run from RCON/console)."), false);
        }
        return 1;
    }

    /** Wipes every already-remembered Tunnel generation (both automatic natural-village and
     *  Mayor-placed Tunnel Stakes alike -- {@code WyrldSpaceData#tunnelAssignments} doesn't
     *  distinguish between them) and properly frees each one's reserved space, so the next
     *  door-touch on every pair regenerates fresh instead of resuming the stale instance. Explicit
     *  user request, 2026-11-11, right after changing which tags a Tunnel recipe requires: "please
     *  delete all the already generated settlement tunnel prynts, i'll go touch the doors to
     *  generate new ones now." Does not touch the saved WyrldPrint templates themselves or either
     *  door's own pairing/recipe -- only the cached generation result. */
    /** Updated 2026-11-12 so it stays meaningful now that a fresh Tunnel generation is tracked by
     *  its own real file ({@code TunnelGenerationStorage}, explicit user spec: "each tunnel [should
     *  get] its own file in generateddungeons... so we don't have one-off commands to do things")
     *  rather than {@code WyrldSpaceData#tunnelAssignments} -- still clears any not-yet-migrated
     *  legacy assignment too, so a Tunnel generated before this file existed is covered either way.
     *  Deleting a Tunnel's own file by hand works for triggering a fresh regeneration on next door
     *  touch, but (unlike this command) can't free the old Wyrld's space, since nothing runs at the
     *  moment of a raw filesystem delete -- this command is the one place that still matters for an
     *  admin who actually wants that space reclaimed, not just a fresh layout. */
    /** Generates and stamps a real Tunnel for {@code spec}'s door positions (overworld, no real doors
     *  placed), then checks what actually landed in Wyrld Space: every door's spawn is standing room
     *  (air at feet and head, something solid below), every door got its own exit portal cells, and
     *  the spawns' shape error against the real door layout via {@link
     *  com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelShapeMetric} -- the same metric the
     *  offline accuracy harness uses, measured on the stamped block positions this time. */
    private static int testGenerateTunnel(CommandSourceStack source, String spec) {
        java.util.List<net.minecraft.core.GlobalPos> dests = new java.util.ArrayList<>();
        java.util.List<double[]> realXZ = new java.util.ArrayList<>();
        try {
            for (String door : spec.trim().split(";")) {
                String[] c = door.trim().split(",");
                int x = Integer.parseInt(c[0].trim());
                int y = c.length >= 3 ? Integer.parseInt(c[1].trim()) : 64;
                int z = Integer.parseInt(c[c.length >= 3 ? 2 : 1].trim());
                dests.add(net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD, new net.minecraft.core.BlockPos(x, y, z)));
                realXZ.add(new double[]{x, z});
            }
        } catch (RuntimeException e) {
            source.sendFailure(Component.literal("Doors must look like 'x,z;x,z;...' or 'x,y,z;...'"));
            return 0;
        }
        if (dests.size() < 2) {
            source.sendFailure(Component.literal("A Tunnel needs at least 2 doors."));
            return 0;
        }
        String recipeName = "TunnelTestGen";
        com.github.cerealklla.tinywyrlds.api.TinyWyrlds.ensureTunnelRecipeExists(recipeName, 1);
        WyrldRecipe recipe = WyrldRecipeStorage.get().load(recipeName).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("Couldn't create the test Tunnel recipe."));
            return 0;
        }
        long started = System.nanoTime();
        OneOffGenerator.TunnelGenerateResult result = OneOffGenerator.generateTunnel(source.getServer(), recipe, dests,
                com.github.cerealklla.tinywyrlds.instance.WyrldLifecycle.INSTANCED);
        long millis = (System.nanoTime() - started) / 1_000_000;
        if (result == null) {
            source.sendFailure(Component.literal("Tunnel generation failed (see log)."));
            return 0;
        }
        ServerLevel wyrld = source.getServer().getLevel(com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension.KEY);
        int standable = 0;
        java.util.List<double[]> generatedXZ = new java.util.ArrayList<>();
        for (net.minecraft.core.BlockPos spawn : result.spawns()) {
            generatedXZ.add(new double[]{spawn.getX(), spawn.getZ()});
            if (wyrld != null && wyrld.getBlockState(spawn).isAir() && wyrld.getBlockState(spawn.above()).isAir()
                    && !wyrld.getBlockState(spawn.below()).isAir()) {
                standable++;
            }
        }
        StringBuilder portals = new StringBuilder();
        for (net.minecraft.core.GlobalPos dest : dests) {
            long cells = result.instance().exitBindings().stream().filter(b -> b.destination().equals(dest)).count();
            portals.append(portals.length() == 0 ? "" : ",").append(cells);
        }
        double[] metric = com.github.cerealklla.tinywyrlds.wyrldprint.generate.TunnelShapeMetric.evaluate(realXZ, generatedXZ);
        String message = String.format(
                "Tunnel testgen: %d doors in %d ms -- worst door pair %.1f%% off (limit 5%%), scale %.2f (area %.2fx, limit 2x), standable spawns %d/%d, exit portal cells per door [%s], wyrld %s, first spawn %s",
                dests.size(), millis, 100 * metric[0], metric[1], metric[1] * metric[1], standable, dests.size(), portals,
                result.instance().id(), result.spawns().get(0).toShortString());
        source.sendSuccess(() -> Component.literal(message), false);
        com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.info(message);
        return 1;
    }

    private static int listSewers(CommandSourceStack source) {
        var server = source.getServer();
        var sewers = com.github.cerealklla.tinywyrlds.api.TinyWyrlds.listSewers(server);
        if (sewers.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No sewers registered yet (they register when created or when a door's chunk loads)."), false);
            return 0;
        }
        for (var sewer : sewers) {
            var live = com.github.cerealklla.tinywyrlds.api.TinyWyrlds.liveSewerInstances(server, sewer.groupId());
            boolean wayDown = com.github.cerealklla.tinywyrlds.api.TinyWyrlds.sewerHasWayDown(server, sewer.groupId());
            String floors = live.stream().map(i -> "depth " + i.floorDepth() + " (" + i.spots().size() + " spots)").toList().toString();
            source.sendSuccess(() -> Component.literal(sewer.recipeName() + " [" + sewer.groupId() + "]: " + sewer.doors().size()
                    + " doors, first at " + sewer.doors().get(0).pos().toShortString() + ", way down: " + wayDown + ", live: " + floors), false);
        }
        return sewers.size();
    }

    private static int clearAllTunnelGenerations(CommandSourceStack source) {
        WyrldSpaceData data = WyrldSpaceData.get(source.getServer());
        var legacyAssignments = data.allTunnelAssignments();
        for (var entry : legacyAssignments.entrySet()) {
            WyrldManager.deleteWyrld(source.getServer(), entry.getValue());
            data.removeTunnelAssignment(entry.getKey());
        }
        var fileRecords = TunnelGenerationStorage.get().listAll();
        for (TunnelGenerationRecord record : fileRecords) {
            WyrldManager.deleteWyrld(source.getServer(), record.wyrldInstanceId());
            TunnelGenerationStorage.get().delete(record.groupId(), record.playerId());
        }
        int count = legacyAssignments.size() + fileRecords.size();
        source.sendSuccess(() -> Component.literal("Cleared " + count + " generated Tunnel instance(s) -- "
                + "the next door touch on each pair will regenerate fresh."), false);
        return count;
    }

    /** Debug equivalent of {@code api.TinyWyrlds#spawnEntrance} -- spawns one at the command
     *  source's own position (RCON/console use {@code execute at ... run tinywyrlds entrance
     *  spawn ...} to choose a position), owned by the invoking player (or unowned/visible-to-all
     *  if run from console, since there's no player to own it). */
    private static int spawnEntranceHere(CommandSourceStack source, String recipeName) {
        if (!(source.getLevel() instanceof ServerLevel level)) {
            source.sendFailure(Component.literal("No level to spawn into."));
            return 0;
        }
        java.util.UUID ownerId = source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
        java.util.UUID entranceId = java.util.UUID.randomUUID();
        net.minecraft.world.phys.Vec3 pos = source.getPosition();
        WyrldEntranceEntity.create(level, net.minecraft.core.BlockPos.containing(pos.x(), pos.y(), pos.z()), entranceId, recipeName, ownerId);
        source.sendSuccess(() -> Component.literal("Spawned a Wyrld Entrance (id " + entranceId + ") for recipe '" + recipeName + "'."), false);
        return 1;
    }

    /** Debug equivalent of right-clicking a {@code WyrldEntranceEntity} -- calls {@code #enter}
     *  directly on the nearest one this player can see, since RCON/console has no way to simulate a
     *  real client walking into it to exercise {@code WyrldEntranceProximityTicker} itself. */
    private static int enterNearestEntrance(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player) || !(source.getLevel() instanceof ServerLevel level)) {
            source.sendFailure(Component.literal("Only a player can run this."));
            return 0;
        }
        double radius = 64.0;
        AABB box = new AABB(player.getX() - radius, level.getMinY(), player.getZ() - radius,
                player.getX() + radius, level.getMaxY(), player.getZ() + radius);
        WyrldEntranceEntity nearest = level.getEntitiesOfClass(WyrldEntranceEntity.class, box, e -> e.broadcastToPlayer(player))
                .stream().min((a, b) -> Double.compare(a.distanceToSqr(player), b.distanceToSqr(player))).orElse(null);
        if (nearest == null) {
            source.sendFailure(Component.literal("No visible Wyrld Entrance within " + (int) radius + " blocks."));
            return 0;
        }
        boolean entered = nearest.enter(player);
        source.sendSuccess(() -> Component.literal(entered ? "Entered." : "Failed to enter -- see above."), false);
        return entered ? 1 : 0;
    }

}
