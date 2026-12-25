package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.data.Storage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileRowWriterTest {

    private static final UUID PROFILE = UUID.randomUUID();
    private static final UUID OTHER_PROFILE = UUID.randomUUID();
    private static final UUID PLAYER = UUID.randomUUID();

    // stands in for the storage thread: holds tasks until the test runs them
    private static final class HeldExecutor implements Executor {
        final Queue<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        void runAll() {
            while (!tasks.isEmpty()) {
                tasks.poll().run();
            }
        }
    }

    // Storage that records profile_data writes in order (Mockito can't instrument on this JDK)
    private static final class Recorder {
        record Call(String op, UUID profileId, UUID player, ProfileData data) {
        }

        final List<Call> calls = new CopyOnWriteArrayList<>();
        Consumer<ProfileData> beforeSave = data -> {
        };

        Storage storage() {
            return (Storage) Proxy.newProxyInstance(Storage.class.getClassLoader(), new Class<?>[]{Storage.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "saveProfileData" -> {
                            beforeSave.accept((ProfileData) args[2]);
                            calls.add(new Call("save", (UUID) args[0], (UUID) args[1], (ProfileData) args[2]));
                            yield succeed;
                        }
                        case "deleteProfileData" -> {
                            calls.add(new Call("delete", (UUID) args[0], (UUID) args[1], null));
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        // when false, saveProfileData reports a failed write
        boolean succeed = true;

        List<ProfileData> saved() {
            return calls.stream().filter(c -> c.op().equals("save")).map(Call::data).toList();
        }
    }

    private static ProfileData row(int level) {
        return new ProfileData(new byte[]{(byte) level}, new byte[0], level, 0f, 20.0, 20, 5f);
    }

    @Test
    @DisplayName("a background save captures now and writes only when the storage thread runs it")
    void snapshotThenAsyncWrite() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData snapshot = row(7);

        writer.saveLater(PROFILE, PLAYER, snapshot);
        assertTrue(storage.calls.isEmpty(), "nothing may be written on the calling thread");
        assertEquals(1, background.tasks.size());

        background.runAll();
        assertEquals(1, storage.calls.size());
        Recorder.Call call = storage.calls.get(0);
        assertEquals(PROFILE, call.profileId());
        assertEquals(PLAYER, call.player());
        assertSame(snapshot, call.data());
    }

    @Test
    @DisplayName("a queued background save never overwrites a quit or switch save made after its snapshot")
    void olderSnapshotNeverOverwritesNewer() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData periodic = row(1);
        ProfileData quit = row(2);

        writer.saveLater(PROFILE, PLAYER, periodic);
        writer.saveNow(PROFILE, PLAYER, quit);
        background.runAll();

        assertEquals(List.of(quit), storage.saved());
    }

    @Test
    @DisplayName("of two queued background saves of one row, only the later is written")
    void laterBackgroundSaveWins() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData first = row(1);
        ProfileData second = row(2);

        writer.saveLater(PROFILE, PLAYER, first);
        writer.saveLater(PROFILE, PLAYER, second);
        background.runAll();

        assertEquals(List.of(second), storage.saved());
    }

    @Test
    @DisplayName("a queued background save can't bring back a row deleted after it (coop payout)")
    void deleteSupersedesQueuedSave() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        writer.saveLater(PROFILE, PLAYER, row(1));
        writer.deleteNow(PROFILE, PLAYER);
        background.runAll();

        assertEquals(1, storage.calls.size());
        assertEquals("delete", storage.calls.get(0).op());
    }

    @Test
    @DisplayName("after a quit, queued saves from that session are skipped and the next session saves normally")
    void forgetOnQuit() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData stale = row(1);
        ProfileData quit = row(2);
        ProfileData nextSession = row(3);

        writer.saveLater(PROFILE, PLAYER, stale);
        writer.saveNow(PROFILE, PLAYER, quit);
        writer.forgetQueued(PLAYER);

        writer.saveLater(PROFILE, PLAYER, nextSession);   // rejoined before the storage thread caught up
        background.runAll();

        assertEquals(List.of(quit, nextSession), storage.saved());
    }

    @Test
    @DisplayName("rows of different profiles don't supersede each other")
    void rowsAreIndependent() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData coop = row(1);
        ProfileData own = row(2);

        writer.saveLater(PROFILE, PLAYER, coop);
        writer.saveNow(OTHER_PROFILE, PLAYER, own);
        background.runAll();

        assertEquals(List.of(own, coop), storage.saved());
    }

    @Test
    @DisplayName("a quit save that arrives mid background write lands after it, not before")
    void quitDuringBackgroundWriteLandsLast() throws Exception {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData periodic = row(1);
        ProfileData quit = row(2);

        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        storage.beforeSave = data -> {
            if (data == periodic) {
                writing.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        };

        writer.saveLater(PROFILE, PLAYER, periodic);
        Thread storageThread = new Thread(background::runAll);
        storageThread.start();
        assertTrue(writing.await(5, TimeUnit.SECONDS));

        Thread mainThread = new Thread(() -> writer.saveNow(PROFILE, PLAYER, quit));
        mainThread.start();
        mainThread.join(200);
        assertTrue(mainThread.isAlive(), "the quit save should wait for the write already in flight");

        release.countDown();
        storageThread.join(5000);
        mainThread.join(5000);

        assertEquals(List.of(periodic, quit), storage.saved());
    }

    @Test
    @DisplayName("a queued save is readable until it is written")
    void pendingUntilWritten() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData first = row(1);
        ProfileData second = row(2);

        writer.saveLater(PROFILE, PLAYER, first);
        writer.saveLater(PROFILE, PLAYER, second);
        assertSame(second, writer.pending(PROFILE, PLAYER));
        assertNull(writer.pending(OTHER_PROFILE, PLAYER));

        background.runAll();
        assertNull(writer.pending(PROFILE, PLAYER));
    }

    @Test
    @DisplayName("a queued quit save is written, then the player's rows are dropped behind it")
    void queuedQuitThenForget() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData stale = row(1);
        ProfileData quit = row(2);

        writer.saveLater(PROFILE, PLAYER, stale);
        writer.saveLater(PROFILE, PLAYER, quit);
        writer.forgetQueued(PLAYER);
        assertEquals(1, writer.trackedRows(), "dropped only once the storage thread gets there");

        background.runAll();
        assertEquals(List.of(quit), storage.saved());
        assertEquals(0, writer.trackedRows());
    }

    @Test
    @DisplayName("a rejoin before a queued quit is written keeps the new session's row")
    void rejoinBeforeQueuedForget() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData quit = row(1);
        ProfileData nextSession = row(2);

        writer.saveLater(PROFILE, PLAYER, quit);
        writer.forgetQueued(PLAYER);
        writer.saveLater(PROFILE, PLAYER, nextSession);
        background.runAll();

        assertEquals(List.of(nextSession), storage.saved());
        assertEquals(1, writer.trackedRows(), "the new session's row is still tracked");
    }

    @Test
    @DisplayName("a tracked save reports true only once its row is written")
    void trackedSaveCompletesAfterTheWrite() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        var written = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        assertTrue(!written.isDone(), "not written yet");

        background.runAll();
        assertEquals(Boolean.TRUE, written.getNow(null));
    }

    @Test
    @DisplayName("a tracked save superseded by a later one is answered by the later write")
    void supersededTrackedSaveIsAnsweredByTheLaterWrite() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        ProfileData later = row(2);

        var first = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        var second = writer.saveLaterTracked(PROFILE, PLAYER, later);
        background.runAll();

        assertEquals(List.of(later), storage.saved());
        assertEquals(Boolean.TRUE, first.getNow(null));
        assertEquals(Boolean.TRUE, second.getNow(null));
    }

    @Test
    @DisplayName("a tracked save overtaken by a save on the calling thread is answered by that save")
    void trackedSaveAnsweredByAnImmediateSave() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        var tracked = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        writer.saveNow(PROFILE, PLAYER, row(2));

        assertEquals(Boolean.TRUE, tracked.getNow(null));
        background.runAll();
        assertEquals(1, storage.saved().size());
    }

    @Test
    @DisplayName("a failed write reports false, and a write of another row answers nobody")
    void failedWriteReportsFalse() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        var tracked = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        writer.saveNow(OTHER_PROFILE, PLAYER, row(9));
        assertTrue(!tracked.isDone(), "another row's write says nothing about this one");

        storage.succeed = false;
        background.runAll();
        assertEquals(Boolean.FALSE, tracked.getNow(null));
    }

    @Test
    @DisplayName("a tracked save whose row is deleted first reports false instead of hanging")
    void deletedRowReportsFalse() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        var deleted = writer.saveLaterTracked(PROFILE, PLAYER, row(2));
        writer.deleteNow(PROFILE, PLAYER);
        assertEquals(Boolean.FALSE, deleted.getNow(null));
        background.runAll();
        assertTrue(storage.saved().isEmpty());
    }

    @Test
    @DisplayName("a later tracked save is not answered by an earlier write")
    void earlierWriteDoesNotAnswerALaterCapture() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);

        var first = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        Runnable firstWrite = background.tasks.poll();
        // the first write is mid-flight when the second capture is queued
        storage.beforeSave = data -> {
        };
        firstWrite.run();
        var second = writer.saveLaterTracked(PROFILE, PLAYER, row(2));

        assertEquals(Boolean.TRUE, first.getNow(null));
        assertTrue(!second.isDone());
        background.runAll();
        assertEquals(Boolean.TRUE, second.getNow(null));
    }

    @Test
    @DisplayName("a stop right after a switch still writes the profile that was left")
    void stopAfterSwitchKeepsTheOldProfile() {
        HeldExecutor background = new HeldExecutor();
        Recorder store = new Recorder();
        ProfileRowWriter writer = new ProfileRowWriter(store.storage(), background);
        ProfileData left = row(1);
        ProfileData current = row(2);
        writer.saveLater(OTHER_PROFILE, PLAYER, left);
        writer.saveNow(PROFILE, PLAYER, current);
        writer.forgetQueued(PLAYER);
        background.runAll();
        assertEquals(List.of(current, left), store.saved());
        assertEquals(0, writer.trackedRows());
    }

    @Test
    @DisplayName("a write the stopped storage thread never got to answers false")
    void abandonedWriteAnswersFalse() {
        ProfileRowWriter writer = new ProfileRowWriter(new Recorder().storage(), new HeldExecutor());
        var answer = writer.saveLaterTracked(PROFILE, PLAYER, row(1));
        writer.abandonQueued();
        assertEquals(false, answer.getNow(null));
    }

    @Test
    @DisplayName("a failed row can outlast the quit, is written on the next try, and is dropped on demand")
    void failedRowIsTriedAgain() {
        Recorder storage = new Recorder();
        HeldExecutor background = new HeldExecutor();
        ProfileRowWriter writer = new ProfileRowWriter(storage.storage(), background);
        storage.succeed = false;
        writer.saveLater(PROFILE, PLAYER, row(1));
        writer.forgetQueued(PLAYER, true);
        background.runAll();
        assertEquals(1, writer.trackedRows());
        assertFalse(writer.writeFailed(PLAYER));

        storage.succeed = true;
        assertTrue(writer.writeFailed(PLAYER));
        assertNull(writer.pending(PROFILE, PLAYER));
        int writes = storage.saved().size();
        assertTrue(writer.writeFailed(PLAYER));
        assertEquals(writes, storage.saved().size(), "written once is enough");

        storage.succeed = false;
        writer.saveLater(PROFILE, PLAYER, row(2));
        background.runAll();
        writer.dropFailed(PLAYER);
        assertEquals(0, writer.trackedRows());
    }
}
