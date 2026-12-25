package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A note must only ever be read from, and saved with, the profile it was set on.
class CarriedNotesTest {

    private final CarriedNotes notes = new CarriedNotes();
    private final UUID player = UUID.randomUUID();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();

    @Test
    void aNoteStaysWithItsProfileThroughASwitch() {
        notes.loaded(player, first, Map.of("test:a", "1"));
        assertTrue(notes.set(player, first, "test:b", "2"));
        assertEquals(Map.of("test:a", "1", "test:b", "2"), notes.toSave(player, first));

        notes.loaded(player, second, Map.of());
        assertNull(notes.get(player, first, "test:b"));
        assertFalse(notes.set(player, first, "test:b", "3"));
        assertEquals("", notes.get(player, second, "test:b"));
        assertEquals(Map.of(), notes.toSave(player, second));
    }

    @Test
    void savedNotesDoNotChangeAfterwards() {
        notes.loaded(player, first, Map.of());
        notes.set(player, first, "test:a", "1");
        Map<String, String> saved = notes.toSave(player, first);
        notes.set(player, first, "test:a", null);
        assertEquals(Map.of("test:a", "1"), saved);
        assertEquals("", notes.get(player, first, "test:a"));
    }

    @Test
    void nothingIsKeptWithoutALoadedProfile() {
        assertFalse(notes.set(player, first, "test:a", "1"));
        assertNull(notes.get(player, first, "test:a"));
        assertNull(notes.toSave(player, first), "the stored notes must stay as they are");
        notes.loaded(player, first, Map.of("test:a", "1"));
        notes.forget(player);
        assertNull(notes.get(player, first, "test:a"));
    }

    @Test
    void onlyNotesThatSurviveStorageAreAccepted() {
        notes.loaded(player, first, Map.of());
        assertFalse(notes.set(player, first, "Has Spaces", "1"));
        assertFalse(notes.set(player, first, "test:a", "two\nlines"));
        assertFalse(notes.set(player, first, "test:a", "x".repeat(ProfileNotes.MAX_VALUE + 1)));
        Map<String, String> kept = Map.of("test:a", "one two=3", "test:b", "ü");
        assertEquals(kept, ProfileNotes.decode(ProfileNotes.encode(kept)));
        assertEquals(Map.of(), ProfileNotes.decode(ProfileNotes.encode(Map.of())));
        String long1 = "x".repeat(ProfileNotes.MAX_VALUE);
        for (int i = 0; i < 7; i++) {
            assertTrue(notes.set(player, first, "test:" + i, long1));
        }
        assertFalse(notes.set(player, first, "test:7", long1), "would not fit the column");
    }
}
