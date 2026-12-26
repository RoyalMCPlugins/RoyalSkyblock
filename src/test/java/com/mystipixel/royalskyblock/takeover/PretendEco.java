package com.mystipixel.royalskyblock.takeover;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** eco's database for tests. Writes are there at once, as after a wait, unless told otherwise. */
final class PretendEco implements PlayerValues {

    static final String COINS = "ecobits:coins";
    static final String LEVEL = "ecoskills:mining";
    static final String LOCAL = "ecocrates:local_keys";

    // a crash: nothing after it runs, and nothing may catch it
    static final class Crash extends Error {
    }

    final Map<UUID, Map<String, Object>> rows = new HashMap<>();
    final Set<String> keys = new HashSet<>(Set.of(COINS, LEVEL, LOCAL));
    final Set<String> drops = new HashSet<>();   // writes eco gives up on
    int crashAfter = Integer.MAX_VALUE;
    int steps;
    boolean readsFail;
    boolean slow;
    int settleFails;
    java.util.function.Predicate<UUID> lateFor = id -> true;   // whom settleFails is for
    Runnable onRead = () -> { };

    // as eco's own objects are: only eco's side knows their text
    record Blob(String content) {
    }

    private static String text(Object value) {
        return value instanceof Blob blob ? "{" + blob.content() + "}" : ValueText.of(value);
    }

    void step() {
        if (steps++ >= crashAfter) {
            throw new Crash();
        }
    }

    Object of(UUID id, String key) {
        return rows.getOrDefault(id, Map.of()).getOrDefault(key, 0);
    }

    void put(UUID id, String key, Object value) {
        rows.computeIfAbsent(id, x -> new TreeMap<>()).put(key, value);
    }

    @Override
    public Set<String> keys() {
        return keys;
    }

    @Override
    public boolean local(String key) {
        return key.equals(LOCAL);
    }

    @Override
    public Map<String, Value> stored(UUID id) throws Exception {
        step();
        onRead.run();
        if (readsFail) {
            throw new java.sql.SQLException("down");
        }
        Map<String, Value> out = new TreeMap<>();
        rows.getOrDefault(id, Map.of()).forEach((key, value) -> {
            if (keys.contains(key) && !text(value).equals("n0")) {
                out.put(key, new Value(value, text(value)));
            }
        });
        return out;
    }

    @Override
    public void write(UUID id, String key, Object value) {
        step();
        if (!drops.contains(key)) {
            put(id, key, value);
        }
    }

    @Override
    public void change(UUID id, String key, String text, Object value) {
        step();
        String now = text(of(id, key));
        if ((now.equals("n0") ? "" : now).equals(text) && !drops.contains(key)) {
            put(id, key, value);
        }
    }

    @Override
    public void empty(UUID id, String key, String text) {
        step();
        if (text(of(id, key)).equals(text)) {
            put(id, key, 0);
        }
    }

    @Override
    public boolean settle(UUID id, Duration max) {
        step();
        return !slow && (!lateFor.test(id) || settleFails-- <= 0);
    }

    @Override
    public void finishEcoMigration(UUID player) {
        step();
    }

    @Override
    public void forget(UUID id) {
    }
}
