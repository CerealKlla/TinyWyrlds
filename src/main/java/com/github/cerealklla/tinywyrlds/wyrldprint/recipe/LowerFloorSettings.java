package com.github.cerealklla.tinywyrlds.wyrldprint.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.DoubleSupplier;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * How a recipe's lower dungeon floors differ from it -- added 2026-11-30, explicit user spec. Stored
 * flat on the recipe JSON (a {@link MapCodec}, not a nested object) as {@code tag_progressions} and
 * {@code shared_floor_chance}.
 *
 * <ul>
 * <li>{@code tagProgressions} -- ordered tag chains, e.g. {@code [[WellLit, SemiDark, Dark], [Human,
 * Natural]]} (the user's own City Sewer example). Each time a Dungeon Entrance is generated, every
 * chain whose current tag is among the recipe's tags (and isn't already its last) independently has a
 * {@link #PROGRESS_CHANCE} chance to step one tag forward ("it may progress any number of existing
 * tags to their next configured tag" -- 50% per chain, user's pick). Inherited by every lower floor,
 * so the progression keeps going on the way down.</li>
 * <li>{@code sharedFloorChance} -- when one floor gets several Dungeon Entrances, each door
 * independently has this chance to lead into the floor's one shared next floor (several arrival rooms,
 * positioned relative to each other like the doors above); the rest each lead to their own private
 * branch. User's pick: a per-recipe chance ("option 3", the mix).</li>
 * </ul>
 */
public record LowerFloorSettings(List<List<String>> tagProgressions, double sharedFloorChance, double depthPerBlock) {

    public static final double PROGRESS_CHANCE = 0.5;
    public static final double DEFAULT_SHARED_FLOOR_CHANCE = 0.5;
    /** A Tunnel's floor count per block of its own longest dimension -- explicit user spec, 2026-11-30:
     *  "2% of the parent sewer's longest dimension". Only Tunnel recipes use it (see {@code
     *  generate.OneOffGenerator.DepthRule}); 0 turns Dungeon Entrances off for that Tunnel. */
    public static final double DEFAULT_DEPTH_PER_BLOCK = 0.02;
    public static final LowerFloorSettings DEFAULT = new LowerFloorSettings(List.of(), DEFAULT_SHARED_FLOOR_CHANCE, DEFAULT_DEPTH_PER_BLOCK);

    public static final MapCodec<LowerFloorSettings> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Codec.STRING.listOf().listOf().optionalFieldOf("tag_progressions", List.of()).forGetter(LowerFloorSettings::tagProgressions),
            Codec.doubleRange(0.0, 1.0).optionalFieldOf("shared_floor_chance", DEFAULT_SHARED_FLOOR_CHANCE).forGetter(LowerFloorSettings::sharedFloorChance),
            Codec.doubleRange(0.0, 1.0).optionalFieldOf("depth_per_block", DEFAULT_DEPTH_PER_BLOCK).forGetter(LowerFloorSettings::depthPerBlock)
    ).apply(i, LowerFloorSettings::new));

    public LowerFloorSettings {
        tagProgressions = tagProgressions.stream().map(List::copyOf).toList();
        sharedFloorChance = Math.max(0.0, Math.min(1.0, sharedFloorChance));
        depthPerBlock = Math.max(0.0, Math.min(1.0, depthPerBlock));
    }

    public LowerFloorSettings withProgressionAdded(List<String> chain) {
        List<List<String>> next = new ArrayList<>(tagProgressions);
        next.add(List.copyOf(chain));
        return new LowerFloorSettings(next, sharedFloorChance, depthPerBlock);
    }

    public LowerFloorSettings withoutProgressions() {
        return new LowerFloorSettings(List.of(), sharedFloorChance, depthPerBlock);
    }

    public LowerFloorSettings withSharedFloorChance(double chance) {
        return new LowerFloorSettings(tagProgressions, chance, depthPerBlock);
    }

    public LowerFloorSettings withDepthPerBlock(double perBlock) {
        return new LowerFloorSettings(tagProgressions, sharedFloorChance, perBlock);
    }

    /** One level's worth of progression: each chain rolls {@code roll} against {@link
     *  #PROGRESS_CHANCE} and, on success, swaps its current tag for the next one in place (same
     *  position in the tag list). A chain whose tags aren't present, or that's already at its last
     *  tag, is left alone without rolling. */
    public List<String> progress(List<String> tags, DoubleSupplier roll) {
        List<String> result = new ArrayList<>(tags);
        for (List<String> chain : tagProgressions) {
            int at = currentIndex(result, chain);
            if (at < 0 || at >= chain.size() - 1) {
                continue;
            }
            if (roll.getAsDouble() < PROGRESS_CHANCE) {
                String next = chain.get(at + 1);
                if (isNoTag(next)) {
                    result.remove(chain.get(at)); // "-> null": the tag is dropped entirely.
                } else {
                    result.set(result.indexOf(chain.get(at)), next);
                }
            }
        }
        return List.copyOf(result);
    }

    /** A chain may end in {@code null} -- explicit user request, 2026-11-30 ("CitySewer -> Tunnel ->
     *  null"): the last step removes the tag instead of replacing it. Once removed, the chain is done
     *  (nothing of it is present any more), and the step-back never needs to restore it -- fewer
     *  required tags only ever lets MORE pieces match. Only valid as a chain's final entry. */
    public static final String NO_TAG = "null";

    public static boolean isNoTag(String chainEntry) {
        return NO_TAG.equalsIgnoreCase(chainEntry);
    }

    /** The step-back fallback (user's pick, 2026-11-30): undoes ONE progression step -- on whichever
     *  chain is furthest along -- so a floor whose progressed tags have no matching pieces yet can be
     *  retried one notch less progressed. @return empty once nothing can step back any further. */
    public Optional<List<String>> stepBack(List<String> tags) {
        List<String> chainToStep = null;
        int furthest = 0;
        for (List<String> chain : tagProgressions) {
            int at = currentIndex(tags, chain);
            if (at > furthest) {
                furthest = at;
                chainToStep = chain;
            }
        }
        if (chainToStep == null) {
            return Optional.empty();
        }
        List<String> result = new ArrayList<>(tags);
        result.set(result.indexOf(chainToStep.get(furthest)), chainToStep.get(furthest - 1));
        return Optional.of(List.copyOf(result));
    }

    /** The highest index in {@code chain} whose tag is in {@code tags}, or -1. */
    private static int currentIndex(List<String> tags, List<String> chain) {
        for (int i = chain.size() - 1; i >= 0; i--) {
            if (tags.contains(chain.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
