package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * Groups {@link WyrldRecipe}'s newer settings into one record field (2026-11-30): the recipe codec was at Mojang's
 * 16-field {@code RecordCodecBuilder} limit. A flat {@link MapCodec} -- the JSON keys stay exactly where they were
 * ({@code tag_progressions}, {@code shared_floor_chance}, {@code depth_per_block}, {@code arena_chance},
 * {@code arena_tags}), so existing recipe files load unchanged. Add future recipe settings here.
 */
public record RecipeExtras(LowerFloorSettings lowerFloors, ArenaSettings arena) {

    public static final RecipeExtras DEFAULT = new RecipeExtras(LowerFloorSettings.DEFAULT, ArenaSettings.NONE);

    public static final MapCodec<RecipeExtras> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            LowerFloorSettings.MAP_CODEC.forGetter(RecipeExtras::lowerFloors),
            ArenaSettings.MAP_CODEC.forGetter(RecipeExtras::arena)
    ).apply(i, RecipeExtras::new));

    public RecipeExtras withLowerFloors(LowerFloorSettings newLowerFloors) {
        return new RecipeExtras(newLowerFloors, arena);
    }

    public RecipeExtras withArena(ArenaSettings newArena) {
        return new RecipeExtras(lowerFloors, newArena);
    }
}
