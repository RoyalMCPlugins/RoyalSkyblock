package com.mystipixel.royalskyblock.takeover;

import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * eco data on its way from a player's own id to a profile they may be using already, see {@link EcoMoves}. One per
 * player; gone once everything has arrived.
 *
 * @param server the server that asked for it, and the only one that can reach the values it keeps locally
 * @param writer the server that last wrote, and may still be at it if it stopped
 * @param steps  by key
 * @param at     when it was last stored, in epoch milliseconds
 */
public record EcoMove(UUID player, UUID profile, String server, String writer, Map<String, Step> steps, long at) {

    public EcoMove {
        steps = Collections.unmodifiableMap(new LinkedHashMap<>(steps));
    }

    public enum State {
        /** asked for by staff, nothing done */
        WANTED,
        /** the profile holds {@code before} or {@code after}; the player's own value is untouched */
        WRITING,
        /** the profile has it; the player's own value is to be emptied */
        ARRIVED,
        /** something else changed one of the two values meanwhile: left to staff */
        UNCLEAR,
        /**
         * done, but the player's own value had grown by the time it was to be emptied. It stayed there, and still has
         * {@code moved} in it
         */
        LEFT
    }

    public enum Mode {
        /** only where the profile has nothing */
        FILL, ADD, REPLACE
    }

    /**
     * Values as {@link ValueText}; empty while {@link State#WANTED}.
     *
     * @param own    what the player's own id has
     * @param moved  how much of it a profile has already, a plain number
     * @param before what the profile has, empty for nothing
     * @param after  what it is to have
     */
    public record Step(State state, Mode mode, String own, String moved, String before, String after) {

        static Step wanted(Mode mode, String moved) {
            return new Step(State.WANTED, mode, "", moved, "", "");
        }

        /** Whether a login still has to do something about it, or staff. */
        public boolean open() {
            return state != State.LEFT;
        }

        /** How much of the own value doesn't go to the profile, a plain number. */
        String less() {
            return mode == Mode.REPLACE ? "0" : moved;   // what the profile has makes way for all of it
        }

        Step as(State next) {
            return new Step(next, mode, own, moved, before, after);
        }
    }

    /** Whether it is only asked for so far. */
    public boolean wanted() {
        return steps.values().stream().anyMatch(s -> s.state() == State.WANTED);
    }

    /** {@link #steps} as one text column. */
    public String stepsText() {
        return steps.entrySet().stream().map(e -> {
            Step s = e.getValue();
            return String.join(" ", e.getKey(), s.state().name(), s.mode().name(), encode(s.own()), encode(s.moved()),
                    encode(s.before()), encode(s.after()));
        }).collect(Collectors.joining("\n"));
    }

    /** From the stored columns. Throws {@link IllegalArgumentException} for a text it can't read. */
    public static EcoMove read(UUID player, UUID profile, String server, String writer, @Nullable String steps,
                               long at) {
        Map<String, Step> out = new LinkedHashMap<>();
        for (String line : steps == null || steps.isEmpty() ? new String[0] : steps.split("\n")) {
            String[] parts = line.split(" ", -1);
            if (parts.length != 7) {
                throw new IllegalArgumentException("not a stored step: " + line);
            }
            out.put(parts[0], new Step(State.valueOf(parts[1]), Mode.valueOf(parts[2]), decode(parts[3]),
                    decode(parts[4]), decode(parts[5]), decode(parts[6])));
        }
        return new EcoMove(player, profile, server, writer, out, at);
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String text) {
        return new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
    }
}
