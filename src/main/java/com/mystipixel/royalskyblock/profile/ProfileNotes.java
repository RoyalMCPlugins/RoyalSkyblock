package com.mystipixel.royalskyblock.profile;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Small values other plugins keep with a player's saved inventory. They are part of the same row, so what a note
 * says always matches the items stored next to it, also after a crash. Stored as one {@code key<TAB>value} line each.
 */
public final class ProfileNotes {

    public static final int MAX_VALUE = 8192;
    /** For all notes of a profile: a MySQL TEXT column ends at 65,535 bytes, and the save would fail with it. */
    public static final int MAX_BYTES = 60_000;
    private static final Pattern KEY = Pattern.compile("[a-z0-9_.:-]{1,64}");

    private ProfileNotes() {
    }

    /** Whether a note can be stored: a short lower-case key, and a value on one line without tabs. */
    public static boolean valid(@Nullable String key, @Nullable String value) {
        return key != null && KEY.matcher(key).matches()
                && (value == null || value.length() <= MAX_VALUE && value.chars().noneMatch(Character::isISOControl));
    }

    /** Null for null, which leaves what is stored as it is. */
    public static @Nullable String encode(@Nullable Map<String, String> notes) {
        if (notes == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        new TreeMap<>(notes).forEach((key, value) -> out.append(key).append('\t').append(value).append('\n'));
        return out.toString();
    }

    public static Map<String, String> decode(@Nullable String stored) {
        if (stored == null || stored.isBlank()) {
            return Map.of();
        }
        Map<String, String> notes = new TreeMap<>();
        for (String line : stored.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) {
                notes.put(line.substring(0, tab), line.substring(tab + 1));
            }
        }
        return Map.copyOf(notes);
    }
}
