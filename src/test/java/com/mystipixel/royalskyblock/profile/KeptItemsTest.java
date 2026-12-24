package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

// Items that belong to the player, not the profile, must come through a switch exactly once.
class KeptItemsTest {

    private static final Predicate<String> TAGGED = item -> item != null && item.startsWith("menu");
    private static final int[] NONE = {};

    @Test
    void aTaggedItemStaysInItsSlot() {
        String[] restored = {"stone", null, null};
        List<String> displaced = PlayerStateService.keepWithPlayer(restored,
                new String[]{"dirt", "menu", null}, NONE, TAGGED);
        assertArrayEquals(new String[]{"stone", "menu", null}, restored);
        assertEquals(List.of(), displaced);
    }

    @Test
    void aTaggedItemWhoseSlotIsUsedIsHandedBackOnce() {
        String[] restored = {"stone", "sword"};
        List<String> displaced = PlayerStateService.keepWithPlayer(restored,
                new String[]{null, "menu"}, NONE, TAGGED);
        assertArrayEquals(new String[]{"stone", "sword"}, restored);
        assertEquals(List.of("menu"), displaced);
    }

    @Test
    void aTaggedItemInAManagedSlotIsNotCopied() {
        String[] restored = {null, null};
        List<String> displaced = PlayerStateService.keepWithPlayer(restored,
                new String[]{null, "menu"}, new int[]{1}, TAGGED);
        assertArrayEquals(new String[]{null, "menu"}, restored);
        assertEquals(List.of(), displaced);
    }

    @Test
    void aTaggedItemSavedByAnOlderVersionIsNotRestoredNextToTheCarriedOne() {
        String[] restored = {"stone", "menu"};
        List<String> displaced = PlayerStateService.keepWithPlayer(restored,
                new String[]{null, "menu"}, NONE, TAGGED);
        assertArrayEquals(new String[]{"stone", "menu"}, restored);
        assertEquals(List.of(), displaced);
    }

    @Test
    void otherCarriedItemsNeverCrossOver() {
        String[] restored = {null, null};
        List<String> displaced = PlayerStateService.keepWithPlayer(restored,
                new String[]{"diamond", "gold"}, NONE, TAGGED);
        assertArrayEquals(new String[]{null, null}, restored);
        assertEquals(List.of(), displaced);
    }

    @Test
    void aManagedSlotKeepsItsLiveContentsAsBefore() {
        String[] restored = {"stone", "old"};
        PlayerStateService.keepWithPlayer(restored, new String[]{null, "clock"}, new int[]{1}, TAGGED);
        assertArrayEquals(new String[]{"stone", "clock"}, restored);
    }
}
