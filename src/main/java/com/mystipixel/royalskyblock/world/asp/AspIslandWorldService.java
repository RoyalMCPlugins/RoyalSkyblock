package com.mystipixel.royalskyblock.world.asp;

import com.infernalsuite.asp.api.AdvancedSlimePaperAPI;
import com.infernalsuite.asp.api.exceptions.UnknownWorldException;
import com.infernalsuite.asp.api.loaders.SlimeLoader;
import com.infernalsuite.asp.api.world.SlimeWorld;
import com.infernalsuite.asp.api.world.SlimeWorldInstance;
import com.infernalsuite.asp.api.world.properties.SlimeProperties;
import com.infernalsuite.asp.api.world.properties.SlimePropertyMap;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.SqlSettings;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import com.mystipixel.royalskyblock.world.WorldArchive;
import com.mystipixel.royalskyblock.world.asp.loaders.RsbFileLoader;
import com.mystipixel.royalskyblock.world.asp.loaders.RsbMysqlLoader;
import com.mystipixel.royalskyblock.world.asp.loaders.SaveTrackingLoader;
import com.mystipixel.royalskyblock.world.asp.loaders.WorldCopy;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * The Advanced Slime Paper adapter; everything ASP-specific lives here.
 *
 * <p>ASP threading: {@code createEmptyWorld}/{@code readWorld}/{@code saveWorld} may (and should) run
 * off the main thread, while {@code loadWorld} and any Bukkit world access must run on it.
 */
public final class AspIslandWorldService implements IslandWorldService {

    private final RoyalSkyblockPlugin plugin;
    private final Executor async;

    private AdvancedSlimePaperAPI asp;
    private SaveTrackingLoader loader;
    private volatile WorldArchive archive;
    // world name prefix -> whether its extension lets this server write
    private final java.util.Map<String, SaveCheck> checks = new java.util.concurrent.ConcurrentHashMap<>();
    // every world this service created or loaded and has not unloaded or deleted: what it saves at shutdown
    private final java.util.Set<String> ownWorlds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public AspIslandWorldService(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
        this.async = plugin.reloadSafe()::async;
    }

    @Override
    public CompletableFuture<Void> initialize() {
        return CompletableFuture.runAsync(() -> {
            try {
                this.asp = AdvancedSlimePaperAPI.instance();
            } catch (Throwable t) {
                throw new IllegalStateException(
                        "Advanced Slime Paper API not found. RoyalSkyblock requires the server to run "
                                + "the ASP fork (aspaper), not vanilla Paper.", t);
            }
            SlimeLoader source = buildLoader();
            // only a source other servers share can be overwritten from here
            this.loader = source instanceof RsbMysqlLoader
                    ? new SaveTrackingLoader(source, sharedGuard()) : new SaveTrackingLoader(source);
            if (source instanceof RsbMysqlLoader mysql) {
                this.archive = mysql;
                warnAboutFiles(mysql);
            } else {
                this.archive = null;
            }
            plugin.getLogger().info("Island world backend ready (ASP, source="
                    + plugin.conf().getString("world.slime-data-source", "file") + ").");
        }, async);
    }

    @Override
    public CompletableFuture<World> createIsland(String worldName) {
        SlimePropertyMap props = buildProperties();
        return CompletableFuture
                // create the empty in-memory world off-thread...
                .supplyAsync(() -> asp.createEmptyWorld(worldName, false, props, loader), async)
                // ...load it into the server on the main thread...
                .thenCompose(slime -> onMain(() -> {
                    SlimeWorldInstance instance = asp.loadWorld(slime, true);
                    ownWorlds.add(worldName);
                    return instance;
                }))
                // ...then persist the fresh world (awaited, so a later delete/unload can't race the save) before
                // handing back the Bukkit world. If that save fails the world is unloaded and the create fails.
                .thenCompose(instance -> CompletableFuture
                        .runAsync(() -> save(instance), async)
                        .exceptionallyCompose(error -> unloadIsland(worldName, false)
                                .handle((ignored, unloadError) -> null)
                                .thenCompose(ignored -> CompletableFuture.<Void>failedFuture(error)))
                        .thenApply(ignored -> instance.getBukkitWorld()));
    }

    @Override
    public CompletableFuture<World> loadIsland(String worldName) {
        SlimeWorldInstance loaded = asp.getLoadedWorld(worldName);
        if (loaded != null) {
            return CompletableFuture.completedFuture(loaded.getBukkitWorld());
        }
        SlimePropertyMap props = buildProperties();
        return CompletableFuture
                .supplyAsync(() -> {
                    try {
                        return asp.readWorld(loader, worldName, false, props);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to read island world '" + worldName + "'", e);
                    }
                }, async)
                .thenCompose(slime -> onMain(() -> {
                    SlimeWorldInstance instance = asp.loadWorld(slime, true);
                    ownWorlds.add(worldName);
                    return instance;
                }))
                .thenApply(SlimeWorldInstance::getBukkitWorld);
    }

    @Override
    public CompletableFuture<Void> saveIsland(String worldName) {
        SlimeWorldInstance instance = asp.getLoadedWorld(worldName);
        if (instance == null) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(() -> save(instance), async);
    }

    @Override
    public void saveIslandNow(String worldName) {
        SlimeWorldInstance instance = asp.getLoadedWorld(worldName);
        if (instance != null) {
            save(instance);                      // calling thread: the scheduler is gone during disable
        }
    }

    @Override
    public CompletableFuture<Void> unloadIsland(String worldName, boolean save) {
        SlimeWorldInstance instance = asp.getLoadedWorld(worldName);
        if (instance == null) {
            return CompletableFuture.completedFuture(null);
        }
        // Let the world's chunks and entities unload first, as a normal world unload would: plugins persist entity
        // state in EntitiesUnloadEvent (EcoMinions stamps when each minion went idle, which its offline catch-up
        // pays from), and a save taken before that misses it.
        CompletableFuture<Void> saved = save
                ? releaseChunks(instance.getBukkitWorld()).thenRunAsync(() -> save(instance), async)
                : CompletableFuture.completedFuture(null);
        return saved.thenCompose(ignored -> onMain(() -> {
            World world = instance.getBukkitWorld();
            // Persistence is handled via ASP above, so Bukkit must not save. Bukkit refuses (false) while anyone
            // is in the world; fail rather than let a delete remove the file under a live world.
            if (!Bukkit.unloadWorld(world, false)) {
                throw new IllegalStateException("Bukkit refused to unload island world '" + worldName
                        + "' (players still in it?)");
            }
            ownWorlds.remove(worldName);
            return null;
        }));
    }

    // longest wait for an emptied world's chunks and entities to unload before saving anyway
    private static final int RELEASE_MAX_TICKS = 100;
    // wall-clock fallback for when a reload cancels the tick checks; well past RELEASE_MAX_TICKS even at low TPS
    private static final long RELEASE_TIMEOUT_SECONDS = 15L;

    // Main thread: unload every chunk of an empty world, then complete once nothing is
    // loaded or after RELEASE_MAX_TICKS. Entities unload a little after their chunks, so this waits for both.
    private CompletableFuture<Void> releaseChunks(World world) {
        CompletableFuture<Void> released = new CompletableFuture<>();
        plugin.reloadSafe().next(() -> {
            try {
                if (!world.getPlayers().isEmpty()) {
                    released.complete(null);   // someone walked in: the unload below refuses anyway
                    return;
                }
                for (org.bukkit.Chunk chunk : world.getLoadedChunks()) {
                    chunk.unload(true);
                }
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Could not unload the chunks of '" + world.getName()
                        + "' before saving it: " + e.getMessage());
                released.complete(null);
                return;
            }
            awaitRelease(world, released, 0);
        });
        // a reload cancels the plugin's tasks, which would leave the check below waiting forever. The fallback
        // completes on the main thread, never while a chunk there is still unloading, so the save can't overlap one.
        java.util.concurrent.CompletableFuture.delayedExecutor(RELEASE_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                .execute(() -> {
                    if (released.isDone()) {
                        return;
                    }
                    if (plugin.isEnabled()) {
                        plugin.reloadSafe().next(() -> released.complete(null));
                    } else {
                        released.complete(null);   // no main thread left to wait for
                    }
                });
        return released;
    }

    // one-shot tasks, one tick apart: not a repeating task, which /is reload would cancel for good
    private void awaitRelease(World world, CompletableFuture<Void> released, int waited) {
        boolean empty;
        try {
            empty = world.getLoadedChunks().length == 0 && world.getEntities().isEmpty();
        } catch (RuntimeException gone) {
            released.complete(null);   // the world went away meanwhile (an island delete): nothing left to wait for
            return;
        }
        if (released.isDone() || empty || waited >= RELEASE_MAX_TICKS || !world.getPlayers().isEmpty()) {
            released.complete(null);
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> awaitRelease(world, released, waited + 1), 1L);
    }

    @Override
    public CompletableFuture<Void> deleteIsland(String worldName) {
        return unloadIsland(worldName, false).thenCompose(ignored ->
                CompletableFuture.runAsync(() -> {
                    try {
                        loader.deleteWorld(worldName);
                    } catch (UnknownWorldException ignored2) {
                        // already gone, nothing to delete
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to delete island world '" + worldName + "'", e);
                    }
                }, async));
    }

    @Override
    public java.util.List<String> loadedWorldNames() {
        if (asp == null || loader == null) {
            return java.util.List.of();
        }
        // ours only: another plugin's slime worlds aren't ours to write
        java.util.List<String> names = new java.util.ArrayList<>();
        for (String name : ownWorlds) {
            if (asp.getLoadedWorld(name) != null) {
                names.add(name);
            }
        }
        return names;
    }

    @Override
    public boolean isLoaded(String worldName) {
        return asp != null && asp.getLoadedWorld(worldName) != null;
    }

    @Override
    public byte[] exportWorld(String worldName) throws Exception {
        return loader.readWorld(worldName);
    }

    @Override
    public void importWorld(String worldName, byte[] data) throws Exception {
        loader.saveWorld(worldName, data);
    }

    @Override
    public java.util.List<String> listWorldNames() throws Exception {
        return loader.listWorlds();
    }

    @Override
    public void shutdown() {
        // ASP flushes worlds on server stop; close our loader's own resources (e.g. the MySQL slime pool).
        if (loader instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing slime loader: " + e.getMessage());
            }
        }
        this.asp = null;
        this.loader = null;
        this.archive = null;
    }

    // Throws on failure: every caller acts on the result. ASP's saveWorld logs a failed write on a loaded
    // world and returns normally, so the outcome is read back from SaveTrackingLoader.
    private void save(SlimeWorld world) {
        long mark = loader.mark();
        try {
            asp.saveWorld(world);
            loader.requireSaved(world.getName(), mark);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save island world '" + world.getName() + "': "
                    + e.getMessage(), e);
        }
    }

    private SaveTrackingLoader.SaveGuard sharedGuard() {
        return new SaveTrackingLoader.SaveGuard() {
            @Override
            public void check(String worldName) throws IOException {
                if (!checkedByExtension(worldName)) {
                    refuseLostIsland(worldName);
                }
            }

            @Override
            public void checkDelete(String worldName) throws IOException {
                checkedByExtension(worldName);         // islands are deleted unloaded, when no server hosts them
            }
        };
    }

    // False if the world is no extension's business; throws if it must not be touched.
    private boolean checkedByExtension(String worldName) throws IOException {
        for (java.util.Map.Entry<String, SaveCheck> entry : checks.entrySet()) {
            if (!worldName.startsWith(entry.getKey())) {
                continue;
            }
            boolean allowed;
            try {
                allowed = entry.getValue().mayWrite(worldName);
            } catch (Exception e) {
                throw new IOException("could not check which server has it: " + e.getMessage(), e);
            }
            if (!allowed) {
                throw new IOException("another server has it, so this copy was not saved");
            }
            return true;
        }
        if (worldName.startsWith("garden_") && plugin.gardensAreShared()) {
            throw new IOException("RoyalGarden is not running, so nobody knows which server has it");
        }
        return false;
    }

    @Override
    public void guardSaves(String prefix, @Nullable SaveCheck check) {
        if (check == null) {
            checks.remove(prefix);
        } else {
            checks.put(prefix, check);
        }
    }

    @Override
    public @Nullable WorldArchive archive() {
        return archive;
    }

    @Override
    public CopyResult copyWorlds(boolean toMysql, boolean overwrite) throws Exception {
        boolean liveIsMysql = archive != null;
        if (overwrite && toMysql == liveIsMysql) {
            throw new IOException("worlds that are in use can't be overwritten");
        }
        try (RsbMysqlLoader mysql = mysqlLoader()) {
            RsbFileLoader files = new RsbFileLoader(worldFolder());
            return WorldCopy.run(files, mysql, toMysql, overwrite, this::isLoaded);
        }
    }

    // Worlds in files are not found while the data source is mysql, so say how to bring them over.
    private void warnAboutFiles(RsbMysqlLoader mysql) {
        if (!worldFolder().isDirectory()) {
            return;
        }
        try {
            java.util.Set<String> missing = new java.util.HashSet<>(new RsbFileLoader(worldFolder()).listWorlds());
            missing.removeAll(new java.util.HashSet<>(mysql.listWorlds()));
            if (!missing.isEmpty()) {
                plugin.getLogger().warning(missing.size() + " world(s) in slime-worlds/ are not in the database, and"
                        + " world.slime-data-source is mysql, so they can't be opened. Copy them with /is admin worlds"
                        + " copy file-to-mysql, or delete the files if they are not needed.");
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Could not compare slime-worlds/ with the database: " + e.getMessage());
        }
    }

    private void refuseLostIsland(String worldName) throws IOException {
        boolean allowed;
        try {
            allowed = plugin.islands().maySave(worldName);
        } catch (SQLException e) {
            throw new IOException("could not check which server hosts it: " + e.getMessage(), e);
        }
        if (!allowed) {
            throw new IOException("another server has taken this island since, so this copy was not saved");
        }
    }

    private SlimeLoader buildLoader() {
        String source = plugin.conf().getString("world.slime-data-source", "file");
        if (SqlSettings.isMysql(source)) {
            return mysqlLoader();
        }
        if (source.trim().equalsIgnoreCase("mongo")) {
            // older READMEs offered it; opening islands from files instead would show empty ones
            throw new IllegalStateException("world.slime-data-source 'mongo' is not supported: use 'file' or 'mysql'.");
        }
        return new RsbFileLoader(worldFolder());
    }

    private File worldFolder() {
        return new File(plugin.getDataFolder(), "slime-worlds");
    }

    private RsbMysqlLoader mysqlLoader() {
        ConfigurationSection my = plugin.conf().getConfigurationSection("storage.mysql");
        if (my == null) {
            throw new IllegalStateException("the storage.mysql block in config.yml is missing.");
        }
        try {
            return new RsbMysqlLoader(
                    my.getString("host", "localhost"),
                    my.getInt("port", 3306),
                    my.getString("database", "royalskyblock"),
                    my.getString("username", "root"),
                    my.getString("password", ""),
                    SqlSettings.mysqlProperties(my),
                    my.getInt("pool-size", 10));
        } catch (Exception e) {
            throw new IllegalStateException("Could not connect the RoyalSkyblock MySQL slime loader.", e);
        }
    }

    private SlimePropertyMap buildProperties() {
        SlimePropertyMap map = new SlimePropertyMap();
        ConfigurationSection p = plugin.conf().getConfigurationSection("world.properties");
        ConfigurationSection paste = plugin.conf().getConfigurationSection("island.paste");

        map.setValue(SlimeProperties.DIFFICULTY, p != null ? p.getString("difficulty", "normal") : "normal");
        map.setValue(SlimeProperties.ALLOW_MONSTERS, p == null || p.getBoolean("allow-monsters", true));
        map.setValue(SlimeProperties.ALLOW_ANIMALS, p == null || p.getBoolean("allow-animals", true));
        map.setValue(SlimeProperties.PVP, p != null && p.getBoolean("pvp", false));
        map.setValue(SlimeProperties.ENVIRONMENT, p != null ? p.getString("environment", "normal") : "normal");
        map.setValue(SlimeProperties.WORLD_TYPE, p != null ? p.getString("world-type", "default") : "default");
        map.setValue(SlimeProperties.DEFAULT_BIOME, p != null ? p.getString("default-biome", "minecraft:plains") : "minecraft:plains");

        if (paste != null) {
            map.setValue(SlimeProperties.SPAWN_X, paste.getInt("x", 0));
            map.setValue(SlimeProperties.SPAWN_Y, paste.getInt("y", 100));
            map.setValue(SlimeProperties.SPAWN_Z, paste.getInt("z", 0));
        }
        return map;
    }

    // run supplier on the main thread, completing the returned future with its result
    private <T> CompletableFuture<T> onMain(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            plugin.reloadSafe().next(task);
        }
        return future;
    }
}
