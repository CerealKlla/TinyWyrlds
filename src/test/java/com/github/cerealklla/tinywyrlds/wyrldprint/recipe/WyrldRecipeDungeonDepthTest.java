package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.mojang.serialization.JsonOps;

import net.minecraft.resources.Identifier;

import org.junit.jupiter.api.Test;

/** MaxDungeonDepth + hasMobs (2026-11-30): what a lower dungeon level inherits, and the migration
 *  from the retired HasMobs/MobFree Tags. */
class WyrldRecipeDungeonDepthTest {

    private static WyrldRecipe sewer(int depth) {
        return WyrldRecipe.empty("Sewer", 2, 2).withTunnel(true)
                .withTags(List.of("Human", "WellLit", "CitySewer")).withMaxDungeonDepth(depth);
    }

    @Test
    void lowerLevelInheritsEverythingPlusHasMobsAndOneLessDepth() {
        WyrldRecipe parent = sewer(3);
        assertFalse(parent.hasMobs());
        WyrldRecipe below = parent.forDungeonBelow(() -> 0.99);
        assertEquals(List.of("Human", "WellLit", "CitySewer"), below.tags());
        assertTrue(below.hasMobs());
        assertEquals(2, below.maxDungeonDepth());
        assertEquals(4, below.minRooms()); // below a Tunnel: fixed first-level size
        assertEquals(6, below.maxRooms());
        assertFalse(below.tunnel());
    }

    @Test
    void depthCountsDown() {
        WyrldRecipe deepest = sewer(2).forDungeonBelow(() -> 0.99).forDungeonBelow(() -> 0.99);
        assertEquals(6, deepest.minRooms()); // +2 per level after the first
        assertEquals(8, deepest.maxRooms());
        WyrldRecipe belowDungeon = WyrldRecipe.empty("Crypt", 5, 9).withMaxDungeonDepth(1).forDungeonBelow(() -> 0.99);
        assertEquals(7, belowDungeon.minRooms());
        assertEquals(11, belowDungeon.maxRooms());
        assertEquals(0, deepest.maxDungeonDepth());
        assertEquals("Sewer (lower level, depth left 0)", deepest.name());
    }

    @Test
    void newFieldsSurviveSaveAndLoad() {
        WyrldRecipe recipe = sewer(4).withHasMobs(true);
        var json = WyrldRecipe.CODEC.encodeStart(JsonOps.INSTANCE, recipe).getOrThrow();
        assertEquals(recipe, WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
        json.getAsJsonObject().remove("max_dungeon_depth");
        json.getAsJsonObject().remove("has_mobs");
        WyrldRecipe old = WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(0, old.maxDungeonDepth());
        assertFalse(old.hasMobs()); // no old HasMobs tag, no enemy pool
    }

    @Test
    void oldHasMobsTagOrEnemyPoolMeansHasMobsAndTagsAreScrubbed() {
        var json = WyrldRecipe.CODEC.encodeStart(JsonOps.INSTANCE,
                sewer(0).withTags(List.of("Human", "HasMobs", "MobFree"))).getOrThrow();
        json.getAsJsonObject().remove("has_mobs");
        WyrldRecipe legacy = WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertTrue(legacy.hasMobs());
        WyrldRecipe cleaned = legacy.withoutRetiredTags();
        assertEquals(List.of("Human"), cleaned.tags());
        assertTrue(cleaned.hasMobs());

        var withEnemy = WyrldRecipe.CODEC.encodeStart(JsonOps.INSTANCE,
                WyrldRecipe.empty("Troll", 1, 3).withEnemyAdded(new WyrldEntityEntry(Identifier.withDefaultNamespace("zombie"), 1))).getOrThrow();
        withEnemy.getAsJsonObject().remove("has_mobs");
        assertTrue(WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, withEnemy).getOrThrow().hasMobs());
        assertTrue(WyrldRecipe.empty("Troll", 1, 3).withEnemyAdded(new WyrldEntityEntry(Identifier.withDefaultNamespace("zombie"), 1)).hasMobs());
    }
}
