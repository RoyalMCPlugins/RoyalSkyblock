package com.mystipixel.royalskyblock.profile;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@link ProfileNotes} of the profile each online player carries now, captured with every save of it. Changed
 * on the main thread, read from any.
 */
final class CarriedNotes {

    private record Carried(UUID profileId, Map<String, String> notes) {
    }

    private final Map<UUID, Carried> byPlayer = new ConcurrentHashMap<>();

    /** The player was given {@code profileId}'s inventory, stored with these notes. */
    void loaded(UUID player, UUID profileId, Map<String, String> notes) {
        byPlayer.put(player, new Carried(profileId, notes));
    }

    void forget(UUID player) {
        byPlayer.remove(player);
    }

    /** Blank if there is no such note, null if the player doesn't carry that profile. */
    @Nullable String get(UUID player, UUID profileId, String key) {
        Carried now = byPlayer.get(player);
        return now == null || !now.profileId().equals(profileId) ? null : now.notes().getOrDefault(key, "");
    }

    /** False if the player doesn't carry that profile or the note does not fit. */
    boolean set(UUID player, UUID profileId, String key, @Nullable String value) {
        Carried now = byPlayer.get(player);
        if (now == null || !now.profileId().equals(profileId) || !ProfileNotes.valid(key, value)) {
            return false;
        }
        Map<String, String> notes = new HashMap<>(now.notes());
        if (value == null || value.isEmpty()) {
            notes.remove(key);
        } else {
            notes.put(key, value);
        }
        byPlayer.put(player, new Carried(profileId, Map.copyOf(notes)));
        return true;
    }

    /** What to store with a save. A profile seeded with what the player carries was never loaded: it starts empty. */
    Map<String, String> toSave(UUID player, UUID profileId) {
        Carried now = byPlayer.get(player);
        if (now == null || !now.profileId().equals(profileId)) {
            now = new Carried(profileId, Map.of());
            byPlayer.put(player, now);
        }
        return now.notes();
    }
}
