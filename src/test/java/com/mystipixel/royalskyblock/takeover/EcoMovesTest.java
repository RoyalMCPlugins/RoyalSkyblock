package com.mystipixel.royalskyblock.takeover;

import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import com.mystipixel.royalskyblock.takeover.EcoMove.Mode;
import com.mystipixel.royalskyblock.takeover.EcoMove.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EcoMovesTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();
    private static final UUID TARGET = EcoProfileBridge.shadowUuid(PLAYER, PROFILE);
    private static final String COINS = PretendEco.COINS;
    private static final String LEVEL = PretendEco.LEVEL;
    private static final String LOCAL = PretendEco.LOCAL;

    private final PretendEco eco = new PretendEco();
    private final Storage storage = mock(Storage.class);
    private final Map<UUID, EcoMove> moves = new HashMap<>();
    private TakeOver first;
    private boolean usable = true;
    private boolean start = true;

    @BeforeEach
    void setUp() {
        when(storage.findTakeOver(any())).thenAnswer(call -> first);
        when(storage.findEcoMove(any())).thenAnswer(call -> moves.get(call.<UUID>getArgument(0)));
        when(storage.saveEcoMove(any(), any())).thenAnswer(call -> {
            eco.step();
            EcoMove move = call.getArgument(0);
            if (!Objects.equals(moves.get(move.player()), call.getArgument(1))) {
                return false;
            }
            // as a database gives it back
            moves.put(move.player(), EcoMove.read(move.player(), move.profile(), move.server(), move.writer(),
                    move.stepsText(), move.at()));
            return true;
        });
        when(storage.deleteEcoMove(any())).thenAnswer(call -> {
            eco.step();
            EcoMove was = call.getArgument(0);
            return moves.remove(was.player(), was);
        });
        doAnswer(call -> {
            eco.step();
            first = call.getArgument(0);
            return null;
        }).when(storage).updateTakeOver(any());
        eco.put(PLAYER, COINS, 100.0);
    }

    private EcoMoves server(String id) {
        return new EcoMoves(eco, storage, () -> true, id, Logger.getLogger("rsb-test"));
    }

    private void login(String server) {
        server(server).beforeLogin(PLAYER, first, id -> usable && id.equals(PROFILE), start);
    }

    private void login() {
        login("a");
    }

    private void ask(Mode mode, String... keys) {
        assertTrue(server("a").ask(PLAYER, PROFILE, Set.of(keys), mode));
    }

    private static TakeOver took(String... plugins) {
        return new TakeOver(PLAYER, PROFILE, "a", Map.of(), Set.of(plugins), true);
    }

    @Test
    void aPluginThatWasOffFollowsOnce() {
        first = took("ecoskills", "ecocrates");
        login();
        assertEquals(100.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertTrue(moves.isEmpty());

        login();   // nothing left: not looked at again
        assertTrue(first.plugins().contains("ecobits"));
        eco.put(PLAYER, COINS, 30.0);   // earned in a start without this plugin
        login();
        assertEquals(100.0, eco.of(TARGET, COINS));
        assertEquals(30.0, eco.of(PLAYER, COINS));
    }

    @Test
    void nothingFollowsByItselfWhereItCouldBeWrong() {
        eco.put(TARGET, COINS, 5.0);
        first = took("ecoskills", "ecocrates");
        login();   // the profile has something
        assertEquals(5.0, eco.of(TARGET, COINS));
        assertTrue(first.plugins().contains("ecobits"));

        eco.put(TARGET, COINS, 0);
        first = took("ecoskills", "ecocrates", EcoMoves.COPIED);
        login();   // can be a copy
        first = null;
        login();   // had profiles before any of this
        first = took("ecoskills", "ecocrates");
        usable = false;
        login();   // the profile is gone
        assertEquals(0, eco.of(TARGET, COINS));
        assertEquals(100.0, eco.of(PLAYER, COINS));
    }

    @Test
    void staffCanAddReplaceOrFill() {
        eco.put(TARGET, COINS, 5.0);
        ask(Mode.ADD, COINS);
        login();
        assertEquals(105.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));

        eco.put(PLAYER, COINS, 7.0);
        ask(Mode.FILL, COINS);
        login();   // got something meanwhile, so nothing happens
        assertEquals(105.0, eco.of(TARGET, COINS));
        assertEquals(7.0, eco.of(PLAYER, COINS));

        ask(Mode.REPLACE, COINS);
        login();
        assertEquals(7.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertTrue(moves.isEmpty());
    }

    @Test
    void aCrashAtAnyStepNeitherDoublesNorLosesAnything() {
        for (Mode mode : new Mode[]{Mode.ADD, Mode.REPLACE}) {
            double wanted = mode == Mode.ADD ? 105.0 : 100.0;
            boolean finished = false;
            for (int stop = 0; !finished; stop++) {
                eco.rows.clear();
                moves.clear();
                eco.crashAfter = Integer.MAX_VALUE;
                eco.put(PLAYER, COINS, 100.0);
                eco.put(TARGET, COINS, 5.0);
                ask(mode, COINS);
                eco.steps = 0;
                eco.crashAfter = stop;
                try {
                    login();
                    finished = true;
                } catch (PretendEco.Crash crashed) {
                    eco.crashAfter = Integer.MAX_VALUE;
                    login();
                }
                assertEquals(wanted, eco.of(TARGET, COINS), mode + " stopped after " + stop);
                assertEquals(0, eco.of(PLAYER, COINS), mode + " stopped after " + stop);
                assertTrue(moves.isEmpty());
            }
        }
    }

    @Test
    void theyAreNotLetInWhileEcoMayStillWrite() {
        eco.put(TARGET, COINS, 5.0);
        ask(Mode.ADD, COINS);
        int[] settled = {0};
        eco.settleFails = 1;
        // the profile's third wait is the one after writing it
        eco.lateFor = id -> id.equals(TARGET) && ++settled[0] == 3;
        assertThrows(StorageException.class, this::login);
        assertEquals(State.WRITING, moves.get(PLAYER).steps().get(COINS).state());
        login();
        assertEquals(105.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
    }

    @Test
    void whatEcoCanNotSaveIsCalledOff() {
        ask(Mode.FILL, COINS);
        eco.drops.add(COINS);
        login();
        assertTrue(moves.isEmpty());
        assertEquals(100.0, eco.of(PLAYER, COINS));
        assertEquals(0, eco.of(TARGET, COINS));
    }

    @Test
    void aChangeInBetweenIsLeftToStaff() {
        eco.put(TARGET, COINS, 5.0);
        moves.put(PLAYER, new EcoMove(PLAYER, PROFILE, "a", "a", Map.of(COINS, new EcoMove.Step(State.WRITING, Mode.ADD,
                "n" + "1E+2", "0", "n5", ValueText.of(105))), 0));
        eco.put(TARGET, COINS, 9.0);   // paid while they were offline
        login();
        assertEquals(State.UNCLEAR, moves.get(PLAYER).steps().get(COINS).state());
        login();
        assertEquals(9.0, eco.of(TARGET, COINS));
        assertEquals(100.0, eco.of(PLAYER, COINS));
        assertFalse(server("a").ask(PLAYER, PROFILE, Set.of(COINS), Mode.ADD));
        assertTrue(server("a").cancel(PLAYER, false));
        ask(Mode.ADD, COINS);
        login();
        assertEquals(109.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
    }

    @Test
    void onlyTheServerThatWasAskedStartsAndAnotherOneWaitsBeforeItGoesOn() {
        ask(Mode.FILL, COINS);
        login("b");
        assertEquals(0, eco.of(TARGET, COINS));

        EcoMove.Step half = new EcoMove.Step(State.WRITING, Mode.FILL, ValueText.of(100), "0", "", ValueText.of(100));
        moves.put(PLAYER, new EcoMove(PLAYER, PROFILE, "a", "a", Map.of(COINS, half), System.currentTimeMillis()));
        assertThrows(StorageException.class, () -> login("b"));
        moves.put(PLAYER, new EcoMove(PLAYER, PROFILE, "a", "a", Map.of(COINS, half), 0));
        login("b");
        assertEquals(100.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
    }

    @Test
    void whatIsNotReachableHereWaitsForItsServer() {
        eco.put(PLAYER, LOCAL, 3);
        EcoMove.Step half = new EcoMove.Step(State.WRITING, Mode.FILL, "n3", "0", "", "n3");
        moves.put(PLAYER, new EcoMove(PLAYER, PROFILE, "a", "a", Map.of(LOCAL, half), 0));
        login("b");
        assertEquals(0, eco.of(TARGET, LOCAL));
        login("a");
        assertEquals(3, eco.of(TARGET, LOCAL));
        assertEquals(0, eco.of(PLAYER, LOCAL));
    }

    @Test
    void whatTheFirstProfileHasAlreadyIsNotAddedAgain() {
        // 100 went to the first profile, 50 were paid under the own id meanwhile
        first = new TakeOver(PLAYER, PROFILE, "a", Map.of(COINS, new TakeOver.Moved(ValueText.of(100), false, true)),
                Set.of("ecobits", "ecoskills", "ecocrates"), true);
        eco.put(PLAYER, COINS, 150.0);
        eco.put(TARGET, COINS, 100.0);
        ask(Mode.ADD, COINS);
        login();
        assertEquals(150.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertFalse(first.moved().get(COINS).left());

        // the own value only could not be emptied yet
        first = new TakeOver(PLAYER, PROFILE, "a", Map.of(COINS, new TakeOver.Moved(ValueText.of(100), false)),
                Set.of("ecobits"), false);
        eco.put(PLAYER, COINS, 100.0);
        ask(Mode.ADD, COINS);
        login();
        assertEquals(150.0, eco.of(TARGET, COINS));
        assertEquals(100.0, eco.of(PLAYER, COINS));
    }

    private void halfway(State state, long at) {
        moves.put(PLAYER, new EcoMove(PLAYER, PROFILE, "a", "a", Map.of(COINS, new EcoMove.Step(state, Mode.FILL,
                ValueText.of(100), "0", "", ValueText.of(100))), at));
    }

    @Test
    void whatWasStartedIsFinishedEvenWhenNothingNewMayStart() {
        start = false;
        ask(Mode.FILL, COINS);
        login();
        assertEquals(0, eco.of(TARGET, COINS));
        halfway(State.WRITING, 0);
        login("b");
        assertEquals(100.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
    }

    @Test
    void aServerThatTriesAgainIsWaitedForAgain() {
        halfway(State.WRITING, 0);
        eco.settleFails = 1;
        int[] settled = {0};
        eco.lateFor = id -> id.equals(TARGET) && ++settled[0] == 2;
        assertThrows(StorageException.class, () -> login("b"));   // may still write
        assertThrows(StorageException.class, () -> login("a"));
        assertEquals("b", moves.get(PLAYER).writer());
    }

    @Test
    void aValueThatGrewBeforeItWasEmptiedIsNotMovedTwice() {
        eco.put(TARGET, COINS, 100.0);
        halfway(State.ARRIVED, 0);
        eco.put(PLAYER, COINS, 130.0);   // a start without this plugin
        first = took("ecoskills", "ecocrates");
        login();
        assertEquals(State.LEFT, moves.get(PLAYER).steps().get(COINS).state());
        eco.put(TARGET, COINS, 0);       // spent
        login();
        login();
        assertEquals(0, eco.of(TARGET, COINS));

        ask(Mode.FILL, COINS);
        login();
        assertEquals(30.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertTrue(moves.isEmpty());
    }

    @Test
    void whatIsKnownOfAnEarlierMoveOutlivesARequestThatCouldNotBeDone() {
        eco.put(TARGET, COINS, 100.0);
        halfway(State.ARRIVED, 0);
        eco.put(PLAYER, COINS, 130.0);
        login();
        ask(Mode.FILL, COINS);
        login();   // the profile has something
        assertEquals(State.LEFT, moves.get(PLAYER).steps().get(COINS).state());
        assertEquals("1E+2", moves.get(PLAYER).steps().get(COINS).moved());
    }

    private void grewAfterItWasMoved() {
        eco.put(TARGET, COINS, 100.0);
        halfway(State.ARRIVED, 0);
        eco.put(PLAYER, COINS, 130.0);
        login();
        assertEquals(State.LEFT, moves.get(PLAYER).steps().get(COINS).state());
    }

    @Test
    void whatIsKnownOfAnEarlierMoveOutlivesCallingARequestOff() {
        grewAfterItWasMoved();
        ask(Mode.ADD, COINS);
        assertTrue(server("a").cancel(PLAYER, false));
        ask(Mode.ADD, COINS);
        login();
        assertEquals(130.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
    }

    @Test
    void whatIsKnownOfAnEarlierMoveOutlivesARequestThatDidTheRest() {
        grewAfterItWasMoved();
        eco.put(PLAYER, LEVEL, 7);
        ask(Mode.FILL, COINS, LEVEL);
        login();   // the profile has coins
        assertEquals(7, eco.of(TARGET, LEVEL));
        assertEquals("1E+2", moves.get(PLAYER).steps().get(COINS).moved());
    }

    @Test
    void replacingPutsAllOfItOnTheProfile() {
        grewAfterItWasMoved();
        ask(Mode.REPLACE, COINS);
        login();
        assertEquals(130.0, eco.of(TARGET, COINS));
        assertEquals(0, eco.of(PLAYER, COINS));
        assertTrue(moves.isEmpty());
    }

    @Test
    void whatStaffCalledOffHalfwayDoesNotStartAgainByItself() {
        first = took("ecoskills", "ecocrates");
        halfway(State.UNCLEAR, 0);
        assertTrue(server("a").cancel(PLAYER, false));
        login();
        assertEquals(0, eco.of(TARGET, COINS));
        assertEquals(100.0, eco.of(PLAYER, COINS));
    }

    @Test
    void nothingGoesToAProfileThatIsGone() {
        halfway(State.WRITING, 0);
        usable = false;
        login();
        assertEquals(0, eco.of(TARGET, COINS));
        assertEquals(100.0, eco.of(PLAYER, COINS));
        assertTrue(moves.isEmpty());
    }

    @Test
    void valuesOnlyEcoCanReadAreMovedToo() {
        PretendEco.Blob pets = new PretendEco.Blob("pets");
        eco.put(PLAYER, LEVEL, pets);
        ask(Mode.FILL, LEVEL);
        login();
        assertEquals(pets, eco.of(TARGET, LEVEL));
        assertEquals(0, eco.of(PLAYER, LEVEL));
        assertTrue(moves.isEmpty());
    }

    @Test
    void staffCanDropWhatCanNeverFinish() {
        halfway(State.WRITING, 0);
        eco.keys.remove(COINS);
        login();
        assertFalse(server("a").cancel(PLAYER, false));
        assertTrue(server("a").cancel(PLAYER, true));
        assertTrue(moves.isEmpty());
    }

    @Test
    void aFailedReadLeavesTheRequestAndLetsThemIn() {
        ask(Mode.FILL, COINS);
        eco.readsFail = true;
        login();
        assertEquals(State.WANTED, moves.get(PLAYER).steps().get(COINS).state());
        eco.readsFail = false;
        login();
        assertEquals(100.0, eco.of(TARGET, COINS));
    }

    @Test
    void theSumKeepsTheTypeAndRefusesWhatDoesNotFit() {
        assertEquals(12, EcoMoves.after(5, "0", 7));
        assertEquals(0.3, EcoMoves.after(0.1, "0", 0.2));
        assertEquals(50.0, EcoMoves.after(150.0, "1E+2", null));
        assertNull(EcoMoves.after(Integer.MAX_VALUE, "0", 1));
        assertNull(EcoMoves.after("text", "0", 1));
        assertNull(EcoMoves.after(100.0, "1E+2", null));
        assertEquals("text", EcoMoves.after("text", "0", null));
    }
}
