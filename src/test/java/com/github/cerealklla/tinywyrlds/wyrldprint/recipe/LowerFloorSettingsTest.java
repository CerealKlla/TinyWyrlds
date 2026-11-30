package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import com.mojang.serialization.JsonOps;

import org.junit.jupiter.api.Test;

/** Tag progression + step-back (2026-11-30), using the user's own City Sewer example. */
class LowerFloorSettingsTest {

    private static final List<String> TOP_FLOOR = List.of("CitySewer", "Tunnel", "Human", "WellLit");
    private static final LowerFloorSettings SEWER = LowerFloorSettings.DEFAULT
            .withProgressionAdded(List.of("WellLit", "SemiDark", "Dark"))
            .withProgressionAdded(List.of("Human", "Natural"));

    @Test
    void eachChainStepsOnlyWhenItsRollPasses() {
        assertEquals(List.of("CitySewer", "Tunnel", "Natural", "SemiDark"), SEWER.progress(TOP_FLOOR, () -> 0.1));
        assertEquals(TOP_FLOOR, SEWER.progress(TOP_FLOOR, () -> 0.9));
        double[] rolls = {0.1, 0.9}; // lighting steps, Human doesn't
        int[] next = {0};
        assertEquals(List.of("CitySewer", "Tunnel", "Human", "SemiDark"), SEWER.progress(TOP_FLOOR, () -> rolls[next[0]++]));
    }

    @Test
    void aNullStepDropsTheTagAndStopsTheChain() {
        LowerFloorSettings theme = LowerFloorSettings.DEFAULT.withProgressionAdded(List.of("CitySewer", "Tunnel", "null"));
        List<String> sewer = List.of("Human", "WellLit", "CitySewer"); // the real sewer recipes' tags
        List<String> once = theme.progress(sewer, () -> 0.1);
        assertEquals(List.of("Human", "WellLit", "Tunnel"), once);
        List<String> twice = theme.progress(once, () -> 0.1);
        assertEquals(List.of("Human", "WellLit"), twice);
        assertEquals(twice, theme.progress(twice, () -> 0.1)); // chain finished
        assertEquals(Optional.of(sewer), theme.stepBack(once));
    }

    @Test
    void chainsStopAtTheirLastTag() {
        List<String> bottom = List.of("CitySewer", "Tunnel", "Natural", "Dark");
        assertEquals(bottom, SEWER.progress(bottom, () -> 0.0));
    }

    @Test
    void stepBackUndoesTheFurthestChainFirstThenRunsOut() {
        List<String> deep = List.of("CitySewer", "Tunnel", "Natural", "Dark");
        assertEquals(Optional.of(List.of("CitySewer", "Tunnel", "Natural", "SemiDark")), SEWER.stepBack(deep));
        List<String> tags = deep;
        int steps = 0;
        for (Optional<List<String>> back = SEWER.stepBack(tags); back.isPresent(); back = SEWER.stepBack(tags)) {
            tags = back.get();
            steps++;
        }
        assertEquals(3, steps);
        assertEquals(TOP_FLOOR.stream().sorted().toList(), tags.stream().sorted().toList());
    }

    @Test
    void lowerFloorRecipeCarriesProgressionAndSurvivesSaveAndLoad() {
        WyrldRecipe sewer = WyrldRecipe.empty("Sewer", 2, 2).withTunnel(true).withTags(TOP_FLOOR)
                .withMaxDungeonDepth(3).withLowerFloors(SEWER.withSharedFloorChance(0.25));
        WyrldRecipe below = sewer.forDungeonBelow(() -> 0.1);
        assertEquals(List.of("CitySewer", "Tunnel", "Natural", "SemiDark"), below.tags());
        assertEquals(SEWER.withSharedFloorChance(0.25), below.lowerFloors());
        assertTrue(below.steppedBack().isPresent());

        var json = WyrldRecipe.CODEC.encodeStart(JsonOps.INSTANCE, sewer).getOrThrow();
        assertTrue(json.getAsJsonObject().has("tag_progressions"));
        assertEquals(sewer, WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
        json.getAsJsonObject().remove("tag_progressions");
        json.getAsJsonObject().remove("shared_floor_chance");
        assertEquals(LowerFloorSettings.DEFAULT, WyrldRecipe.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().lowerFloors());
    }
}
