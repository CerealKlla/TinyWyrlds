package com.github.cerealklla.tinywyrlds.arena;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * One row of an Arena's rule list ("arena schedule") -- see design-document.md "Arenas" (2026-11-30; user's
 * pick: "Rule list per Arena"). {@code when <event> do <action>, <action>...}; fires at most once per generated
 * arena. Stored as structured data on the Arena WyrldPrint ({@link ArenaSpec}); {@link #parse} turns the
 * command text into it.
 */
public record ArenaRule(String id, Trigger trigger, List<Action> actions) {

    public enum TriggerKind {
        /** a player is inside the arena footprint (minus its outer wall) */
        ENTER,
        /** a player flips a tagged lever/button with this tag inside the arena */
        LEVER,
        /** a conversation with an arena NPC of this group ends */
        TALKED,
        /** {@code amount} seconds after rule {@code target} fired */
        AFTER,
        /** boss of group {@code target} at or below {@code amount} percent health */
        BOSS,
        /** at most {@code amount} mobs of group {@code target} alive (after it has spawned) */
        REMAINING,
        /** every hostile in the arena is dead (after anything has spawned) */
        ALLDEAD,
        /** boss of group {@code target} killed */
        BOSSDEAD
    }

    public enum ActionKind {
        /** flip the tagged lever {@code target} (drives the author's redstone) */
        FLIP,
        /** spawn group {@code target}'s mobs (or its boss) at its markers */
        SPAWN,
        /** spawn group {@code target}'s talking NPC */
        NPC,
        /** message {@code target} to players in the arena */
        SAY,
        /** flag the whole Wyrld to be deleted as soon as nobody is in it (fresh floor next time) */
        RESETONLEAVE
    }

    public record Trigger(TriggerKind kind, String target, int amount) {
        public static final Codec<Trigger> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.xmap(s -> TriggerKind.valueOf(s.toUpperCase(Locale.ROOT)), k -> k.name().toLowerCase(Locale.ROOT))
                        .fieldOf("event").forGetter(Trigger::kind),
                Codec.STRING.optionalFieldOf("target", "").forGetter(Trigger::target),
                Codec.INT.optionalFieldOf("amount", 0).forGetter(Trigger::amount)
        ).apply(i, Trigger::new));

        public String describe() {
            return switch (kind) {
                case ENTER, ALLDEAD -> kind.name().toLowerCase(Locale.ROOT);
                case LEVER, TALKED, BOSSDEAD -> kind.name().toLowerCase(Locale.ROOT) + " " + target;
                case AFTER, REMAINING -> kind.name().toLowerCase(Locale.ROOT) + " " + target + " " + amount;
                case BOSS -> "boss " + target + " " + amount + "%";
            };
        }
    }

    public record Action(ActionKind kind, String target) {
        public static final Codec<Action> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.xmap(s -> ActionKind.valueOf(s.toUpperCase(Locale.ROOT)), k -> k.name().toLowerCase(Locale.ROOT))
                        .fieldOf("action").forGetter(Action::kind),
                Codec.STRING.optionalFieldOf("target", "").forGetter(Action::target)
        ).apply(i, Action::new));

        public String describe() {
            return kind == ActionKind.RESETONLEAVE ? "resetonleave" : kind.name().toLowerCase(Locale.ROOT) + " " + target;
        }
    }

    public static final Codec<ArenaRule> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.fieldOf("id").forGetter(ArenaRule::id),
            Trigger.CODEC.fieldOf("when").forGetter(ArenaRule::trigger),
            Action.CODEC.listOf().fieldOf("do").forGetter(ArenaRule::actions)
    ).apply(i, ArenaRule::new));

    public ArenaRule {
        actions = List.copyOf(actions);
    }

    public String describe() {
        return id + ": when " + trigger.describe() + " do " + String.join(", ", actions.stream().map(Action::describe).toList());
    }

    /** Thrown by {@link #parse} with a message fit to show the author. */
    public static final class ParseException extends Exception {
        public ParseException(String message) {
            super(message);
        }
    }

    /**
     * Parses {@code when <event> do <action>[, <action>...]}. Events: {@code enter}, {@code lever <tag>},
     * {@code talked <group>}, {@code after <rule> <seconds>}, {@code boss <group> <percent>[%]}, {@code remaining
     * <group> <n>}, {@code alldead}, {@code bossdead <group>}. Actions: {@code flip <tag>}, {@code spawn <group>},
     * {@code npc <group>}, {@code say <text>}, {@code resetonleave}. The leading {@code when} is optional.
     */
    public static ArenaRule parse(String id, String text) throws ParseException {
        String body = text.trim();
        if (body.regionMatches(true, 0, "when ", 0, 5)) {
            body = body.substring(5).trim();
        }
        int doAt = indexOfWord(body, "do");
        if (doAt < 0) {
            throw new ParseException("Missing \"do\" -- e.g. \"when remaining wave1 2 do flip east_door, spawn wave2\".");
        }
        Trigger trigger = parseTrigger(body.substring(0, doAt).trim().split("\\s+"));
        List<Action> actions = new ArrayList<>();
        for (String part : body.substring(doAt + 2).split(",")) {
            if (!part.isBlank()) {
                actions.add(parseAction(part.trim()));
            }
        }
        if (actions.isEmpty()) {
            throw new ParseException("A rule needs at least one action after \"do\".");
        }
        return new ArenaRule(id, trigger, actions);
    }

    private static Trigger parseTrigger(String[] words) throws ParseException {
        if (words.length == 0 || words[0].isEmpty()) {
            throw new ParseException("Missing event before \"do\".");
        }
        String event = words[0].toLowerCase(Locale.ROOT);
        return switch (event) {
            case "enter" -> new Trigger(TriggerKind.ENTER, "", 0);
            case "alldead" -> new Trigger(TriggerKind.ALLDEAD, "", 0);
            case "lever", "talked", "bossdead" -> {
                need(words, 2, event + " <" + (event.equals("lever") ? "tag" : "group") + ">");
                yield new Trigger(TriggerKind.valueOf(event.toUpperCase(Locale.ROOT)), words[1], 0);
            }
            case "after", "remaining", "boss" -> {
                need(words, 3, event + (event.equals("after") ? " <rule> <seconds>" : event.equals("boss") ? " <group> <percent>" : " <group> <n>"));
                yield new Trigger(TriggerKind.valueOf(event.toUpperCase(Locale.ROOT)), words[1], number(words[2].replace("%", "")));
            }
            default -> throw new ParseException("Unknown event \"" + words[0] + "\". Events: enter, lever, talked, after, boss, remaining, alldead, bossdead.");
        };
    }

    private static Action parseAction(String part) throws ParseException {
        String[] words = part.split("\\s+", 2);
        String kind = words[0].toLowerCase(Locale.ROOT);
        String rest = words.length > 1 ? words[1].trim() : "";
        return switch (kind) {
            case "resetonleave" -> new Action(ActionKind.RESETONLEAVE, "");
            case "flip", "spawn", "npc", "say" -> {
                if (rest.isEmpty()) {
                    throw new ParseException("\"" + kind + "\" needs " + (kind.equals("say") ? "some text" : kind.equals("flip") ? "a lever tag" : "a group") + ".");
                }
                if (!kind.equals("say") && rest.contains(" ")) {
                    throw new ParseException("\"" + kind + " " + rest + "\" -- one " + (kind.equals("flip") ? "tag" : "group") + " per action; separate actions with commas.");
                }
                yield new Action(ActionKind.valueOf(kind.toUpperCase(Locale.ROOT)), rest);
            }
            default -> throw new ParseException("Unknown action \"" + words[0] + "\". Actions: flip, spawn, npc, say, resetonleave.");
        };
    }

    private static void need(String[] words, int count, String usage) throws ParseException {
        if (words.length < count) {
            throw new ParseException("Usage: " + usage);
        }
    }

    private static int number(String s) throws ParseException {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new ParseException("\"" + s + "\" isn't a whole number.");
        }
    }

    private static int indexOfWord(String text, String word) {
        String lower = text.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int at = lower.indexOf(word, from);
            if (at < 0) {
                return -1;
            }
            boolean startOk = at == 0 || Character.isWhitespace(lower.charAt(at - 1));
            boolean endOk = at + word.length() == lower.length() || Character.isWhitespace(lower.charAt(at + word.length()));
            if (startOk && endOk) {
                return at;
            }
            from = at + 1;
        }
    }
}
