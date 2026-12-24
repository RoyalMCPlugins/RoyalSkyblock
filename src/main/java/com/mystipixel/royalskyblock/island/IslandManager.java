package com.mystipixel.royalskyblock.island;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.IslandCreateEvent;
import com.mystipixel.royalskyblock.api.IslandLoadEvent;
import com.mystipixel.royalskyblock.api.IslandCatchupEvent;
import com.mystipixel.royalskyblock.api.IslandDeleteEvent;
import com.mystipixel.royalskyblock.api.IslandPreDeleteEvent;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.message.ReasonException;
import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.VersionPoller;
import com.mystipixel.royalskyblock.data.IslandHostLock;
import com.mystipixel.royalskyblock.data.SqlStorage;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Creates islands (slime world plus starter), teleports players in, and deletes them. Islands belong
 * to profiles; who may build resolves through {@link com.mystipixel.royalskyblock.profile.ProfileManager}.
 */
public final class IslandManager {

    private final RoyalSkyblockPlugin plugin;
    private final Storage storage;
    private final IslandWorldService worlds;
    private final com.mystipixel.royalskyblock.world.IslandTrash trash;

    private final Map<UUID, Island> byId = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> profileToIsland = new ConcurrentHashMap<>();
    // profiles the store had no island for, until when (millis); expires so one made on another server shows up
    private final Map<UUID, Long> noIsland = new ConcurrentHashMap<>();
    private static final long NO_ISLAND_TTL_MILLIS = 30_000L;
    // profiles a placeholder peek is looking up on the database thread
    private final Set<UUID> peeking = ConcurrentHashMap.newKeySet();
    // in-flight creations, so two rapid ensureIsland calls can't both allocate a world
    private final Map<UUID, CompletableFuture<Island>> creating = new ConcurrentHashMap<>();
    // null on stores nothing else writes to (eco storage)
    private volatile @Nullable VersionPoller<UUID> poller;
    // loads in flight by island, so a second request joins the first: the server refuses to load a world twice
    private final Map<UUID, CompletableFuture<World>> loading = new ConcurrentHashMap<>();

    // islands this server is claiming or loading right now, with how many loads are in flight for each
    private final Map<UUID, Integer> claiming = new ConcurrentHashMap<>();
    // world uid to the island id its name carries, or NOT_ISLAND; cleared when the config (and so the prefix) changes
    private final Map<UUID, UUID> worldToIsland = new ConcurrentHashMap<>();
    private static final UUID NOT_ISLAND = new UUID(0L, 0L);
    private volatile @Nullable FileConfiguration prefixFrom;

    public IslandManager(RoyalSkyblockPlugin plugin, Storage storage, IslandWorldService worlds) {
        this.plugin = plugin;
        this.storage = storage;
        this.worlds = worlds;
        this.trash = new com.mystipixel.royalskyblock.world.IslandTrash(plugin);
    }

    /** The island trash, where deleted worlds are archived. */
    public com.mystipixel.royalskyblock.world.IslandTrash trash() {
        return trash;
    }

    public @Nullable Island getIsland(UUID islandId) {
        Island cached = byId.get(islandId);
        if (cached != null) {
            return cached;
        }
        Island loaded = storage.getIsland(islandId);
        if (loaded != null) {
            cache(loaded);
        }
        return loaded;
    }

    /**
     * The profile's island. A profile found to have none is remembered for a short while, so callers on hot paths
     * (perks, holders, menus) don't query again each time; use {@link #getIslandByProfileFresh} before creating one.
     */
    public @Nullable Island getIslandByProfile(UUID profileId) {
        UUID cached = profileToIsland.get(profileId);
        if (cached != null) {
            return getIsland(cached);
        }
        if (knownMissing(profileId)) {
            return null;
        }
        Island island = storage.getIslandByProfile(profileId);
        if (island != null) {
            cache(island);
        } else {
            markMissing(profileId);
        }
        return island;
    }

    /** The island if it is cached here, never touching the store. */
    public @Nullable Island cachedIsland(UUID islandId) {
        return byId.get(islandId);
    }

    /** As {@link #getIslandByProfile}, but asks the store even when the profile was recently seen with no island. */
    public @Nullable Island getIslandByProfileFresh(UUID profileId) {
        noIsland.remove(profileId);
        return getIslandByProfile(profileId);
    }

    /**
     * The profile's island if it is cached, never touching the store; for placeholders, which may run off the
     * main thread. A miss starts a lookup on the database thread, so a later call finds it.
     */
    public @Nullable Island peekIslandByProfile(UUID profileId) {
        UUID cached = profileToIsland.get(profileId);
        if (cached != null) {
            return byId.get(cached);
        }
        if (knownMissing(profileId)) {
            return null;
        }
        DbExecutor db = plugin.db();
        if (db != null && peeking.add(profileId)) {
            db.submit("peek island of " + profileId, () -> storage.getIslandByProfile(profileId))
                    .whenCompleteAsync((island, error) -> {
                        peeking.remove(profileId);
                        // a create, load or delete on main while this ran knows better
                        if (error != null || profileToIsland.containsKey(profileId)) {
                            return;
                        }
                        if (island == null) {
                            markMissing(profileId);
                        } else if (!byId.containsKey(island.id())) {
                            cache(island);
                        }
                    }, db.mainThread());
        }
        return null;
    }

    /** Cache an island read off-thread before its player joined, unless a fresher copy is already here. Main thread. */
    public void preloaded(Island island) {
        if (!profileToIsland.containsKey(island.profileId()) && !byId.containsKey(island.id())) {
            cache(island);
        }
    }

    /** Forget that the profile had no island, e.g. when one of its members joins from another server. */
    public void forgetMissing(UUID profileId) {
        noIsland.remove(profileId);
    }

    private boolean knownMissing(UUID profileId) {
        Long until = noIsland.get(profileId);
        return until != null && until > System.currentTimeMillis();
    }

    private void markMissing(UUID profileId) {
        long now = System.currentTimeMillis();
        if (noIsland.size() > 1024) {
            noIsland.values().removeIf(until -> until <= now);
        }
        noIsland.put(profileId, now + NO_ISLAND_TTL_MILLIS);
    }

    /**
     * The island a world belongs to; each island's world is named {@code <prefix><islandId>}. A world named with
     * another prefix (the prefix was changed after it was made) is matched through the island's stored world
     * name, so existing islands stay protected, unloaded and saved.
     */
    public @Nullable Island getIslandByWorld(World world) {
        if (world == null) {
            return null;
        }
        FileConfiguration conf = plugin.conf();
        if (conf != prefixFrom || worldToIsland.size() > 4096) {
            worldToIsland.clear();
            prefixFrom = conf;
        }
        UUID islandId = worldToIsland.computeIfAbsent(world.getUID(), uid -> {
            UUID byPrefix = islandIdOf(world.getName(), conf.getString("world.world-name-prefix", "island_"));
            return NOT_ISLAND.equals(byPrefix) ? islandIdByStoredName(world.getName()) : byPrefix;
        });
        return islandId == null || NOT_ISLAND.equals(islandId) ? null : getIsland(islandId);
    }

    /** As {@link #getIslandByWorld}, but only from the cache, where the island of every loaded world is once it is ready. */
    public @Nullable Island cachedIslandByWorld(World world) {
        String name = world.getName();
        if (name.length() < 36) {
            return null;
        }
        try {
            Island island = byId.get(UUID.fromString(name.substring(name.length() - 36)));
            return island != null && name.equals(island.worldName()) ? island : null;
        } catch (IllegalArgumentException notAnIslandWorld) {
            return null;
        }
    }

    // An island world always ends in its island's id. NOT_ISLAND unless that island's stored world name is this
    // world; null (nothing remembered, asked again next time) when the store can't answer.
    private @Nullable UUID islandIdByStoredName(String worldName) {
        if (worldName.length() < 36) {
            return NOT_ISLAND;
        }
        UUID id;
        try {
            id = UUID.fromString(worldName.substring(worldName.length() - 36));
        } catch (IllegalArgumentException notAnIslandWorld) {
            return NOT_ISLAND;
        }
        Island island;
        try {
            island = getIsland(id);
        } catch (StorageException unknown) {
            return null;
        }
        return island != null && worldName.equals(island.worldName()) ? id : NOT_ISLAND;
    }

    private static UUID islandIdOf(String worldName, String prefix) {
        if (!worldName.startsWith(prefix)) {
            return NOT_ISLAND;
        }
        try {
            return UUID.fromString(worldName.substring(prefix.length()));
        } catch (IllegalArgumentException notAnIslandWorld) {
            return NOT_ISLAND;
        }
    }

    private void cache(Island island) {
        byId.put(island.id(), island);
        profileToIsland.put(island.profileId(), island.id());
        noIsland.remove(island.profileId());
        VersionPoller<UUID> poller = this.poller;
        if (poller != null) {
            poller.seen(island.id(), island.version());
        }
    }

    /**
     * Polls the cached islands' versions, so a change another server made to one shows up here within a few
     * seconds. Called from createTasks; a no-op unless the store is a shared (MySQL) one.
     */
    public void startVersionPoll(long periodTicks) {
        DbExecutor db = plugin.db();
        // a single SQLite server writes everything itself, so there is nothing to poll for
        if (!(storage instanceof SqlStorage sql) || !sql.shared() || db == null) {
            return;
        }
        VersionPoller<UUID> current = poller;
        if (current == null) {
            current = new VersionPoller<>(sql.dataSource(), db,
                    VersionPoller.byColumn("islands", "id", "version", UUID::fromString), this::reload);
            poller = current;
        }
        current.start(plugin, periodTicks, () -> List.copyOf(byId.keySet()));
    }

    // main thread: reread the changed islands on the database thread, then update the cached copies in place
    private void reload(Set<UUID> changed) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return;
        }
        Map<UUID, Integer> editsBefore = new HashMap<>();
        for (UUID id : changed) {
            Island cached = byId.get(id);
            if (cached != null) {
                editsBefore.put(id, cached.edits());
            }
        }
        db.submit("reload islands", () -> {
            Map<UUID, Island> fresh = new HashMap<>();
            for (UUID id : changed) {
                fresh.put(id, storage.getIsland(id));
            }
            return fresh;
        }).thenAcceptAsync(fresh -> fresh.forEach((id, island) -> {
            Island cached = byId.get(id);
            Integer before = editsBefore.get(id);
            if (cached != null && before != null && before != cached.edits()) {
                reload(Set.of(id));   // changed here since the read, which may not have that change yet
            } else {
                refresh(id, island);
            }
        }), db.mainThread());
    }

    // main thread; fresh is null when another server deleted the island
    private void refresh(UUID id, @Nullable Island fresh) {
        Island cached = byId.get(id);
        if (cached == null) {
            return;
        }
        if (fresh == null) {
            if (!worlds.isLoaded(cached.worldName())) {
                byId.remove(id);
                profileToIsland.remove(cached.profileId(), id);
            }
            return;
        }
        int radius = cached.radius();
        UUID profile = cached.profileId();
        boolean open = cached.isEnabled(IslandSetting.VISITORS_ALLOWED);
        cached.copyFrom(fresh);
        if (open && !cached.isEnabled(IslandSetting.VISITORS_ALLOWED)) {
            evacuateVisitors(cached, plugin.messages().raw("island.closed-to-visitors"));   // closed on another server
        }
        evacuateBanned(cached);
        if (!profile.equals(fresh.profileId())) {
            profileToIsland.remove(profile, id);
            profileToIsland.put(fresh.profileId(), id);
            noIsland.remove(fresh.profileId());
        }
        if (radius != fresh.radius() && worlds.isLoaded(cached.worldName())) {
            plugin.upgrades().reapplyBorder(cached);
        }
    }

    /**
     * Get the profile's island, creating it (world plus starter) if needed. A second call while the first
     * is still building joins the in-flight future rather than allocating another world.
     */
    public CompletableFuture<Island> ensureIsland(UUID profileId) {
        Island existing;
        try {
            existing = getIslandByProfileFresh(profileId);
        } catch (StorageException e) {
            // unknown is not absent: creating here would give the profile a second island
            return CompletableFuture.failedFuture(e);
        }
        if (existing != null) {
            return CompletableFuture.completedFuture(existing);
        }
        return creating.computeIfAbsent(profileId, id ->
                createIslandForProfile(id).whenComplete((island, error) -> creating.remove(id)));
    }

    /** Allocate a fresh slime world + starter island for a profile and persist it. Does not teleport. */
    public CompletableFuture<Island> createIslandForProfile(UUID profileId) {
        UUID islandId = UUID.randomUUID();
        String prefix = plugin.conf().getString("world.world-name-prefix", "island_");
        String worldName = prefix + islandId;

        ConfigurationSection paste = section("island.paste");
        ConfigurationSection homeOff = section("island.home-offset");
        int px = paste != null ? paste.getInt("x", 0) : 0;
        int py = paste != null ? paste.getInt("y", 100) : 100;
        int pz = paste != null ? paste.getInt("z", 0) : 0;
        int startingRadius = plugin.conf().getInt("island.starting-radius", 50);
        long now = Instant.now().toEpochMilli();

        beginClaim(islandId);
        return claimHost(islandId, false)
                .thenCompose(claim -> worlds.createIsland(worldName))
                .thenCompose(world -> onMain(() -> {
                    // prefer a WorldEdit/FAWE schematic; fall back to the code-generated starter
                    String schematic = plugin.conf().getString("island.starter.schematic", "default");
                    if (!plugin.schematics().tryPasteSchematic(world, px, py, pz, schematic)) {
                        StarterIslandBuilder.paste(world, px, py, pz, section("island.starter"), plugin.getLogger());
                    }

                    double hx = px + (homeOff != null ? homeOff.getInt("x", 0) : 0) + 0.5;
                    double hy = py + (homeOff != null ? homeOff.getInt("y", 1) : 1);
                    double hz = pz + (homeOff != null ? homeOff.getInt("z", 0) : 0) + 0.5;
                    float yaw = homeOff != null ? (float) homeOff.getDouble("yaw", 0) : 0f;
                    float pitch = homeOff != null ? (float) homeOff.getDouble("pitch", 0) : 0f;
                    world.setSpawnLocation((int) hx, (int) hy, (int) hz);

                    Island island = new Island(islandId, profileId, worldName, now);
                    island.setRadius(startingRadius);
                    island.setHome(hx, hy, hz, yaw, pitch);
                    applyBorder(world, island);
                    plugin.worldRules().applyGameRules(world);
                    return island;
                }))
                .thenCompose(island -> {
                    // Save the starter build before the row exists: a row pointing at an unsaved world would put the
                    // player in the void after a crash. Then await the row: an island only in the cache is gone after
                    // a restart and the profile would get a second one. On either failure the fresh world is removed
                    // so a retry starts clean.
                    return worlds.saveIsland(worldName).handle((saved, saveError) -> {
                        if (saveError != null) {
                            Throwable cause = saveError instanceof CompletionException && saveError.getCause() != null
                                    ? saveError.getCause() : saveError;
                            throw new CompletionException(new IllegalStateException(
                                    "the starter island could not be saved: " + cause.getMessage(), cause));
                        }
                        return saved;
                    }).thenCompose(saved -> runAsyncFuture(() -> {
                        if (!storage.insertIsland(island)) {
                            throw new IllegalStateException("the new island could not be saved to the database");
                        }
                    })).thenApply(ignored -> {
                        cache(island);
                        return island;
                    }).exceptionallyCompose(error -> worlds.deleteIsland(worldName)
                            .handle((ignored, cleanupError) -> null)
                            .thenCompose(ignored -> CompletableFuture.<Island>failedFuture(error)))
                            .thenCompose(created -> onMain(() -> {
                        World world = Bukkit.getWorld(worldName);
                        if (world != null) {
                            Bukkit.getPluginManager().callEvent(new IslandCreateEvent(islandId, profileId, world));
                            Bukkit.getPluginManager().callEvent(new IslandLoadEvent(islandId, profileId, world));
                        }
                        return created;
                    }));
                })
                .whenComplete((island, error) -> endClaim(islandId, worldName, error));
    }

    // Every path that loads an island must go through here, not worlds.loadIsland directly, or the
    // island loses its offline catch-up and is not claimed for this server.
    private CompletableFuture<World> loadWithCatchup(Island island) {
        if (worlds.isLoaded(island.worldName())) {
            // already hosted here; the heartbeat keeps the claim alive
            return worlds.loadIsland(island.worldName()).thenCompose(world -> onMain(() -> {
                plugin.unloads().forget(island.worldName());
                return world;
            }));
        }
        UUID id = island.id();
        CompletableFuture<World> load = new CompletableFuture<>();
        CompletableFuture<World> running = loading.putIfAbsent(id, load);
        if (running != null) {
            return running;
        }
        claimAndLoad(island).whenComplete((world, error) -> {
            loading.remove(id);
            if (error != null) {
                load.completeExceptionally(error);
            } else {
                load.complete(world);
            }
        });
        return load;
    }

    private CompletableFuture<World> claimAndLoad(Island island) {
        UUID id = island.id();
        beginClaim(id);
        int edits = island.edits();
        return claimHost(id, true)
                .thenCompose(claim -> worlds.loadIsland(island.worldName())
                        .thenCompose(world -> onMain(() -> takeFresh(island, claim.fresh(), edits))
                                .thenCompose(taken -> taken).thenApply(ignored -> world))
                        .thenCompose(world -> onMain(() -> {
                    plugin.unloads().forget(island.worldName());
                    plugin.worldRules().applyGameRules(world);
                    fireCatchup(island, world, claim.unloadedAt());
                    plugin.upgrades().onIslandLoaded(island);
                    Bukkit.getPluginManager().callEvent(new IslandLoadEvent(id, island.profileId(), world));
                    return world;
                })))
                .whenComplete((world, error) -> endClaim(id, island.worldName(), error));
    }

    // Copies what the last host saved over this server's old copy. A row read before a change made here meanwhile
    // (someone banned while the world was loading) would undo it, so it is read again. Main thread.
    private CompletableFuture<Void> takeFresh(Island island, @Nullable Island fresh, int editsAtRead) {
        DbExecutor db = plugin.db();
        if (fresh == null || db == null) {
            return CompletableFuture.completedFuture(null);
        }
        int edits = island.edits();
        if (edits == editsAtRead) {
            island.copyFrom(fresh);
            return CompletableFuture.completedFuture(null);
        }
        return db.submit("read island " + island.id(), () -> storage.getIsland(island.id()))
                .thenCompose(again -> onMain(() -> takeFresh(island, again, edits)))
                .thenCompose(taken -> taken);
    }

    private record Claim(long unloadedAt, @Nullable Island fresh, @Nullable String hostedOn) {
    }

    // Claims the island for this server on the database thread. When loading, also takes the unload stamp
    // (so only this load pays that catch-up) and rereads the row.
    private CompletableFuture<Claim> claimHost(UUID islandId, boolean loading) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("RoyalSkyblock is shutting down"));
        }
        IslandHostLock hosts = storage instanceof SqlStorage sql ? sql.hosts() : null;
        return db.submit("claim island " + islandId, () -> {
            if (hosts != null && !hosts.tryAcquireOrRenew(islandId)) {
                String holder = hosts.holderOf(islandId);
                return new Claim(0, null, holder != null ? holder : "?");
            }
            if (!loading) {
                return new Claim(0, null, null);
            }
            return new Claim(storage.claimUnloadStamp(islandId), storage.getIsland(islandId), null);
        }).thenCompose(claim -> claim.hostedOn() == null ? CompletableFuture.completedFuture(claim)
                : CompletableFuture.failedFuture(new IslandHostedElsewhereException(islandId, claim.hostedOn())));
    }

    private void beginClaim(UUID islandId) {
        claiming.merge(islandId, 1, Integer::sum);
    }

    // a failed load or create gives the island back, unless another load here got it loaded meanwhile
    private void endClaim(UUID islandId, String worldName, @Nullable Throwable error) {
        claiming.computeIfPresent(islandId, (id, loads) -> loads > 1 ? loads - 1 : null);
        if (error != null && IslandHostedElsewhereException.find(error) == null) {
            onMain(() -> {
                if (!worlds.isLoaded(worldName) && !claiming.containsKey(islandId)) {
                    releaseHost(islandId);
                }
                return null;
            });
        }
    }

    /**
     * Whether a save of this world may be written: false once another server has taken the island, whose copy a
     * save from here would overwrite. True for worlds that are not islands. Reads the database.
     */
    public boolean maySave(String worldName) throws java.sql.SQLException {
        if (!(storage instanceof SqlStorage sql) || !sql.shared()) {
            return true;
        }
        UUID islandId = islandIdOf(worldName,
                plugin.conf().getString("world.world-name-prefix", "island_"));
        if (NOT_ISLAND.equals(islandId)) {
            islandId = islandIdByStoredName(worldName);
        }
        if (islandId == null) {
            throw new java.sql.SQLException("the island of world " + worldName + " could not be looked up");
        }
        return NOT_ISLAND.equals(islandId) || sql.hosts().renewIfHeld(islandId);
    }

    /** Lets another server host the island at once. Call after its world is unloaded here. */
    public void releaseHost(UUID islandId) {
        if (!(storage instanceof SqlStorage sql)) {
            return;
        }
        plugin.writeAsync(() -> {
            try {
                sql.hosts().release(islandId);
            } catch (java.sql.SQLException e) {
                plugin.getLogger().warning("Could not release island " + islandId + "; another server can host it"
                        + " once the claim expires: " + e.getMessage());
            }
        });
    }

    /**
     * Runs a targeted update of the island on the database thread. Main thread. When nobody else wrote the row
     * in between, the version it returns is marked as seen, so the poll does not reload this server's own
     * change (a reload of a row read before a later local change would briefly undo that change).
     */
    public void writeIsland(Island island, java.util.function.LongSupplier update) {
        island.edited();
        DbExecutor db = plugin.db();
        if (db == null) {
            update.getAsLong();
            return;
        }
        db.submit("write island", update::getAsLong).whenCompleteAsync((version, error) -> {
            if (error != null) {
                plugin.getLogger().warning("Could not save island " + island.id() + ": " + error.getMessage());
            } else {
                ownWrite(island, version);
            }
        }, db.mainThread());
    }

    // main thread
    private void ownWrite(Island island, long version) {
        if (version <= 0 || version != island.version() + 1) {
            return;                              // failed, or another server wrote too: let the poll reload it
        }
        island.setVersion(version);
        VersionPoller<UUID> current = poller;
        if (current != null) {
            current.seen(island.id(), version);
        }
    }

    /**
     * Drops the profile's island from the cache unless its world is loaded or being loaded or created here.
     * False when it was kept. Main thread.
     */
    public boolean forgetIfUnloaded(UUID profileId) {
        noIsland.remove(profileId);
        if (creating.containsKey(profileId)) {
            return false;
        }
        UUID id = profileToIsland.get(profileId);
        if (id == null) {
            return true;
        }
        Island island = byId.get(id);
        if (island != null && (worlds.isLoaded(island.worldName()) || claiming.containsKey(id))) {
            return false;
        }
        byId.remove(id);
        profileToIsland.remove(profileId, id);
        VersionPoller<UUID> current = poller;
        if (current != null) {
            current.forget(id);
        }
        return true;
    }

    /** Ids of the islands whose world is loaded here. Main thread. */
    public Set<UUID> hostedIslandIds() {
        Set<UUID> hosted = new java.util.HashSet<>();
        for (Island island : byId.values()) {
            if (worlds.isLoaded(island.worldName())) {
                hosted.add(island.id());
            }
        }
        return hosted;
    }

    /**
     * Another server took these islands while this one still had them loaded (its claims lapsed, e.g. during a
     * database outage). The other host's copy wins: move everyone off and unload without saving. Main thread.
     */
    public void hostLost(Set<UUID> islandIds) {
        for (UUID id : islandIds) {
            Island island = byId.get(id);
            if (island == null || !worlds.isLoaded(island.worldName()) || claiming.containsKey(id)) {
                continue;
            }
            plugin.getLogger().severe("Island " + id + " was taken over by another server while loaded here;"
                    + " unloading it without saving, so changes made here since the last save are lost.");
            evacuate(island.worldName(), plugin.messages().raw("island.host-lost"));
            worlds.unloadIsland(island.worldName(), false).whenComplete((ignored, error) -> {
                if (error != null) {
                    plugin.getLogger().severe("Could not unload lost island " + island.worldName() + ": "
                            + error.getMessage());
                }
            });
        }
    }

    // fire IslandCatchupEvent for the downtime since unloadedAt, the stamp this load claimed; main thread
    private void fireCatchup(Island island, World world, long unloadedAt) {
        island.setUnloadedAt(0);
        if (unloadedAt <= 0) {
            return;                             // never unloaded, or another load already paid it
        }
        if (!plugin.conf().getBoolean("simulation.enabled", true)) {
            return;
        }
        long raw = Math.max(0, (System.currentTimeMillis() - unloadedAt) / 1000L);
        if (raw < 60) {
            return;                             // a hub round-trip owes the island nothing
        }
        long cap = Math.max(0, plugin.conf().getLong("simulation.max-offline-hours", 24)) * 3600L;
        long simulated = cap > 0 ? Math.min(raw, cap) : raw;
        if (simulated <= 0) {
            return;
        }
        plugin.getServer().getPluginManager().callEvent(
                new IslandCatchupEvent(island, world, simulated, raw));
    }

    /** Load the island's world (if needed) and teleport the player to its home. */
    public CompletableFuture<Boolean> teleportToIsland(Player player, Island island) {
        return loadWithCatchup(island)
                .thenCompose(world -> onMain(() -> {
                    applyBorder(world, island);
                    teleportTo(player, island);
                    return true;
                }));
    }

    private void teleportTo(Player player, Island island) {
        Location home = island.homeLocation();
        if (home == null) {
            plugin.messages().send(player, "island.world-not-loaded");
            return;
        }
        player.teleport(safeLocation(home));
    }

    /** Load the island world and teleport a visitor to its guest spawn (or home if none is set). */
    public CompletableFuture<Boolean> teleportVisitor(Player player, Island island) {
        return loadWithCatchup(island)
                .thenCompose(world -> onMain(() -> {
                    applyBorder(world, island);
                    Location loc = island.guestOrHomeLocation();
                    if (loc == null) {
                        plugin.messages().send(player, "island.world-not-loaded");
                        return false;
                    }
                    player.teleport(safeLocation(loc));
                    return true;
                }));
    }

    private Location safeLocation(Location base) {
        int scan = plugin.conf().getInt("teleport.safe-scan-height", 8);
        World world = base.getWorld();
        if (world == null) {
            return base;
        }
        int bx = base.getBlockX();
        int bz = base.getBlockZ();
        for (int dy = 0; dy <= scan; dy++) {
            int y = base.getBlockY() + dy;
            Block feet = world.getBlockAt(bx, y, bz);
            Block head = world.getBlockAt(bx, y + 1, bz);
            Block below = world.getBlockAt(bx, y - 1, bz);
            if (feet.getType() == Material.AIR && head.getType() == Material.AIR && below.getType().isSolid()) {
                return new Location(world, bx + 0.5, y, bz + 0.5, base.getYaw(), base.getPitch());
            }
        }
        return base;
    }

    /**
     * Evacuate the island, archive its world to the trash, then remove it from the store and its row.
     * An archive failure aborts the whole delete, and caches are cleared only once everything committed,
     * so a failed delete leaves a working island.
     */
    /**
     * Takes the island's host claim before a delete, so the caller can wait for it before changing anything
     * else: fails with {@link IslandHostedElsewhereException} while another server has it loaded. Completes on
     * the main thread. deleteIsland releases the claim when it finishes.
     */
    /**
     * Tells other plugins the island is about to be deleted. Null when the delete may go on, otherwise why a
     * plugin refused it. Main thread, with this server holding the island.
     */
    public @Nullable Reason askDelete(Island island, IslandPreDeleteEvent.Cause cause, @Nullable UUID actor) {
        IslandPreDeleteEvent event = new IslandPreDeleteEvent(island.id(), island.profileId(), island.worldName(),
                cause, actor);
        plugin.getServer().getPluginManager().callEvent(event);
        if (!event.isCancelled()) {
            return null;
        }
        String why = event.getDenyMessage();
        return why == null || why.isBlank()
                ? new Reason("delete.errors.plugin-busy")
                : new Reason("delete.errors.plugin-refused", "reason", why);
    }

    /** Gives up a claim taken with {@link #claimForDelete} when the delete does not go ahead. */
    public void releaseUnusedDeleteClaim(UUID islandId) {
        Island island = getIsland(islandId);
        if (island != null && !worlds.isLoaded(island.worldName())) {
            releaseHost(islandId);
        }
    }

    public CompletableFuture<Void> claimForDelete(UUID islandId) {
        Island island = getIsland(islandId);
        if (island == null || worlds.isLoaded(island.worldName())) {
            return CompletableFuture.completedFuture(null);
        }
        return claimHost(islandId, false).thenCompose(claim -> onMain(() -> (Void) null));
    }

    public CompletableFuture<Void> deleteIsland(UUID islandId) {
        return deleteIsland(islandId, null, null);
    }

    /**
     * As {@link #deleteIsland(UUID)}, first asking other plugins through {@link IslandPreDeleteEvent}; one
     * that cancels fails the result with a {@link ReasonException} and leaves the island as it was. A null
     * {@code cause} means the caller already asked (see {@link #askDelete}).
     */
    public CompletableFuture<Void> deleteIsland(UUID islandId, @Nullable IslandPreDeleteEvent.Cause cause,
                                                @Nullable UUID actor) {
        Island island = getIsland(islandId);
        if (island == null) {
            return CompletableFuture.completedFuture(null);
        }
        String worldName = island.worldName();

        // claimed first: deleting an island another server has loaded would let that server save it back
        CompletableFuture<?> claimed = worlds.isLoaded(worldName) ? CompletableFuture.completedFuture(null)
                : claimHost(islandId, false);
        return claimed.thenCompose(c -> onMain(() -> {
            Reason refused = cause == null ? null : askDelete(island, cause, actor);
            if (refused != null) {
                throw new ReasonException(refused);
            }
            evacuate(worldName, plugin.messages().raw("delete.evicted"));
            return (Void) null;
        })).thenCompose(ignored -> worlds.unloadIsland(worldName, true))   // final save, then a fresh archive
                .thenCompose(ignored -> runAsyncFuture(() -> {
                    try {
                        // what staff delete can always be restored, also with the trash switched off
                        trash.archive(worldName, cause == IslandPreDeleteEvent.Cause.ADMIN);
                    } catch (Exception e) {
                        throw new RuntimeException("Could not archive the island before deleting it, so "
                                + "the delete was aborted and the island is untouched: " + e.getMessage(), e);
                    }
                }))
                // Row before world: a row failure aborts with the island intact, and a world failure afterwards only
                // leaves an archived, unreferenced world that /is admin orphans finds.
                .thenCompose(ignored -> runAsyncFuture(() -> {
                    if (!storage.deleteIsland(islandId)) {
                        throw new IllegalStateException("its database row could not be removed, so the delete was"
                                + " aborted and the island is untouched");
                    }
                }))
                .thenRun(() -> {
                    byId.remove(islandId);
                    profileToIsland.remove(island.profileId());
                })
                .thenCompose(ignored -> onMain(() -> {
                    plugin.getServer().getPluginManager().callEvent(
                            new IslandDeleteEvent(islandId, island.profileId(), worldName));
                    return (Void) null;
                }))
                .thenCompose(ignored -> worlds.deleteIsland(worldName).exceptionally(error -> {
                    plugin.getLogger().warning("Island " + islandId + " is deleted, but its world " + worldName
                            + " could not be removed (" + error.getMessage() + "). It is archived in the trash;"
                            + " /is admin orphans purge will clear it.");
                    return null;
                }))
                .whenComplete((ignored, error) -> {
                    if (error == null || !worlds.isLoaded(worldName)) {
                        releaseHost(islandId);
                    }
                });
    }

    /**
     * Restore archived world bytes into the store under a fresh island id and give the profile a row
     * pointing at it. Home and radius come from config like a new island's; upgrades and level history
     * are not restored.
     */
    public CompletableFuture<Island> restoreIsland(UUID profileId, byte[] worldData) {
        UUID islandId = UUID.randomUUID();
        String prefix = plugin.conf().getString("world.world-name-prefix", "island_");
        String worldName = prefix + islandId;

        ConfigurationSection paste = section("island.paste");
        ConfigurationSection homeOff = section("island.home-offset");
        int px = paste != null ? paste.getInt("x", 0) : 0;
        int py = paste != null ? paste.getInt("y", 100) : 100;
        int pz = paste != null ? paste.getInt("z", 0) : 0;
        double hx = px + (homeOff != null ? homeOff.getInt("x", 0) : 0) + 0.5;
        double hy = py + (homeOff != null ? homeOff.getInt("y", 1) : 1);
        double hz = pz + (homeOff != null ? homeOff.getInt("z", 0) : 0) + 0.5;
        float yaw = homeOff != null ? (float) homeOff.getDouble("yaw", 0) : 0f;
        float pitch = homeOff != null ? (float) homeOff.getDouble("pitch", 0) : 0f;
        int startingRadius = plugin.conf().getInt("island.starting-radius", 50);
        long now = Instant.now().toEpochMilli();

        Island island = new Island(islandId, profileId, worldName, now);
        island.setRadius(startingRadius);
        island.setHome(hx, hy, hz, yaw, pitch);
        // claimed like a new island, so no other server can load the id before its row exists
        beginClaim(islandId);
        return claimHost(islandId, false)
                .thenCompose(claim -> runAsyncFuture(() -> {
                    try {
                        worlds.importWorld(worldName, worldData);
                    } catch (Exception e) {
                        throw new RuntimeException("Could not import the archived world: " + e.getMessage(), e);
                    }
                }))
                .thenCompose(imported -> runAsyncFuture(() -> {
                    if (!storage.insertIsland(island)) {
                        throw new IllegalStateException("the restored island could not be saved to the database");
                    }
                }).exceptionallyCompose(error -> worlds.deleteIsland(worldName)
                        .handle((ignored, cleanupError) -> null)
                        .thenCompose(ignored -> CompletableFuture.<Void>failedFuture(error))))
                .thenCompose(ignored -> onMain(() -> {
                    cache(island);
                    return island;
                }))
                .whenComplete((restored, error) -> {
                    endClaim(islandId, worldName, error);
                    if (error == null) {
                        // imported, not loaded: free for whichever server loads it first
                        onMain(() -> {
                            if (!worlds.isLoaded(worldName) && !claiming.containsKey(islandId)) {
                                releaseHost(islandId);
                            }
                            return null;
                        });
                    }
                });
    }

    /** Move everyone in the named world to the configured spawn/hub. Main thread only. */
    public void evacuate(String worldName, String message) {
        evacuate(worldName, message, player -> true);
    }

    /** Whether the island keeps this player out. Roster members and staff with the bypass permission always may enter. */
    public boolean isBanned(Player player, Island island) {
        if (!island.isBanned(player.getUniqueId()) || player.hasPermission("royalskyblock.bypass")) {
            return false;
        }
        Profile profile = plugin.profiles().getProfile(island.profileId());
        return profile == null || !profile.isMember(player.getUniqueId());
    }

    /** Sends the players this island bans to spawn. */
    public void evacuateBanned(Island island) {
        evacuate(island.worldName(), plugin.messages().raw("island.guests.banned-you"), player -> isBanned(player, island));
    }

    /** Sends everyone who is not on the island's roster to spawn. Staff with the bypass permission stay. */
    public void evacuateVisitors(Island island, String message) {
        Profile profile = plugin.profiles().getProfile(island.profileId());
        evacuate(island.worldName(), message, player -> !player.hasPermission("royalskyblock.bypass")
                && (profile == null || !profile.isMember(player.getUniqueId())));
    }

    private void evacuate(String worldName, String message, java.util.function.Predicate<Player> leaves) {
        World world = plugin.getServer().getWorld(worldName);
        if (world == null || world.getPlayers().isEmpty()) {
            return;
        }
        Location fallback = resolveSpawnLocation();
        for (Player online : new ArrayList<>(world.getPlayers())) {
            if (!leaves.test(online)) {
                continue;
            }
            if (fallback != null) {
                online.teleport(fallback);
            }
            if (message != null && !message.isEmpty()) {
                online.sendMessage(com.mystipixel.royalskyblock.util.Text.color(message));
            }
        }
    }

    public @Nullable Location resolveSpawnLocation() {
        String worldName = plugin.conf().getString("spawn.world", "world");
        World world = plugin.getServer().getWorld(worldName);
        if (world == null) {
            List<World> worldList = plugin.getServer().getWorlds();
            if (worldList.isEmpty()) {
                return null;
            }
            plugin.getLogger().warning("spawn.world '" + worldName + "' is not loaded; using '"
                    + worldList.get(0).getName() + "' spawn instead.");
            return worldList.get(0).getSpawnLocation();
        }
        if (plugin.conf().getBoolean("spawn.use-world-spawn", true)) {
            return world.getSpawnLocation();
        }
        return new Location(world,
                plugin.conf().getDouble("spawn.x", 0.5),
                plugin.conf().getDouble("spawn.y", 100.0),
                plugin.conf().getDouble("spawn.z", 0.5),
                (float) plugin.conf().getDouble("spawn.yaw", 0.0),
                (float) plugin.conf().getDouble("spawn.pitch", 0.0));
    }

    /** Send a player to the configured spawn/hub. Main thread only. */
    public void sendToSpawn(Player player) {
        Location spawn = resolveSpawnLocation();
        if (spawn != null) {
            player.teleport(spawn);
        }
    }

    private void applyBorder(World world, Island island) {
        // borders are per-player (see BorderService); the world's own border stays wide open
        world.getWorldBorder().setSize(59_999_968.0); // Bukkit's max world-border size
        plugin.borders().applyToWorld(world);
    }

    private @Nullable ConfigurationSection section(String path) {
        return plugin.conf().getConfigurationSection(path);
    }


    private CompletableFuture<Void> runAsyncFuture(Runnable runnable) {
        return CompletableFuture.runAsync(runnable, plugin.reloadSafe()::async);
    }

    private <T> CompletableFuture<T> onMain(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        if (plugin.getServer().isPrimaryThread()) {
            task.run();
        } else {
            // a lost step would leave the island loading, or being created or deleted, until a restart
            plugin.reloadSafe().next(task);
        }
        return future;
    }
}
