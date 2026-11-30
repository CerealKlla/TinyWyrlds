package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * Whether a recipe's dungeons include an Arena -- explicit user spec, 2026-11-30 (design-document.md "Arenas"):
 * "a parameter on the recipe, and depending on the type of dungeon it may or may not be added when the dungeon
 * itself is generated". {@code chance} (0-1) per generated dungeon; {@code tags} narrows which ARENA prints fit
 * (an arena must carry all of them). When included, the arena goes at the end of the longest branch. Stored flat
 * on the recipe JSON ({@code arena_chance}, {@code arena_tags}); inherited by lower floors.
 */
public record ArenaSettings(double chance, List<String> tags) {

    public static final ArenaSettings NONE = new ArenaSettings(0.0, List.of());

    public static final MapCodec<ArenaSettings> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Codec.doubleRange(0.0, 1.0).optionalFieldOf("arena_chance", 0.0).forGetter(ArenaSettings::chance),
            Codec.STRING.listOf().optionalFieldOf("arena_tags", List.of()).forGetter(ArenaSettings::tags)
    ).apply(i, ArenaSettings::new));

    public ArenaSettings {
        chance = Math.max(0.0, Math.min(1.0, chance));
        tags = List.copyOf(tags);
    }
}
