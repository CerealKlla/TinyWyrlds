package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import java.util.List;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * The generation spec from the original spec's own section 3: "settings for minimum and maximum
 * rooms generated, loot pools for each type of loot box, loot pools for enemies, and some kind of
 * possible quest tie-ins." Loot pools are three flat fields (one per {@link LootTier}) rather than
 * a {@code Map<LootTier, List<...>>} -- same "flatten for Codec sanity" precedent Myssions' own
 * {@code QuestInstance} set once nested state got unwieldy, and there are only ever exactly three
 * tiers. {@code friendlyPool} shares {@link WyrldEntityEntry} with {@code enemyPool} -- both are
 * just "a weighted EntityType pool," the only real difference is which {@code MarkerKind} marker
 * they fill in. {@code questId} is a bare, unconsumed placeholder for now (an opaque string, not a
 * real Myssions quest UUID lookup) -- real quest-tie-in behavior needs Myssions' own API wired in,
 * which is separate, not-yet-started work (see design-document.md's Entrance-generation subsystem).
 * An empty pool (the default for a freshly created recipe) means "generation leaves that marker
 * kind alone" -- see {@code generate.OneOffGenerator}'s own population step.
 */
public record WyrldRecipe(String name, int minRooms, int maxRooms,
                           List<WyrldLootEntry> commonLoot, List<WyrldLootEntry> rareLoot, List<WyrldLootEntry> epicLoot,
                           List<WyrldEntityEntry> enemyPool, List<WyrldEntityEntry> friendlyPool,
                           Optional<String> questId, Optional<String> entranceName, boolean useLatestTutorialPrint,
                           boolean tunnel, List<String> tags, int maxDungeonDepth, boolean hasMobs,
                           RecipeExtras extras) {

    public static final Codec<WyrldRecipe> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.fieldOf("name").forGetter(WyrldRecipe::name),
            Codec.INT.fieldOf("min_rooms").forGetter(WyrldRecipe::minRooms),
            Codec.INT.fieldOf("max_rooms").forGetter(WyrldRecipe::maxRooms),
            WyrldLootEntry.CODEC.listOf().optionalFieldOf("common_loot", List.of()).forGetter(WyrldRecipe::commonLoot),
            WyrldLootEntry.CODEC.listOf().optionalFieldOf("rare_loot", List.of()).forGetter(WyrldRecipe::rareLoot),
            WyrldLootEntry.CODEC.listOf().optionalFieldOf("epic_loot", List.of()).forGetter(WyrldRecipe::epicLoot),
            WyrldEntityEntry.CODEC.listOf().optionalFieldOf("enemy_pool", List.of()).forGetter(WyrldRecipe::enemyPool),
            WyrldEntityEntry.CODEC.listOf().optionalFieldOf("friendly_pool", List.of()).forGetter(WyrldRecipe::friendlyPool),
            Codec.STRING.optionalFieldOf("quest_id").forGetter(WyrldRecipe::questId),
            // Pins generation to one specific saved ENTRANCE WyrldPrint by name -- added 2026-11-06,
            // real bug: with more than one ENTRANCE ever saved, every recipe picked uniformly at
            // random among ALL of them (see generate.OneOffGenerator#planPlacements's own doc).
            // Absent (the default, and every pre-existing recipe on disk) keeps the old random
            // behavior unchanged.
            Codec.STRING.optionalFieldOf("entrance_name").forGetter(WyrldRecipe::entranceName),
            // Added 2026-11-11 alongside WyrldPrintType#TUTORIAL (see its own doc) -- when true,
            // the anchor is resolved as "whichever saved TUTORIAL print is newest" instead of
            // entranceName's fixed-name pin into the ENTRANCE pool. Mutually exclusive with
            // entranceName in practice (a recipe uses one mechanism or the other), but nothing
            // enforces that at the type level -- generate.OneOffGenerator just checks this flag
            // first and only falls back to entranceName/ENTRANCE when it's false.
            Codec.BOOL.optionalFieldOf("use_latest_tutorial_print", false).forGetter(WyrldRecipe::useLatestTutorialPrint),
            // Added 2026-11-11 -- see generate.OneOffGenerator#generateTunnel's own doc. When true,
            // minRooms/maxRooms is read as a single EXACT room count (the two must be equal by
            // construction -- a Tunnel's room count is a deliberate, specific number, never a
            // random range) rather than the usual min/max growth target.
            Codec.BOOL.optionalFieldOf("tunnel", false).forGetter(WyrldRecipe::tunnel),
            // Added 2026-11-11, the Tag system -- see generate.OneOffGenerator#matchesTags' own doc.
            // Empty (the default, and every pre-existing recipe on disk) keeps the old untargeted
            // random-pick-among-type behavior exactly as it was.
            Codec.STRING.listOf().optionalFieldOf("tags", List.of()).forGetter(WyrldRecipe::tags),
            // Added 2026-11-30, explicit user spec ("MaxDungeonDepth") -- how many more levels of
            // Dungeon Entrance may lead deeper from a dungeon generated by this recipe. 0 (the
            // default, and every pre-existing recipe on disk) means generation never places a
            // Dungeon Entrance at all; see #forDungeonBelow for what a child level inherits.
            Codec.INT.optionalFieldOf("max_dungeon_depth", 0).forGetter(WyrldRecipe::maxDungeonDepth),
            // Added 2026-11-30, replacing the old "HasMobs"/"MobFree" Tags outright (explicit user
            // call: "remove the MobFree and HasMobs tags entirely, and leave those purely as dungeon
            // generation parameters"). When false, generation spawns nothing at ENEMY markers. A
            // recipe saved before this field existed resolves it from what it already had -- true if
            // it carried the old HasMobs tag or already has an enemy pool -- so existing mob-filled
            // recipes (e.g. Arryval's tutorial) keep their mobs.
            Codec.BOOL.optionalFieldOf("has_mobs").forGetter(r -> Optional.of(r.hasMobs())),
            // Added 2026-11-30 -- tag progression + shared-floor chance, see LowerFloorSettings.
            // Flat fields (tag_progressions, shared_floor_chance) on this same JSON object.
            RecipeExtras.MAP_CODEC.forGetter(WyrldRecipe::extras)
    ).apply(i, WyrldRecipe::decoded));

    /** The two retired mob Tags (see {@code has_mobs} above) -- stripped from every saved recipe and
     *  WyrldPrint at mod-init by {@code WyrldRecipeStorage}/{@code WyrldPrintStorage}, and from
     *  Nuclyus' tag vocabulary. */
    public static final String LEGACY_HAS_MOBS_TAG = "HasMobs";
    public static final String LEGACY_MOB_FREE_TAG = "MobFree";
    public static final List<String> RETIRED_TAGS = List.of(LEGACY_HAS_MOBS_TAG, LEGACY_MOB_FREE_TAG);

    private static WyrldRecipe decoded(String name, int minRooms, int maxRooms,
                                       List<WyrldLootEntry> commonLoot, List<WyrldLootEntry> rareLoot, List<WyrldLootEntry> epicLoot,
                                       List<WyrldEntityEntry> enemyPool, List<WyrldEntityEntry> friendlyPool,
                                       Optional<String> questId, Optional<String> entranceName, boolean useLatestTutorialPrint,
                                       boolean tunnel, List<String> tags, int maxDungeonDepth, Optional<Boolean> hasMobs,
                                       RecipeExtras extras) {
        boolean resolvedHasMobs = hasMobs.orElseGet(() -> tags.contains(LEGACY_HAS_MOBS_TAG) || !enemyPool.isEmpty());
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool,
                questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, resolvedHasMobs, extras);
    }

    /** The lower-floor settings (part of {@link #extras}). */
    public LowerFloorSettings lowerFloors() {
        return extras.lowerFloors();
    }

    /** The arena settings (part of {@link #extras}). */
    public ArenaSettings arena() {
        return extras.arena();
    }

    public WyrldRecipe withLowerFloors(LowerFloorSettings newLowerFloors) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras.withLowerFloors(newLowerFloors));
    }

    public WyrldRecipe withArena(ArenaSettings newArena) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras.withArena(newArena));
    }

    /** The step-back fallback for a lower floor whose (progressed) tags have no matching pieces --
     *  see {@link LowerFloorSettings#stepBack}. @return empty once nothing can step back further. */
    public Optional<WyrldRecipe> steppedBack() {
        return lowerFloors().stepBack(tags).map(this::withTags);
    }

    /** {@link #tags} with the retired mob Tags removed -- @return {@code this} if there were none. */
    public WyrldRecipe withoutRetiredTags() {
        if (tags.stream().noneMatch(RETIRED_TAGS::contains)) {
            return this;
        }
        return withTags(tags.stream().filter(t -> !RETIRED_TAGS.contains(t)).toList());
    }

    /** See {@link #forDungeonBelow}'s own doc -- first-guess numbers, meant to be tuned. */
    public static final int FIRST_LOWER_LEVEL_MIN_ROOMS = 4;
    public static final int FIRST_LOWER_LEVEL_MAX_ROOMS = 6;
    public static final int LOWER_LEVEL_ROOM_GROWTH = 2;

    public WyrldRecipe withHasMobs(boolean newHasMobs) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, newHasMobs, extras);
    }

    /** The recipe a Dungeon Entrance placed by this recipe's generation bakes into its door --
     *  explicit user spec, 2026-11-30: "inherit all the parameters of the parent dungeon, but also
     *  set HasMobs = true, and set MaxDungeonDepth to Parent.MaxDungeonDepth - 1". Two forced
     *  differences beyond that: {@code tunnel} is always false (a Tunnel only exists between
     *  real-world doors; a lower level is an ordinary dungeon entered through one door), and the
     *  name gets a depth suffix so logs can tell the levels apart. Tags are inherited unchanged.
     *
     * <p>Room count grows with depth (user's pick, 2026-11-30, "option 3") instead of being cloned:
     * below a Tunnel the first level starts at {@link #FIRST_LOWER_LEVEL_MIN_ROOMS}-{@link
     * #FIRST_LOWER_LEVEL_MAX_ROOMS} (a Tunnel's own room count is a meaningless leftover since the
     * shape-preserving planner sizes Tunnels by door distance), otherwise the parent's own range plus
     * {@link #LOWER_LEVEL_ROOM_GROWTH} -- so each level deeper is that much bigger again.
     *
     * <p>Tags go through one level of {@link LowerFloorSettings#progress} (each configured chain 50%
     * to step forward, user spec 2026-11-30), rolled with {@code random} -- call once per new floor,
     * so doors sharing a floor share one roll and private branches each get their own. */
    public WyrldRecipe forDungeonBelow(java.util.function.DoubleSupplier random) {
        int childDepth = Math.max(0, maxDungeonDepth - 1);
        String baseName = name.replaceAll(" \\(lower level, depth left \\d+\\)$", "");
        int childMin = tunnel ? FIRST_LOWER_LEVEL_MIN_ROOMS : Math.min(minRooms, maxRooms) + LOWER_LEVEL_ROOM_GROWTH;
        int childMax = tunnel ? FIRST_LOWER_LEVEL_MAX_ROOMS : Math.max(minRooms, maxRooms) + LOWER_LEVEL_ROOM_GROWTH;
        return new WyrldRecipe(baseName + " (lower level, depth left " + childDepth + ")", childMin, childMax,
                commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint,
                false, lowerFloors().progress(tags, random), childDepth, true, extras);
    }

    public WyrldRecipe withMaxDungeonDepth(int newMaxDungeonDepth) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, Math.max(0, newMaxDungeonDepth), hasMobs, extras);
    }

    public static WyrldRecipe empty(String name, int minRooms, int maxRooms) {
        return new WyrldRecipe(name, minRooms, maxRooms, List.of(), List.of(), List.of(), List.of(), List.of(), Optional.empty(), Optional.empty(), false, false, List.of(), 0, false, RecipeExtras.DEFAULT);
    }

    public List<WyrldLootEntry> lootPool(LootTier tier) {
        return switch (tier) {
            case COMMON -> commonLoot;
            case RARE -> rareLoot;
            case EPIC -> epicLoot;
        };
    }

    public WyrldRecipe withLootAdded(LootTier tier, WyrldLootEntry entry) {
        return switch (tier) {
            case COMMON -> new WyrldRecipe(name, minRooms, maxRooms, appended(commonLoot, entry), rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
            case RARE -> new WyrldRecipe(name, minRooms, maxRooms, commonLoot, appended(rareLoot, entry), epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
            case EPIC -> new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, appended(epicLoot, entry), enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
        };
    }

    /** Also switches {@link #hasMobs} on -- adding an enemy is a request for mobs (keeps the tutorial's
     *  own self-healing enemy top-up in api.TinyWyrlds#ensureRecipeExists spawning them). */
    public WyrldRecipe withEnemyAdded(WyrldEntityEntry entry) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, appended(enemyPool, entry), friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, true, extras);
    }

    public WyrldRecipe withFriendlyAdded(WyrldEntityEntry entry) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, appended(friendlyPool, entry), questId, entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withQuestId(String newQuestId) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, Optional.of(newQuestId), entranceName, useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withEntranceName(String newEntranceName) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, Optional.of(newEntranceName), useLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withUseLatestTutorialPrint(boolean newUseLatestTutorialPrint) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, newUseLatestTutorialPrint, tunnel, tags, maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withTunnel(boolean newTunnel) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, newTunnel, tags, maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withTagsAdded(String tag) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, appended(tags, tag), maxDungeonDepth, hasMobs, extras);
    }

    public WyrldRecipe withTagRemoved(String tag) {
        List<String> without = new java.util.ArrayList<>(tags);
        without.remove(tag);
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, List.copyOf(without), maxDungeonDepth, hasMobs, extras);
    }

    /** Bulk-replaces the whole tag list in one shot -- unlike {@link #withTagsAdded}/{@link
     *  #withTagRemoved}'s single-tag shape, for a caller (e.g. {@code api.TinyWyrlds
     *  #ensureTunnelRecipeExists}) that wants to set a recipe's required tags all at once. */
    public WyrldRecipe withTags(List<String> newTags) {
        return new WyrldRecipe(name, minRooms, maxRooms, commonLoot, rareLoot, epicLoot, enemyPool, friendlyPool, questId, entranceName, useLatestTutorialPrint, tunnel, newTags, maxDungeonDepth, hasMobs, extras);
    }

    private static <T> List<T> appended(List<T> list, T entry) {
        List<T> copy = new java.util.ArrayList<>(list);
        copy.add(entry);
        return List.copyOf(copy);
    }
}
