package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// A note of a profile the player isn't on: what the database holds, or no answer.
class StoredNoteTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();
    private static final String KEY = "garden:seq";

    private final RoyalSkyblockPlugin plugin = mock(RoyalSkyblockPlugin.class, Mockito.RETURNS_DEEP_STUBS);
    private final Storage storage = mock(Storage.class);
    private final Queue<Runnable> queued = new ArrayDeque<>();
    private PlayerStateService state;

    @BeforeEach
    void setUp() {
        doAnswer(call -> queued.add(call.getArgument(0))).when(plugin).writeAsync(any());
        state = new PlayerStateService(plugin, storage);
        when(storage.getStoredNotes(PROFILE, PLAYER)).thenReturn(Map.of(KEY, "7"));
    }

    @Test
    void theNoteBlankAndNoRowAreTold() {
        assertEquals("7", state.storedNote(PLAYER, PROFILE, KEY));
        assertEquals("", state.storedNote(PLAYER, PROFILE, "garden:other"));
        when(storage.getStoredNotes(PROFILE, PLAYER)).thenReturn(null);
        assertNull(state.storedNote(PLAYER, PROFILE, KEY));
    }

    @Test
    void anOlderNoteIsNeverGivenForANewerSave() {
        state.rows().saveLater(PROFILE, PLAYER, ProfileData.fresh());
        assertThrows(StorageException.class, () -> state.storedNote(PLAYER, PROFILE, KEY), "not written yet");

        when(storage.saveProfileData(any(), any(), any())).thenReturn(false);
        queued.remove().run();
        assertThrows(StorageException.class, () -> state.storedNote(PLAYER, PROFILE, KEY), "its write failed");

        when(storage.saveProfileData(any(), any(), any())).thenReturn(true);
        state.rows().writeFailed(PLAYER);
        assertEquals("7", state.storedNote(PLAYER, PROFILE, KEY));
    }

    @Test
    void aFailedReadIsNoAnswer() {
        when(storage.getStoredNotes(PROFILE, PLAYER)).thenThrow(new StorageException("down", null));
        assertThrows(StorageException.class, () -> state.storedNote(PLAYER, PROFILE, KEY));
    }
}
