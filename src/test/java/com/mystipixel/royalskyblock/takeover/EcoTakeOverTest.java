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
    private static final String COINS = PretendEco.COINS;
    private static final String LEVEL = PretendEco.LEVEL;
    private static final String LOCAL = PretendEco.LOCAL;

    private final PretendEco eco = new PretendEco();
    private final Storage storage = mock(Storage.class);
    private final Map<UUID, TakeOver> records = new HashMap<>();
    private final List<UUID> ready = new ArrayList<>();
    private boolean automatic = true;

    @BeforeEach
    void setUp() {
        eco.lateFor = id -> !id.equals(PLAYER);
        when(storage.findTakeOver(any())).thenAnswer(call -> records.get(call.<UUID>getArgument(0)));
        when(storage.addTakeOver(any())).thenAnswer(call -> {
            eco.step();
            TakeOver added = call.getArgument(0);
            records.putIfAbsent(added.player(), added);
            return records.get(added.player());
        });
        org.mockito.Mockito.doAnswer(call -> {
            eco.step();
            TakeOver changed = call.getArgument(0);
            return records.replace(changed.player(), changed);
        }).when(storage).updateTakeOver(any());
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
            assertThrows(PretendEco.Crash.class, () -> login("a", true));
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
        assertTrue(records.get(PLAYER).moved().get(COINS).left());
        assertFalse(records.get(PLAYER).moved().get(LEVEL).left());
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
