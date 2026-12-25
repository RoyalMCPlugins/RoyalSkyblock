package com.mystipixel.royalskyblock.network;

import com.mystipixel.royalskyblock.data.PlayerSessions;
import com.mystipixel.royalskyblock.data.SqlSettings;
import com.mystipixel.royalskyblock.data.SqlStorage;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.ProfileData;
import com.mystipixel.royalskyblock.profile.ProfileManager;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Two servers on one database and a player who changes between them. What they carry is one number (the level of
 * the saved row); after every case it must be in exactly one place, unchanged. This thread is the main thread of
 * both servers.
 */
@Timeout(60)
class PlayerSwitchesTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();

    @TempDir
    Path dir;

    private MockedStatic<Bukkit> bukkit;
    private final List<Server> servers = new ArrayList<>();
    // whom Bukkit.getPlayer finds: the server whose main thread this is right now
    private Server running;

    private final class Server {
        final Queue<Runnable> nextTick = new ConcurrentLinkedQueue<>();
        final ExecutorService database = Executors.newSingleThreadExecutor();
        // a permit for each job of the database thread
        final Semaphore mayWrite = new Semaphore(1_000_000);
        final SqlStorage storage;
        final PlayerSessions sessions;
        final PlayerSwitches switches;
        final Player body = mock(Player.class);
        boolean connected;
        boolean loaded;
        int carried;
        Reason busy;

        Server(String id) {
            YamlConfiguration config = new YamlConfiguration();
            storage = new SqlStorage(SqlSettings.fromConfig(config, id, dir.toFile()), Logger.getLogger("rsb-" + id));
            assertTrue(storage.connect());
            sessions = spy(storage.sessions());
            ProfileManager profiles = mock(ProfileManager.class);
            SwitchHost host = mock(SwitchHost.class);
            when(host.logger()).thenReturn(Logger.getLogger("rsb-" + id));
            when(host.profiles()).thenReturn(profiles);
            when(host.text(any())).thenAnswer(call -> ((Reason) call.getArgument(0)).key());
            doAnswer(call -> nextTick.add(call.getArgument(0))).when(host).onMain(any());
            doAnswer(call -> {
                Runnable write = call.getArgument(0);
                database.execute(() -> {
                    mayWrite.acquireUninterruptibly();
                    write.run();
                });
                return null;
            }).when(host).write(any());
            EcoStore eco = mock(EcoStore.class);
            try {
                when(eco.saved(any(), any())).thenReturn(true);
                when(eco.awaitSaved(any(), any(), any())).thenReturn(true);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            switches = new PlayerSwitches(host, sessions, eco);

            when(body.getUniqueId()).thenReturn(PLAYER);
            when(body.getName()).thenReturn("Player");
            when(body.isOnline()).thenAnswer(call -> connected);
            doAnswer(call -> {
                quit();
                return null;
            }).when(body).kick(any());
            when(profiles.loadedActiveProfileId(PLAYER)).thenAnswer(call ->
                    loaded && !switches.leaving(PLAYER) ? PROFILE : null);
            when(profiles.holdBack(any())).thenAnswer(call -> busy);
            when(profiles.tuckAway(any())).thenReturn(true);
            when(profiles.writeFailedSaves(any())).thenReturn(true);
            when(profiles.preload(any())).thenReturn(true);
            when(profiles.takeAll(any(), any(), any())).thenAnswer(call -> take());
            doAnswer(call -> {
                carried = ((ProfileData) call.getArgument(2)).expLevel();
                return null;
            }).when(profiles).giveBack(any(), any(), any());
            doAnswer(call -> {
                load();
                return null;
            }).when(profiles).handleJoin(any());
            switches.start();
            servers.add(this);
        }

        ProfileData take() {
            ProfileData data = new ProfileData(null, null, carried, 0f, 20, 20, 5f);
            carried = 0;
            return data;
        }

        void load() {
            loaded = switches.joined(PLAYER) != PlayerSwitches.Joined.NO;
            carried = loaded ? stored() : 0;
        }

        int stored() {
            ProfileData row = storage.getProfileData(PROFILE, PLAYER);
            return row == null ? 0 : row.expLevel();
        }

        CompletableFuture<String> login() {
            return CompletableFuture.supplyAsync(() -> switches.login(PLAYER));
        }

        void join() {
            connected = true;
            load();
        }

        CompletableFuture<Boolean> quit() {
            if (!connected) {
                return CompletableFuture.completedFuture(false);
            }
            boolean had = loaded && !switches.handedOver(PLAYER);
            connected = false;
            loaded = false;
            return switches.quit(PLAYER, had ? PROFILE : null, this::take);
        }

        void tick() {
            running = this;
            for (Runnable task; (task = nextTick.poll()) != null; ) {
                task.run();
            }
            switches.kickWhenCutOff();
            switches.tick();
        }
    }

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(PLAYER)).thenAnswer(call ->
                running != null && running.connected ? running.body : null);
    }

    @AfterEach
    void tearDown() {
        for (Server server : servers) {
            server.mayWrite.release(1_000);
            server.database.shutdown();
            server.switches.closing();
            server.switches.close();
            server.storage.close();
        }
        bukkit.close();
    }

    private void tickUntil(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            servers.forEach(Server::tick);
            Thread.sleep(5);
        }
    }

    // on the server, holding the number
    private Server playing(String id, int number) throws Exception {
        Server server = new Server(id);
        assertNull(server.login().get());
        server.join();
        server.carried = number;
        return server;
    }

    @Test
    void thePlayerArrivesWithWhatTheyHad() throws Exception {
        Server a = playing("a", 7);
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(login::isDone);
        assertNull(login.get());
        assertEquals(0, a.carried, "taken off them before anyone else could have it");
        assertTrue(a.switches.handedOver(PLAYER));
        a.quit();
        b.join();
        assertEquals(7, b.carried);

        b.carried = 9;
        login = a.login();
        tickUntil(login::isDone);
        assertNull(login.get());
        b.quit();
        a.join();
        assertEquals(9, a.carried, "and back");
    }

    @Test
    void theyGetItBackWhenTheNewServerDoesNotLetThemIn() throws Exception {
        Server a = playing("a", 7);
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(login::isDone);
        assertNull(login.get());
        b.switches.loginEnded(PLAYER);
        tickUntil(() -> !a.switches.leaving(PLAYER));
        assertTrue(a.loaded);
        assertEquals(7, a.carried);
        a.carried = 8;
        assertTrue(a.quit().get());
        assertEquals(8, a.stored());
    }

    @Test
    void someoneWithATradeRunningStays() throws Exception {
        Server a = playing("a", 7);
        a.busy = new Reason("busy");
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(login::isDone);
        assertEquals("network.refused", login.get());
        assertFalse(a.switches.leaving(PLAYER));
        assertEquals(7, a.carried);
    }

    @Test
    void leavingInTheMiddleOfTheHandOverSavesOnce() throws Exception {
        Server a = playing("a", 7);
        a.mayWrite.drainPermits();
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(() -> a.switches.handedOver(PLAYER));
        CompletableFuture<Boolean> saved = a.quit();
        a.mayWrite.release(1_000);
        tickUntil(login::isDone);
        assertNull(login.get());
        assertTrue(saved.get());
        b.join();
        assertEquals(7, b.carried);
    }

    // the relog is in before the old save was written, with the hand-over still queued behind it
    @Test
    void relogInTheMiddleOfTheHandOverKeepsThePlayerHere() throws Exception {
        Server a = playing("a", 7);
        a.mayWrite.drainPermits();
        Server b = new Server("b");
        CompletableFuture<String> elsewhere = b.login();
        tickUntil(() -> a.switches.handedOver(PLAYER));
        a.quit();
        assertNull(a.login().get());
        a.join();
        assertEquals(7, a.carried);
        a.busy = new Reason("busy");
        a.mayWrite.release(1_000);
        tickUntil(elsewhere::isDone);
        assertNotNull(elsewhere.get());
        a.carried = 8;
        assertTrue(a.quit().get());
        assertEquals(8, a.stored());
    }

    // the commit went through (or didn't), but the answer never came
    @Test
    void aLostAnswerFromTheDatabaseIsAskedForAgain() throws Exception {
        Server a = playing("a", 7);
        doAnswer(call -> {
            call.callRealMethod();
            throw new SQLException("connection lost");
        }).when(a.sessions).grant(any(), anyLong(), any(), any(), anyString());
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(login::isDone);
        assertNull(login.get());
        b.join();
        assertEquals(7, b.carried);
        tickUntil(() -> !a.switches.leaving(PLAYER) || a.loaded && a.carried == 0);
        a.quit();
        assertEquals(7, b.stored());
        assertEquals(0, a.carried);
    }

    @Test
    void aFailedHandOverGivesEverythingBack() throws Exception {
        Server a = playing("a", 7);
        doAnswer(call -> {
            throw new SQLException("connection lost");
        }).when(a.sessions).grant(any(), anyLong(), any(), any(), anyString());
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(() -> a.switches.handedOver(PLAYER));
        tickUntil(() -> !a.switches.leaving(PLAYER));
        assertEquals(7, a.carried);
        a.busy = new Reason("busy");
        tickUntil(login::isDone);
        assertNotNull(login.get());
        assertEquals(7, a.carried);
    }

    @Test
    void aSaveThatFailsWhenTheyLeaveIsTriedAgainAndKeepsOthersOut() throws Exception {
        Server a = playing("a", 7);
        SQLException down = new SQLException("down");
        doAnswer(call -> {
            throw down;
        }).doCallRealMethod().when(a.sessions).end(any(), anyLong(), any(), any());
        assertFalse(a.quit().get());
        Server b = new Server("b");
        assertFalse(b.sessions.claim(PLAYER).granted(), "nobody may read the old row");
        assertNull(a.login().get());
        a.join();
        assertEquals(7, a.carried);
    }

    @Test
    void theLastSaveAtShutdownIsWritten() throws Exception {
        Server a = playing("a", 7);
        a.switches.closing();
        CompletableFuture<Boolean> saved = a.quit();
        a.switches.close();
        assertTrue(saved.get());
        Server b = new Server("b");
        assertNull(b.login().get());
        b.join();
        assertEquals(7, b.carried);
    }

    // the old connection ends while the new one of the same player is just logging in
    @Test
    void aQuitDuringTheNextLoginIsNotMissed() throws Exception {
        Server a = playing("a", 7);
        doAnswer(call -> {
            Object claim = call.callRealMethod();
            a.quit();
            return claim;
        }).doCallRealMethod().when(a.sessions).claim(any());
        assertNull(a.login().get());
        a.join();
        assertTrue(a.loaded);
        assertEquals(7, a.carried);
        a.carried = 8;
        assertTrue(a.quit().get(), "the session they play in is a live one");
        assertEquals(8, a.stored());
    }

    @Test
    void aLoginThatComesToNothingDoesNotReplaceTheLastSave() throws Exception {
        Server a = playing("a", 7);
        a.mayWrite.drainPermits();
        doAnswer(call -> {
            Object claim = call.callRealMethod();
            a.quit();
            return claim;
        }).doCallRealMethod().when(a.sessions).claim(any());
        assertNull(a.login().get());
        a.switches.loginEnded(PLAYER);
        a.mayWrite.release(1_000);
        Server b = new Server("b");
        CompletableFuture<String> login = b.login();
        tickUntil(login::isDone);
        assertNull(login.get());
        b.join();
        assertEquals(7, b.carried);
    }
}
