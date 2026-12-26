package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SetAsideItemsTest {

    private static final class Stack {
        final String type;
        int amount;

        Stack(String type, int amount) {
            this.type = type;
            this.amount = amount;
        }
    }

    private static List<String> without(List<Stack> carried, List<Stack> held) {
        return SetAsideItems.without(new ArrayList<>(carried), held, (a, b) -> a.type.equals(b.type), s -> s.amount,
                (s, amount) -> s.amount = amount).stream().map(s -> s.amount + " " + s.type).toList();
    }

    @Test
    void onlyWhatTheProfileDoesNotHoldIsPutAside() {
        List<Stack> held = List.of(new Stack("sword", 1), new Stack("dirt", 40), new Stack("dirt", 10));

        assertEquals(List.of(), without(List.of(new Stack("dirt", 50), new Stack("sword", 1)), held));
        assertEquals(List.of("14 dirt", "1 sword", "3 bread"), without(List.of(new Stack("dirt", 64),
                new Stack("sword", 1), new Stack("sword", 1), new Stack("bread", 3)), held));
        assertEquals(List.of("5 dirt"), without(List.of(new Stack("dirt", 5)), List.of()));
    }

    @Test
    void aServerThatLastSawThemBeforeTheirFirstProfileStillHasTheirOldThings() {
        assertTrue(SetAsideItems.lastHereBefore(1000, 2000));
        assertFalse(SetAsideItems.lastHereBefore(3000, 2000));   // was here with a profile
        assertFalse(SetAsideItems.lastHereBefore(0, 2000));      // never here
        assertFalse(SetAsideItems.lastHereBefore(1000, 0));
    }

    @Test
    void onlyPlayTimeTheNoteDoesNotKnowCounts() {
        assertFalse(SetAsideItems.playedWithout(null, 100_000));   // the first join since there is a note
        assertFalse(SetAsideItems.playedWithout(5000, 5020));
        assertFalse(SetAsideItems.playedWithout(5000, 0));         // the server doesn't keep statistics
        assertTrue(SetAsideItems.playedWithout(5000, 6200));
    }
}
