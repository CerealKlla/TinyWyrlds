package com.github.cerealklla.tinywyrlds.arena;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.mojang.serialization.JsonOps;

import org.junit.jupiter.api.Test;

/** Arena rule text -> structured rule (2026-11-30, design-document.md "Arenas"). */
class ArenaRuleTest {

    @Test
    void parsesEveryEventAndMultipleActions() throws Exception {
        ArenaRule rule = ArenaRule.parse("wave2", "when remaining wave1 2 do flip east_door, spawn wave2, say The gates groan open!");
        assertEquals(ArenaRule.TriggerKind.REMAINING, rule.trigger().kind());
        assertEquals("wave1", rule.trigger().target());
        assertEquals(2, rule.trigger().amount());
        assertEquals(List.of(
                new ArenaRule.Action(ArenaRule.ActionKind.FLIP, "east_door"),
                new ArenaRule.Action(ArenaRule.ActionKind.SPAWN, "wave2"),
                new ArenaRule.Action(ArenaRule.ActionKind.SAY, "The gates groan open!")), rule.actions());

        assertEquals(50, ArenaRule.parse("a", "boss boss 50% do flip floor_a").trigger().amount());
        assertEquals(ArenaRule.TriggerKind.ENTER, ArenaRule.parse("b", "enter do flip door, npc herald").trigger().kind());
        assertEquals(ArenaRule.TriggerKind.AFTER, ArenaRule.parse("c", "after b 10 do spawn wave1").trigger().kind());
        assertEquals(ArenaRule.ActionKind.RESETONLEAVE, ArenaRule.parse("d", "talked herald do spawn boss, resetonleave").actions().get(1).kind());
        assertEquals(ArenaRule.TriggerKind.ALLDEAD, ArenaRule.parse("e", "alldead do flip loot").trigger().kind());
        assertEquals("boss", ArenaRule.parse("f", "bossdead boss do flip exit").trigger().target());
        assertEquals("trap", ArenaRule.parse("g", "lever trap do flip door").trigger().target());
    }

    @Test
    void rejectsMalformedRulesWithAHelpfulMessage() {
        assertTrue(assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "enter flip door")).getMessage().contains("do"));
        assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "explode do flip door"));
        assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "remaining wave1 do flip door"));
        assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "enter do dance"));
        assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "enter do spawn wave1 wave2"));
        assertThrows(ArenaRule.ParseException.class, () -> ArenaRule.parse("x", "remaining wave1 two do flip door"));
    }

    @Test
    void specSurvivesSaveAndLoad() throws Exception {
        ArenaSpec spec = ArenaSpec.EMPTY
                .withRule(ArenaRule.parse("start", "enter do flip door, spawn wave1, spawn boss"))
                .withRule(ArenaRule.parse("half", "boss boss 50 do flip floor_tnt"))
                .withBoss("boss", new ArenaSpec.BossSpec(net.minecraft.resources.Identifier.withDefaultNamespace("ravager"), 400, "The Sewer King"))
                .withNpc("herald", new ArenaSpec.NpcSpec("Old Mags", "a nervous herald"));
        var json = ArenaSpec.CODEC.encodeStart(JsonOps.INSTANCE, spec).getOrThrow();
        assertEquals(spec, ArenaSpec.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
        // Replacing a rule by id keeps its position.
        ArenaSpec replaced = spec.withRule(ArenaRule.parse("start", "enter do spawn wave1"));
        assertEquals("start", replaced.rules().get(0).id());
        assertEquals(1, replaced.rules().get(0).actions().size());
    }
}
