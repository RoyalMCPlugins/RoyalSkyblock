package com.mystipixel.royalskyblock.takeover;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** eco's stored values, as {@link EcoTakeOver} needs them. An id is a player's own or that of a profile's data. */
public interface PlayerValues {

    /**
     * @param raw  as eco reads and writes it
     * @param text see {@link ValueText}
     */
    record Value(Object raw, String text) {
    }

    /** The keys eco knows on this server right now, without this plugin's own. */
    Set<String> keys();

    /** Whether eco keeps this key on this server only. */
    boolean local(String key);

    /**
     * What the database holds for the id, without values that are the key's default. Never from memory, and a
     * read that fails throws instead of looking like no value.
     */
    Map<String, Value> stored(UUID id) throws Exception;

    void write(UUID id, String key, Object value) throws Exception;

    /** Sets the value if it still is {@code text}; an empty text stands for the default. Else writes nothing. */
    void change(UUID id, String key, String text, Object value) throws Exception;

    /** Sets the value back to its default if it still is {@code text}. Else writes nothing. */
    void empty(UUID id, String key, String text) throws Exception;

    /** Has eco finish what it still wants to write for the id; false when that takes longer than {@code max}. */
    boolean settle(UUID id, Duration max) throws Exception;

    /** Has eco bring over what it still has of this player in its old file, if it is in the middle of that. */
    void finishEcoMigration(UUID player) throws Exception;

    /** Drops the id from eco's memory. */
    void forget(UUID id) throws Exception;
}
