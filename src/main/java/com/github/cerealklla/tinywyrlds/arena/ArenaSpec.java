package com.github.cerealklla.tinywyrlds.arena;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.resources.Identifier;

/**
 * Everything an Arena WyrldPrint knows beyond its blocks (design-document.md "Arenas", 2026-11-30): its rule list
 * plus per-group settings the rules refer to. Stored on the print's own JSON, saved immediately by the
 * {@code /tinywyrlds arena ...} commands (prints are server-only, so editing never pushes a player update).
 *
 * <ul>
 * <li>{@code groupMobs} -- which mob a group's enemy markers spawn (else the recipe's enemy pool, else zombies).</li>
 * <li>{@code bosses} -- groups whose markers spawn a boss instead: mob, health, name; shown with a boss bar.</li>
 * <li>{@code npcs} -- groups whose friendly markers spawn a talking NPC: name and personality (Audyble).</li>
 * </ul>
 */
public record ArenaSpec(List<ArenaRule> rules, Map<String, Identifier> groupMobs, Map<String, BossSpec> bosses,
                        Map<String, NpcSpec> npcs) {

    public record BossSpec(Identifier entityType, double health, String name) {
        public static final Codec<BossSpec> CODEC = RecordCodecBuilder.create(i -> i.group(
                Identifier.CODEC.fieldOf("entity_type").forGetter(BossSpec::entityType),
                Codec.DOUBLE.fieldOf("health").forGetter(BossSpec::health),
                Codec.STRING.fieldOf("name").forGetter(BossSpec::name)
        ).apply(i, BossSpec::new));
    }

    public record NpcSpec(String name, String personality) {
        public static final Codec<NpcSpec> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("name").forGetter(NpcSpec::name),
                Codec.STRING.optionalFieldOf("personality", "").forGetter(NpcSpec::personality)
        ).apply(i, NpcSpec::new));
    }

    public static final ArenaSpec EMPTY = new ArenaSpec(List.of(), Map.of(), Map.of(), Map.of());

    public static final Codec<ArenaSpec> CODEC = RecordCodecBuilder.create(i -> i.group(
            ArenaRule.CODEC.listOf().optionalFieldOf("rules", List.of()).forGetter(ArenaSpec::rules),
            Codec.unboundedMap(Codec.STRING, Identifier.CODEC).optionalFieldOf("group_mobs", Map.of()).forGetter(ArenaSpec::groupMobs),
            Codec.unboundedMap(Codec.STRING, BossSpec.CODEC).optionalFieldOf("bosses", Map.of()).forGetter(ArenaSpec::bosses),
            Codec.unboundedMap(Codec.STRING, NpcSpec.CODEC).optionalFieldOf("npcs", Map.of()).forGetter(ArenaSpec::npcs)
    ).apply(i, ArenaSpec::new));

    public ArenaSpec {
        rules = List.copyOf(rules);
        groupMobs = Map.copyOf(groupMobs);
        bosses = Map.copyOf(bosses);
        npcs = Map.copyOf(npcs);
    }

    public Optional<ArenaRule> rule(String id) {
        return rules.stream().filter(r -> r.id().equals(id)).findFirst();
    }

    /** Adds {@code rule}, replacing any existing rule with the same id (keeps its position). */
    public ArenaSpec withRule(ArenaRule rule) {
        List<ArenaRule> next = new ArrayList<>(rules);
        int existing = -1;
        for (int i = 0; i < next.size(); i++) {
            if (next.get(i).id().equals(rule.id())) {
                existing = i;
            }
        }
        if (existing >= 0) {
            next.set(existing, rule);
        } else {
            next.add(rule);
        }
        return new ArenaSpec(next, groupMobs, bosses, npcs);
    }

    public ArenaSpec withoutRule(String id) {
        return new ArenaSpec(rules.stream().filter(r -> !r.id().equals(id)).toList(), groupMobs, bosses, npcs);
    }

    public ArenaSpec withGroupMob(String group, Identifier entityType) {
        Map<String, Identifier> next = new HashMap<>(groupMobs);
        next.put(group, entityType);
        return new ArenaSpec(rules, next, bosses, npcs);
    }

    public ArenaSpec withBoss(String group, BossSpec boss) {
        Map<String, BossSpec> next = new HashMap<>(bosses);
        next.put(group, boss);
        return new ArenaSpec(rules, groupMobs, next, npcs);
    }

    public ArenaSpec withNpc(String group, NpcSpec npc) {
        Map<String, NpcSpec> next = new HashMap<>(npcs);
        next.put(group, npc);
        return new ArenaSpec(rules, groupMobs, bosses, next);
    }
}
