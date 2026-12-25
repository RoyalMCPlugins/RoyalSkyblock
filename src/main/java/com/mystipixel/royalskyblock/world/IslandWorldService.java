package com.mystipixel.royalskyblock.world;

import org.bukkit.World;

import java.util.concurrent.CompletableFuture;

/**
 * The island world backend. The rest of the plugin only sees Bukkit {@link World}s and names; the ASP
 * adapter ({@code world.asp.AspIslandWorldService}) is the only place that knows ASP's API.
 *
 * <p>Operations that hit the data source return a {@link CompletableFuture} that completes on an
 * unspecified thread; callers touching the Bukkit world must hop back to the main thread themselves.
 */
public interface IslandWorldService {

    /**
     * Prepare the backend: connect the data source and register the slime loader. Called once on
     * enable, before any island load.
     */
    CompletableFuture<Void> initialize();

    /**
     * Create a brand-new, empty island world under {@code worldName} and load it into the server.
     * The caller is responsible for pasting the starter schematic afterwards.
     */
    CompletableFuture<World> createIsland(String worldName);

    /**
     * Load an already-existing island world from the data source into the server. Completes with the
     * live {@link World}. If it is already loaded, completes with the current instance.
     */
    CompletableFuture<World> loadIsland(String worldName);

    /**
     * Persist the loaded island world without unloading it, e.g. after pasting the starter. No-op if the
     * world is not loaded.
     */
    CompletableFuture<Void> saveIsland(String worldName);

    /**
     * Save an island world on the calling thread, bypassing the scheduler. Only for {@code onDisable},
     * where Bukkit refuses to schedule tasks so {@link #saveIsland} would lose the save. No-op if the world
     * is not loaded.
     */
    void saveIslandNow(String worldName);

    /**
     * Unload an island world, optionally persisting it back to the data source first. No-op if the
     * world is not currently loaded.
     */
    CompletableFuture<Void> unloadIsland(String worldName, boolean save);

    /** Permanently delete an island world from the data source. Unloads it first if loaded. */
    CompletableFuture<Void> deleteIsland(String worldName);

    /**
     * Every world this service loaded or created that is loaded right now, islands or not (extensions such as
     * RoyalGarden load their own worlds through it). Saved at shutdown, before the data source closes.
     */
    default java.util.List<String> loadedWorldNames() {
        return java.util.List.of();
    }

    /** Whether the named island world is currently loaded on this server. */
    boolean isLoaded(String worldName);

    /** The raw serialized bytes of a stored world, for the island trash. Blocking: call off the main thread. */
    byte[] exportWorld(String worldName) throws Exception;

    /**
     * Write raw serialized world bytes into the store under {@code worldName}, for restoring an archived
     * island. Blocking: call off the main thread.
     */
    void importWorld(String worldName, byte[] data) throws Exception;

    /**
     * Every world name in the store. Other features use the store too, so filter by your own prefix.
     * Blocking: call off the main thread.
     */
    java.util.List<String> listWorldNames() throws Exception;

    /** Asked right before a world is written or deleted, on the thread that does it. */
    @FunctionalInterface
    interface SaveCheck {
        /** False, or an exception, keeps the store as it is. */
        boolean mayWrite(String worldName) throws Exception;
    }

    /**
     * For an extension that shares its own worlds between servers: while {@code world.slime-data-source} is mysql,
     * worlds whose names start with {@code prefix} are only written and deleted when {@code check} allows it. Null
     * takes the check away.
     */
    default void guardSaves(String prefix, @org.jetbrains.annotations.Nullable SaveCheck check) {
    }

    /** Where deleted worlds go if the store itself can keep them; null for the trash folder. */
    default @org.jetbrains.annotations.Nullable WorldArchive archive() {
        return null;
    }

    /**
     * How a copy between the world stores went.
     *
     * @param copied    how many worlds were written
     * @param same      how many were there already, the same
     * @param different left alone because the other store has other contents under that name
     * @param open      left out because they are loaded on this server
     * @param failed    the ones that could not be copied, each with the reason
     */
    record CopyResult(int copied, int same, java.util.List<String> different, java.util.List<String> open,
                      java.util.List<String> failed) {
    }

    /**
     * Copies every stored world from the files to the database, or back. The source keeps its worlds. Blocking: call
     * off the main thread.
     *
     * @param overwrite replace different worlds as well, keeping what a database had in its trash; refused for the
     *                  store in use
     */
    default CopyResult copyWorlds(boolean toMysql, boolean overwrite) throws Exception {
        throw new UnsupportedOperationException("this world backend has only one store");
    }

    /** Release any resources (connection pools, registered loaders) on plugin disable. */
    void shutdown();
}
