package com.mystipixel.royalskyblock.world.asp.loaders;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SaveTrackingLoaderTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("a failed save is visible after the fact, even when the caller never saw the exception")
    void failedSaveIsRecorded() throws Exception {
        SaveTrackingLoader loader = new SaveTrackingLoader(new RsbFileLoader(dir.toFile()));
        long mark = loader.mark();
        assertNull(loader.outcomeSince("island_a", mark), "nothing has saved yet");

        loader.saveWorld("island_a", new byte[]{1});
        SaveTrackingLoader.Outcome ok = loader.outcomeSince("island_a", mark);
        assertNotNull(ok);
        assertNull(ok.error());

        long second = loader.mark();
        SaveTrackingLoader failing = new SaveTrackingLoader(new FailingLoader(dir));
        long failMark = failing.mark();
        assertThrows(IOException.class, () -> failing.saveWorld("island_b", new byte[]{2}));
        assertNotNull(failing.outcomeSince("island_b", failMark).error());
        assertNull(loader.outcomeSince("island_a", second), "an older save does not count as a newer one");
    }

    @Test
    @DisplayName("a save that never reached the loader is a failure, not a success")
    void missingSaveIsAFailure() throws Exception {
        SaveTrackingLoader loader = new SaveTrackingLoader(new RsbFileLoader(dir.toFile()));
        loader.saveWorld("island_a", new byte[]{1});
        long mark = loader.mark();
        assertThrows(IOException.class, () -> loader.requireSaved("island_a", mark));

        loader.saveWorld("island_a", new byte[]{2});
        loader.requireSaved("island_a", mark);
    }

    // RsbFileLoader is final, so the failing case is its own loader
    private static final class FailingLoader implements com.infernalsuite.asp.api.loaders.SlimeLoader {
        private final RsbFileLoader real;

        FailingLoader(Path dir) {
            this.real = new RsbFileLoader(dir.toFile());
        }

        @Override public byte[] readWorld(String n) throws com.infernalsuite.asp.api.exceptions.UnknownWorldException, IOException { return real.readWorld(n); }
        @Override public boolean worldExists(String n) { return real.worldExists(n); }
        @Override public java.util.List<String> listWorlds() { return real.listWorlds(); }
        @Override public void saveWorld(String n, byte[] d) throws IOException { throw new IOException("disk full"); }
        @Override public void deleteWorld(String n) throws com.infernalsuite.asp.api.exceptions.UnknownWorldException, IOException { real.deleteWorld(n); }
    }

    @Test
    @DisplayName("a refused save never reaches the store and counts as failed")
    void refusedSaveIsNotWritten() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("rsb-guard");
        RsbFileLoader store = new RsbFileLoader(dir.toFile());
        store.saveWorld("island_a", new byte[]{1});
        SaveTrackingLoader loader = new SaveTrackingLoader(store, worldName -> {
            throw new java.io.IOException("another server hosts " + worldName);
        });
        long mark = loader.mark();
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> loader.saveWorld("island_a", new byte[]{2}));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[]{1}, store.readWorld("island_a"));
        org.junit.jupiter.api.Assertions.assertNotNull(loader.outcomeSince("island_a", mark).error());
    }

    @Test
    @DisplayName("a refused delete leaves the world in the store")
    void refusedDeleteDeletesNothing() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("rsb-guard");
        RsbFileLoader store = new RsbFileLoader(dir.toFile());
        store.saveWorld("garden_a", new byte[]{1});
        SaveTrackingLoader loader = new SaveTrackingLoader(store, new SaveTrackingLoader.SaveGuard() {
            @Override
            public void check(String worldName) {
            }

            @Override
            public void checkDelete(String worldName) throws IOException {
                throw new IOException("another server has " + worldName);
            }
        });
        assertThrows(IOException.class, () -> loader.deleteWorld("garden_a"));
        org.junit.jupiter.api.Assertions.assertTrue(store.worldExists("garden_a"));
    }
}
