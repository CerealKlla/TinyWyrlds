package com.github.cerealklla.tinywyrlds.arena;

import java.util.Optional;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.bridge.AudybleNpcBridge;
import com.github.cerealklla.tinywyrlds.registration.ModEntities;

import net.minecraft.server.level.ServerLevel;

/**
 * The {@code npc <group>} action (design-document.md "Arenas", 2026-11-30): spawns the group's talking NPC at the
 * group's first friendly marker, named and given a personality by the arena's {@code npc} setting (falls back to
 * the group name). See {@link ArenaNpcEntity} for how it walks out, talks, and raises {@code talked <group>}.
 */
final class ArenaNpcs {

    private ArenaNpcs() {
    }

    static void spawn(ServerLevel level, ArenaData.Arena arena, String group) {
        Optional<ArenaData.Spot> spot = arena.spots.stream()
                .filter(s -> s.group().equals(group) && s.kind().equals("FRIENDLY")).findFirst();
        if (spot.isEmpty()) {
            TinyWyrldsMod.LOGGER.warn("Arena '{}': 'npc {}' -- no friendly marker in that group.", arena.printName, group);
            return;
        }
        ArenaSpec.NpcSpec spec = arena.spec.npcs().getOrDefault(group, new ArenaSpec.NpcSpec(group, ""));
        ArenaNpcEntity npc = new ArenaNpcEntity(ModEntities.ARENA_NPC.get(), level);
        npc.configure(arena.arenaId, group, spec.name());
        npc.snapTo(spot.get().pos().getX() + 0.5, spot.get().pos().getY(), spot.get().pos().getZ() + 0.5, level.getRandom().nextFloat() * 360.0F, 0.0F);
        level.addFreshEntity(npc);
        if (AudybleNpcBridge.isLoaded()) {
            String personality = spec.personality().isBlank()
                    ? "You are " + spec.name() + ", who greets adventurers arriving in this underground arena before a fight."
                    : "You are " + spec.name() + ". " + spec.personality();
            AudybleNpcBridge.bind(npc, spec.name(), personality);
        }
    }
}
