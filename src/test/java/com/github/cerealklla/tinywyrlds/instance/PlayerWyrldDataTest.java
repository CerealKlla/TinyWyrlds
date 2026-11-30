package com.github.cerealklla.tinywyrlds.instance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.JsonOps;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/** Wyrld-to-Wyrld nesting (2026-11-30): entering from inside Wyrld Space pushes, leaving pops. */
class PlayerWyrldDataTest {

    private static final ResourceKey<Level> WYRLD_SPACE =
            ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("tinywyrlds", "wyrld_space"));
    private static final GlobalPos OVERWORLD_DOOR = GlobalPos.of(Level.OVERWORLD, new BlockPos(100, 64, -40));
    private static final GlobalPos FLOOR_ONE_SPOT = GlobalPos.of(WYRLD_SPACE, new BlockPos(5000, 512, 5000));
    private static final UUID FLOOR_ONE = UUID.randomUUID();
    private static final UUID FLOOR_TWO = UUID.randomUUID();
    private static final UUID FLOOR_THREE = UUID.randomUUID();

    private static PlayerWyrldData inFloorOne() {
        return PlayerWyrldData.EMPTY.enteringWyrld(FLOOR_ONE, OVERWORLD_DOOR, false)
                .withWyrldSpawnPos(new BlockPos(5001, 512, 5001));
    }

    @Test
    void enteringFromOutsideHasNoParents() {
        PlayerWyrldData data = inFloorOne();
        assertEquals(Optional.of(FLOOR_ONE), data.currentWyrldId());
        assertEquals(Optional.of(OVERWORLD_DOOR), data.returnPos());
        assertTrue(data.parents().isEmpty());
    }

    @Test
    void goingDownAndBackUpRestoresTheOuterFloor() {
        PlayerWyrldData one = inFloorOne();
        PlayerWyrldData two = one.enteringWyrld(FLOOR_TWO, FLOOR_ONE_SPOT, true).withWyrldSpawnPos(new BlockPos(9000, 512, 9000));
        assertEquals(Optional.of(FLOOR_TWO), two.currentWyrldId());
        assertEquals(Optional.of(FLOOR_ONE_SPOT), two.returnPos());
        assertEquals(List.of(FLOOR_TWO, FLOOR_ONE), two.allOccupiedWyrldIds());

        PlayerWyrldData back = two.leavingWyrld();
        assertEquals(one, back);

        PlayerWyrldData out = back.leavingWyrld();
        assertTrue(out.currentWyrldId().isEmpty());
        assertTrue(out.returnPos().isEmpty());
        assertTrue(out.parents().isEmpty());
    }

    @Test
    void threeLevelsDeepPopsOneAtATime() {
        PlayerWyrldData three = inFloorOne()
                .enteringWyrld(FLOOR_TWO, FLOOR_ONE_SPOT, true)
                .enteringWyrld(FLOOR_THREE, GlobalPos.of(WYRLD_SPACE, new BlockPos(9000, 512, 9000)), true);
        assertEquals(2, three.parents().size());
        assertEquals(Optional.of(FLOOR_TWO), three.leavingWyrld().currentWyrldId());
        assertEquals(Optional.of(FLOOR_ONE), three.leavingWyrld().leavingWyrld().currentWyrldId());
        assertTrue(three.leavingAllWyrlds().parents().isEmpty());
        assertTrue(three.leavingAllWyrlds().currentWyrldId().isEmpty());
    }

    @Test
    void staleStateIsNotPushedWhenNotNested() {
        // A player left floor 1 by some non-TinyWyrlds teleport (state never cleared), then enters
        // a new Wyrld from the overworld: the caller passes nested=false, so nothing is pushed.
        PlayerWyrldData data = inFloorOne().enteringWyrld(FLOOR_TWO, OVERWORLD_DOOR, false);
        assertTrue(data.parents().isEmpty());
    }

    @Test
    void parentsSurviveSaveAndLoad() {
        PlayerWyrldData two = inFloorOne().enteringWyrld(FLOOR_TWO, FLOOR_ONE_SPOT, true);
        var json = PlayerWyrldData.CODEC.encodeStart(JsonOps.INSTANCE, two).getOrThrow();
        assertEquals(two, PlayerWyrldData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());

        // Data saved before this field existed still loads, with no parents.
        json.getAsJsonObject().remove("parents");
        assertTrue(PlayerWyrldData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().parents().isEmpty());
    }
}
