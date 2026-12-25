package com.mystipixel.royalskyblock.takeover;

import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// The move of a new player's old eco data, stopped at every step it can stop at.
class EcoTakeOverTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final String COINS = "ecobits:coins";
    private static final String LEVEL = "ecoskills:mining";
    private static final String LOCAL = "ecocrates:local_keys";

    // a crash: nothing after it runs, and nothing may catch it
    private static final class Crash extends Error {
    }

    // eco's database. Writes are there at once, as after a wait, unless told otherwise.
    private static final class Database implements PlayerValues {
        final Map<UUID, Map<String, Object>> rows = new HashMap<>();
        final Set<String> keys = new HashSet<>(Set.of(COINS, LEVEL, LOCAL));
        final Set<String> drops = new HashSet<>();   // writes eco gives up on
        int crashAfter = Integer.MAX_VALUE;
        int steps;
        boolean readsFail;
        boolean slow;
        int settleFails;   // for a profile's data only
        Runnable onRead = () -> { };

        private void step() {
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
                if (keys.contains(key) && !ValueText.of(value).equals("n0")) {
                    out.put(key, new Value(value, ValueText.of(value)));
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
        public void empty(UUID id, String key, String text) {
            step();
            if (ValueText.of(of(id, key)).equals(text)) {
                put(id, key, 0);
            }
        }

        @Override
        public boolean settle(UUID id, Duration max) {
            step();
            return !slow && (id.equals(PLAYER) || settleFails-- <= 0);
        }

        @Override
        public void finishEcoMigration(UUID player) {
            step();
        }

        @Override
        public void forget(UUID id) {
        }
    }

    private final Database eco = new Database();
    private final Storage storage = mock(Storage.class);
    private final Map<UUID, TakeOver> records = new HashMap<>();
    private final List<UUID> ready = new ArrayList<>();
    private boolean automatic = true;

    @BeforeEach
    void setUp() {
        when(storage.findTakeOver(any())).thenAnswer(call -> records.get(call.<UUID>getArgument(0)));
        when(storage.addTakeOver(any())).thenAnswer(call -> {
            eco.step();
            TakeOver added = call.getArgument(0);
            records.putIfAbsent(added.player(), added);
            return records.get(added.player());
        });
        org.mockito.Mockito.doAnswer(call -> {
            eco.step();
            return records.computeIfPresent(call.getArgument(0), (id, r) ->
                    new TakeOver(id, r.profile(), r.server(), r.moved(), r.plugins(), true));
        }).when(storage).finishTakeOver(any());
        eco.put(PLAYER, COINS, 100.0);
        eco.put(PLAYER, LEVEL, 7);
    }

    private EcoTakeOver server(String id) {
        return new EcoTakeOver(eco, storage, () -> automatic, id, Logger.getLogger("rsb-test"));
    }

    private TakeOver login(String server, boolean first) {
        return server(server).beforeLogin(PLAYER, first, ready::add);
    }

    private void assertMoved(TakeOver moved) {
        UUID target = EcoProfileBridge.shadowUuid(PLAYER, moved.profile());
        assertEquals(100.0, eco.of(target, COINS));
        assertEquals(7, eco.of(target, LEVEL));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertEquals(0, eco.of(PLAYER, LEVEL));
        assertTrue(records.get(PLAYER).done());
    }

    @Test
    void movesEverythingOnce() {
        TakeOver moved = login("a", true);
        assertMoved(moved);
        int steps = eco.steps;
        assertEquals(moved.profile(), login("a", true).profile());
        assertEquals(steps, eco.steps, "a second login changes nothing");
    }

    @Test
    void aCrashAtAnyStepIsMadeGoodByTheNextLogin() {
        login("a", true);
        int all = eco.steps;
        assertTrue(all > 8);
        for (int step = 0; step < all; step++) {
            eco.rows.clear();
            records.clear();
            eco.put(PLAYER, COINS, 100.0);
            eco.put(PLAYER, LEVEL, 7);
            eco.steps = 0;
            eco.crashAfter = step;
            assertThrows(Crash.class, () -> login("a", true));
            if (!records.containsKey(PLAYER)) {
                assertEquals(100.0, eco.of(PLAYER, COINS), "nothing is taken before the record, step " + step);
            }
            eco.crashAfter = Integer.MAX_VALUE;
            assertMoved(login("a", true));
        }
    }

    @Test
    void aFailedReadRefusesTheLoginInsteadOfLookingEmpty() {
        eco.readsFail = true;
        assertThrows(StorageException.class, () -> login("a", true));
        assertTrue(records.isEmpty());
        eco.readsFail = false;
        assertMoved(login("a", true));
    }

    @Test
    void anAttemptThatGaveUpNeverSharesItsProfile() {
        eco.slow = true;
        assertThrows(StorageException.class, () -> login("a", true));
        eco.slow = false;
        // ids the first attempt could still write to
        eco.settleFails = 1;
        assertThrows(StorageException.class, () -> login("a", true));
        Set<UUID> abandoned = new HashSet<>(eco.rows.keySet());
        abandoned.remove(PLAYER);
        assertEquals(1, abandoned.size());
        TakeOver moved = login("a", true);
        assertFalse(abandoned.contains(EcoProfileBridge.shadowUuid(PLAYER, moved.profile())));
        assertMoved(moved);
    }

    @Test
    void ofTwoServersOnlyOneCounts() {
        TakeOver[] other = {null};
        eco.onRead = () -> {
            eco.onRead = () -> { };
            other[0] = login("b", true);   // done completely while a has just begun
        };
        TakeOver mine = login("a", true);
        assertEquals(other[0].profile(), mine.profile());
        assertMoved(mine);
    }

    @Test
    void aValueEcoCanNotSaveStaysAndDoesNotLockThePlayerOut() {
        eco.drops.add(LEVEL);
        TakeOver moved = login("a", true);
        UUID target = EcoProfileBridge.shadowUuid(PLAYER, moved.profile());
        assertEquals(100.0, eco.of(target, COINS));
        assertEquals(7, eco.of(PLAYER, LEVEL));
        assertFalse(moved.moved().containsKey(LEVEL));
    }

    @Test
    void whatWasPaidMeanwhileIsNotEmptied() {
        records.put(PLAYER, new TakeOver(PLAYER, UUID.randomUUID(), "a", Map.of(COINS, new TakeOver.Moved(ValueText.of(100), false),
                LEVEL, new TakeOver.Moved("n7", false)), Set.of("ecobits", "ecoskills"), false));
        eco.put(PLAYER, COINS, 150.0);
        login("a", false);
        assertEquals(150.0, eco.of(PLAYER, COINS));
        assertEquals(0, eco.of(PLAYER, LEVEL));
        assertTrue(records.get(PLAYER).done());
    }

    @Test
    void localValuesAreEmptiedOnlyWhereTheyAre() {
        eco.put(PLAYER, LOCAL, 3);
        TakeOver record = new TakeOver(PLAYER, UUID.randomUUID(), "a",
                Map.of(LOCAL, new TakeOver.Moved("n3", true)), Set.of("ecocrates"), false);
        records.put(PLAYER, record);
        login("b", false);
        assertEquals(3, eco.of(PLAYER, LOCAL));
        assertFalse(records.get(PLAYER).done());
        login("a", false);
        assertEquals(0, eco.of(PLAYER, LOCAL));
        assertTrue(records.get(PLAYER).done());
    }

    @Test
    void aPluginThatIsOffKeepsTheRecordOpen() {
        records.put(PLAYER, new TakeOver(PLAYER, UUID.randomUUID(), "a",
                Map.of(COINS, new TakeOver.Moved(ValueText.of(100), false)), Set.of("ecobits"), false));
        eco.keys.remove(COINS);
        login("a", false);
        assertFalse(records.get(PLAYER).done());
        eco.keys.add(COINS);
        login("a", false);
        assertEquals(0, eco.of(PLAYER, COINS));
        assertTrue(records.get(PLAYER).done());
    }

    @Test
    void onlyForPlayersWithoutAProfileAndWhereItIsAllowed() {
        assertNull(login("a", false));
        automatic = false;
        assertNull(login("a", true));
        assertEquals(100.0, eco.of(PLAYER, COINS));
        assertTrue(records.isEmpty());
    }

    @Test
    void aNewPlayerWithNothingLeavesNothingBehind() {
        eco.rows.clear();
        assertNull(login("a", true));
        assertTrue(eco.rows.isEmpty());
        assertTrue(records.isEmpty());
        assertTrue(ready.isEmpty());
    }

    @Test
    void nothingIsRecordedWhileEcoCanNotWriteAtAll() {
        eco.drops.addAll(eco.keys);
        assertThrows(StorageException.class, () -> login("a", true));
        assertTrue(records.isEmpty());
        eco.drops.clear();
        assertMoved(login("a", true));
    }

    @Test
    void paymentsReachTheProfileBeforeTheirOwnDataIsEmptied() {
        server("a").beforeLogin(PLAYER, true, profile -> {
            assertEquals(records.get(PLAYER).profile(), profile);
            assertEquals(100.0, eco.of(PLAYER, COINS));
            ready.add(profile);
        });
        assertEquals(1, ready.size());
    }
}
