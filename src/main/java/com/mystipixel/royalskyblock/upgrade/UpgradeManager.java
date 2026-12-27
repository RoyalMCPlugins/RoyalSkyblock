package com.mystipixel.royalskyblock.upgrade;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.config.PluginEffects;
import com.mystipixel.royalskyblock.config.YamlFiles;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.hooks.RoyalMayorsHook;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.util.ReloadSafeTasks;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Loads upgrade tracks and applies upgrade effects to islands. Per-island tiers live on the
 * {@link Island} model; this manager owns the definitions, purchases and timers, and turning a tier into
 * a concrete effect.
 */
public final class UpgradeManager {

    /** Outcome of a start/skip purchase attempt. */
    public enum PurchaseResult {
        STARTED, COMPLETED, MAXED, IN_PROGRESS, NOT_IN_PROGRESS, NOT_SKIPPABLE, CANT_AFFORD, TIER_CHANGED, FAILED,
        GRANTS_NOTHING
    }

    // An instant tier is reserved like a timed one while the purchase is charged. Its row must not look
    // finished to a hosting server's tick in that window; if this server dies there, it completes after this.
    private static final long INSTANT_HOLD_MS = 5 * 60_000L;
    // how often an open upgrade menu rereads the timers of its island
    private static final long PENDING_REFRESH_MS = 5_000L;
    // the deepest mayor discount on a tier's cost; config can only make it shallower
    static final double MAYOR_COST_MIN = 0.5;
    private static final String MAYOR_COST_KEY = "upgrade_cost";

    private final RoyalSkyblockPlugin plugin;
    private final Map<String, UpgradeDef> upgrades = new LinkedHashMap<>();
    // track id to the file it was loaded from, so a file that fails to parse keeps its own tracks
    private final Map<String, String> sourceOf = new HashMap<>();
    private String minionTrack = "minions";
    // islandId:key to pending: the countdowns menus draw, not the source of truth (that is the database)
    private final Map<String, PendingUpgrade> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pendingFetchedAt = new ConcurrentHashMap<>();
    // islandId:key of kept timers whose track isn't loaded, already logged
    private final Set<String> reportedUnknown = ConcurrentHashMap.newKeySet();
    // database answers on their way to the main thread, where the purchase is charged or refunded. A lost one
    // would give a timed tier away: its reservation finishes like a paid one.
    private final ReloadSafeTasks answers;
    private final AtomicInteger unanswered = new AtomicInteger();
    // set and cleared on the main thread only
    private volatile boolean ticking;
    // ticks since the last pass; with no timer known to be due, the database is asked only every few seconds
    // (for timers started on other servers)
    private int idleTicks;
    private static final int IDLE_PASS_EVERY = 5;
    // database steps of the longest purchase (reserve, finish, reread the timers), with one to spare
    private static final int MAX_STEPS = 4;
    // how EconGuard groups what was paid for
    private static final String BUY = "upgrade";
    private static final String SKIP = "upgrade-skip";

    public UpgradeManager(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
        this.answers = new ReloadSafeTasks(plugin);
        reload();
    }

    // for the ledger, which staff read: the track's id, not its coloured menu name
    private static String tierName(UpgradeDef def, int tier) {
        return def.key() + " tier " + tier;
    }

    private static String pkey(UUID islandId, String upgradeKey) {
        return islandId + ":" + upgradeKey;
    }

    public @Nullable PendingUpgrade pendingFor(Island island, UpgradeDef def) {
        return pending.get(pkey(island.id(), def.key()));
    }

    /** Whether any countdown is known here: a cheap guard so idle menu ticks do no work. */
    public boolean hasAnyPending() {
        return !pending.isEmpty();
    }

    /** Rereads an island's timers when the copy here is older than a few seconds. Main thread. */
    public void refreshPendingIfStale(UUID islandId) {
        Long fetched = pendingFetchedAt.get(islandId);
        if (fetched == null || System.currentTimeMillis() - fetched >= PENDING_REFRESH_MS) {
            refreshPending(islandId);
        }
    }

    /** Rereads an island's timers, e.g. after it loaded here or a purchase on another server. Main thread. */
    public CompletableFuture<Void> refreshPending(UUID islandId) {
        pendingFetchedAt.put(islandId, System.currentTimeMillis());
        return onDb("read upgrade timers", () -> plugin.storage().getPending(islandId)).thenAccept(rows -> {
            pending.values().removeIf(p -> p.islandId().equals(islandId));
            for (PendingUpgrade p : rows) {
                pending.put(pkey(p.islandId(), p.upgradeKey()), p);
            }
        });
    }

    /** Called when an island world loads here: its timers now finish on this server. */
    public void onIslandLoaded(Island island) {
        refreshPending(island.id());
    }

    // runs work on the database thread and hands the result back on the main thread; inline at shutdown
    private <T> CompletableFuture<T> onDb(String name, Callable<T> work) {
        DbExecutor db = plugin.db();
        if (db == null) {
            try {
                return CompletableFuture.completedFuture(work.call());
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            }
        }
        unanswered.incrementAndGet();
        // handle, not thenApply: a failed future would skip a thenApplyAsync and run its dependents here, on
        // the database thread
        return db.submit(name, work).handleAsync((result, error) -> {
            if (error != null) {
                throw error instanceof CompletionException completion ? completion : new CompletionException(error);
            }
            return result;
        }, answer -> answers.next(() -> {
            unanswered.decrementAndGet();
            answer.run();
        }));
    }

    /** Goes on with the purchases whose answer a reload cancelled. From createTasks(). */
    public void resumePurchases() {
        answers.resume();
    }

    /**
     * Waits for purchases still in the database queue and charges, refunds or applies them here. Plugin
     * disable, main thread, before players and islands are saved.
     */
    public void finishPending() {
        DbExecutor db = plugin.db();
        // each answer may start the purchase's next step
        boolean drained = true;
        for (int step = 0; db != null && drained && step < MAX_STEPS && unanswered.get() > 0; step++) {
            try {
                db.submit("finish upgrade purchases", () -> {
                }).get(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                drained = false;
            } catch (ExecutionException | TimeoutException e) {
                plugin.getLogger().warning("Upgrade purchases still running at shutdown: " + e);
                drained = false;
            }
            answers.runWaiting();   // also after a timeout: these are reserved and not yet paid
        }
    }

    /** What this player pays now to start {@code tier}, after any mayor discount. Main thread. */
    public Cost price(Player player, UpgradeTier tier) {
        Cost base = tier.cost();
        if (base.isFree()) {
            return base;
        }
        double min = plugin.conf().getDouble("upgrades.mayor-cost-multiplier-min", MAYOR_COST_MIN);
        return discounted(base, costMultiplier(plugin.mayors().multiplier(player.getUniqueId(), MAYOR_COST_KEY), min));
    }

    static double costMultiplier(double raw, double configuredMin) {
        double min = Double.isFinite(configuredMin) ? Math.max(MAYOR_COST_MIN, Math.min(1.0, configuredMin)) : MAYOR_COST_MIN;
        return RoyalMayorsHook.clamp(raw, min, 1.0);
    }

    // rounded up: whole-number prices stay whole (command currencies), others keep cents
    static Cost discounted(Cost base, double multiplier) {
        if (multiplier >= 1.0 || base.isFree()) {
            return base;
        }
        double amount = base.amount() * multiplier;
        amount = base.amount() == Math.floor(base.amount())
                ? Math.ceil(amount - 1e-9)
                : Math.ceil(amount * 100.0 - 1e-6) / 100.0;
        return new Cost(base.currency(), Math.min(base.amount(), amount));
    }

    private static CompletableFuture<PurchaseResult> done(PurchaseResult result) {
        return CompletableFuture.completedFuture(result);
    }

    /**
     * Start the next tier. The tier is reserved in the database first (so a purchase on another server
     * can't sell it again), then the base cost is charged; an instant tier is applied at once. The future
     * completes on the main thread.
     */
    public CompletableFuture<PurchaseResult> start(Player player, Island island, UpgradeDef def) {
        return paying(player, begin(player, island, def));
    }

    // players with a purchase running, and how many: a charge or refund may still come
    private final Map<UUID, Integer> paying = new ConcurrentHashMap<>();

    /** Whether a purchase of this player's is still running (its money may yet move). */
    public boolean paying(UUID player) {
        return paying.containsKey(player);
    }

    private CompletableFuture<PurchaseResult> paying(Player player, CompletableFuture<PurchaseResult> purchase) {
        UUID uuid = player.getUniqueId();
        if (purchase.isDone()) {
            return purchase;
        }
        paying.merge(uuid, 1, Integer::sum);
        return purchase.whenComplete((result, error) ->
                paying.computeIfPresent(uuid, (key, count) -> count > 1 ? count - 1 : null));
    }

    /**
     * Whether a tier of this track would take the player's money for nothing: minion slots, where nothing on
     * this server grants them. Asked live, because extensions and plugins can come after the tracks are read.
     */
    public boolean grantsNothing(UpgradeDef def) {
        return grantsNothing(def, def.key().equals(minionTrack) && plugin.hasExtension("EcoMinions")
                && plugin.extensionEnabled("EcoMinions") && Bukkit.getPluginManager().isPluginEnabled("EcoMinions")
                || Bukkit.getPluginManager().isPluginEnabled("RoyalMinions"));
    }

    /** The track the EcoMinions extension adds to its island limit, from its config.yml; "" for none. */
    static String minionTrack(ConfigurationSection extension) {
        return extension.getBoolean("island-limit.enabled", true)
                ? extension.getString("island-limit.upgrade", "minions").trim().toLowerCase(Locale.ROOT) : "";
    }

    static boolean grantsNothing(UpgradeDef def, boolean minionSlots) {
        return def.effect() == UpgradeEffect.MINIONS && !minionSlots && !def.ownEffects();
    }

    private CompletableFuture<PurchaseResult> begin(Player player, Island island, UpgradeDef def) {
        if (grantsNothing(def)) {
            return done(PurchaseResult.GRANTS_NOTHING);
        }
        int current = island.upgradeTier(def.key());
        UpgradeTier next = current >= def.maxTier() ? null : def.nextTier(current);
        if (next == null) {
            return done(PurchaseResult.MAXED);
        }
        if (pendingFor(island, def) != null) {
            return done(PurchaseResult.IN_PROGRESS);
        }
        // priced once here on the main thread, the same way the menu shows it
        Cost price = price(player, next);
        if (!plugin.currency().canAfford(player, price)) {
            return done(PurchaseResult.CANT_AFFORD);
        }
        long now = System.currentTimeMillis();
        PendingUpgrade reservation = new PendingUpgrade(island.id(), def.key(), current + 1,
                now + (next.isInstant() ? INSTANT_HOLD_MS : next.timeSeconds() * 1000L));
        return onDb("reserve upgrade", () -> plugin.storage().reservePending(reservation, current))
                .thenCompose(reserved -> switch (reserved) {
                    case RESERVED -> chargeReserved(player, island, def, next, price, reservation);
                    // answered once the countdown is known here, so the message shows the time left
                    case IN_PROGRESS -> refreshPending(island.id())
                            .handle((ignored, error) -> PurchaseResult.IN_PROGRESS);
                    case TIER_CHANGED -> done(PurchaseResult.TIER_CHANGED);
                    case FAILED -> done(PurchaseResult.FAILED);
                });
    }

    // main thread, with the tier reserved: charge, then start the timer or finish an instant tier
    private CompletableFuture<PurchaseResult> chargeReserved(Player player, Island island, UpgradeDef def,
                                                             UpgradeTier next, Cost price, PendingUpgrade reservation) {
        String item = tierName(def, reservation.targetTier());
        if (!player.isOnline() || !plugin.currency().canAfford(player, price)
                || !plugin.currency().charge(player, price, BUY, item)) {
            plugin.writeAsync(() -> plugin.storage().deletePending(island.id(), def.key()));
            return done(PurchaseResult.CANT_AFFORD);
        }
        if (!next.isInstant()) {
            pending.put(pkey(island.id(), def.key()), reservation);
            // fired on purchase, not completion: a timed upgrade can finish with nobody online, and a trigger
            // needs a player
            com.mystipixel.royalskyblock.libreforge.IslandTriggers.upgradePurchased(
                    player, def.key(), reservation.targetTier());
            return done(PurchaseResult.STARTED);
        }
        Integer radius = radiusFor(def, reservation.targetTier());
        return onDb("finish upgrade", () -> plugin.storage().completePending(reservation, radius))
                .handle((completed, error) -> {
                    if (error != null) {
                        // no refund: the paid reservation is still stored, so the tier comes when it runs out
                        plugin.getLogger().warning("Upgrade " + def.key() + " on island " + island.id()
                                + " is paid but could not be finished yet; it finishes within a few minutes: "
                                + error.getMessage());
                        pending.put(pkey(island.id(), def.key()), reservation);
                        return PurchaseResult.IN_PROGRESS;
                    }
                    if (!completed) {
                        plugin.currency().refund(player, price, BUY, item);
                        return PurchaseResult.FAILED;
                    }
                    applyTier(island, def, reservation.targetTier());
                    com.mystipixel.royalskyblock.libreforge.IslandTriggers.upgradePurchased(
                            player, def.key(), reservation.targetTier());
                    return PurchaseResult.COMPLETED;
                });
    }

    /** Pay the skip cost to finish an in-progress upgrade now. The future completes on the main thread. */
    public CompletableFuture<PurchaseResult> skip(Player player, Island island, UpgradeDef def) {
        return paying(player, payToSkip(player, island, def));
    }

    private CompletableFuture<PurchaseResult> payToSkip(Player player, Island island, UpgradeDef def) {
        UUID islandId = island.id();
        return onDb("read upgrade timer", () -> plugin.storage().getPending(islandId)).thenCompose(rows -> {
            PendingUpgrade pu = rows.stream().filter(p -> p.upgradeKey().equals(def.key())).findFirst().orElse(null);
            if (pu == null) {
                pending.remove(pkey(islandId, def.key()));
                return done(PurchaseResult.NOT_IN_PROGRESS);
            }
            UpgradeTier target = def.tier(pu.targetTier());
            // no skip-cost means the wait can't be skipped (the menu doesn't offer it), not that skipping is free
            boolean elapsed = pu.isDone(System.currentTimeMillis());
            if (target == null || !elapsed && (!def.canBuy(pu.targetTier()) || target.skipCost().isFree())) {
                return done(PurchaseResult.NOT_SKIPPABLE);
            }
            // nothing left to skip: it only waits for its island to load somewhere
            if (!elapsed && grantsNothing(def)) {
                return done(PurchaseResult.GRANTS_NOTHING);
            }
            Cost skipCost = elapsed ? new Cost(target.skipCost().currency(), 0) : target.skipCost();
            String item = tierName(def, pu.targetTier());
            if (!player.isOnline() || !plugin.currency().canAfford(player, skipCost)
                    || !plugin.currency().charge(player, skipCost, SKIP, item)) {
                return done(PurchaseResult.CANT_AFFORD);
            }
            Integer radius = radiusFor(def, pu.targetTier());
            return onDb("finish upgrade", () -> plugin.storage().completePending(pu, radius)).handle((completed, error) -> {
                if (error != null) {
                    plugin.currency().refund(player, skipCost, SKIP, item);
                    plugin.getLogger().warning("Could not skip upgrade " + def.key() + " on island " + islandId
                            + " (the cost was refunded): " + error.getMessage());
                    return PurchaseResult.FAILED;
                }
                if (!completed) {
                    // the timer ran out and the hosting server finished it meanwhile
                    plugin.currency().refund(player, skipCost, SKIP, item);
                    refreshPending(islandId);
                    return PurchaseResult.NOT_IN_PROGRESS;
                }
                finished(pu, player.getUniqueId());
                return PurchaseResult.COMPLETED;
            });
        });
    }

    // main thread: an upgrade finished in the database; apply it to the cached island and tell its members, but not
    // whoever skipped the wait: they get their own message
    private void finished(PendingUpgrade pu, @Nullable UUID skippedBy) {
        pending.remove(pkey(pu.islandId(), pu.upgradeKey()));
        UpgradeDef def = get(pu.upgradeKey());
        Island island;
        try {
            island = plugin.islands().getIsland(pu.islandId());
        } catch (StorageException e) {
            // the tier is saved; the version poll brings it into the cache once the store answers
            plugin.getLogger().warning("Finished upgrade " + pu.upgradeKey() + " on " + pu.islandId()
                    + " could not be applied here yet: " + e.getMessage());
            return;
        }
        if (def == null || island == null) {
            return;
        }
        applyTier(island, def, pu.targetTier());
        notifyMembers(island, def, pu.targetTier(), skippedBy);
    }

    /**
     * Called on a repeating task: finishes the elapsed upgrades of the islands loaded here, on the database
     * thread. An island loaded nowhere keeps its row until a server loads it. Main thread.
     */
    public void tick() {
        long now = System.currentTimeMillis();
        // countdowns well past their end were finished somewhere (or will be when their island loads)
        // but one the database still had a moment ago waits for its island to load: menus go on showing it
        pending.values().removeIf(p -> p.completeAt() < now - 10_000L
                && now - pendingFetchedAt.getOrDefault(p.islandId(), 0L) > 10_000L);
        Set<UUID> hosted = plugin.islands().hostedIslandIds();
        if (ticking || hosted.isEmpty()) {
            return;
        }
        boolean knownDue = pending.values().stream()
                .anyMatch(p -> p.completeAt() <= now && hosted.contains(p.islandId()));
        if (!knownDue && ++idleTicks < IDLE_PASS_EVERY) {
            return;
        }
        idleTicks = 0;
        ticking = true;
        Map<String, UpgradeDef> defs = Map.copyOf(upgrades);
        Storage storage = plugin.storage();
        onDb("finish upgrades", () -> claimDue(storage, now, hosted, defs, this::reportUnknownTrack,
                e -> plugin.getLogger().severe(e.getMessage())))
                .whenComplete((completed, error) -> {
                    ticking = false;
                    if (error != null) {
                        plugin.getLogger().warning("Could not finish elapsed upgrades: " + error.getMessage());
                        return;
                    }
                    completed.forEach(done -> finished(done, null));
                });
    }

    /**
     * Database thread: finishes every elapsed upgrade of the given islands. Only the server that removes a
     * row applies it, so an upgrade finishes (and notifies) once even when two servers race.
     *
     * A timer whose track isn't loaded (removed, renamed, or its file failed to parse) is paid for, so it is
     * never deleted here: it is handed to {@code unknownTrack} and stays until the track is back.
     *
     * @return the upgrades this call finished
     */
    static List<PendingUpgrade> claimDue(Storage storage, long now, Collection<UUID> hosted,
                                        Map<String, UpgradeDef> defs, Consumer<PendingUpgrade> unknownTrack,
                                        Consumer<StorageException> failed) {
        List<PendingUpgrade> completed = new ArrayList<>();
        for (PendingUpgrade p : storage.duePending(now, hosted)) {
            UpgradeDef def = defs.get(p.upgradeKey());
            if (def == null) {
                unknownTrack.accept(p);
                continue;
            }
            try {
                if (storage.completePending(p, radiusFor(def, p.targetTier()))) {
                    completed.add(p);
                }
            } catch (StorageException e) {
                // its row stays for the next pass; the ones finished above must still be handed out
                failed.accept(e);
            }
        }
        return completed;
    }

    // once per timer: a kept row comes back on every pass
    private void reportUnknownTrack(PendingUpgrade p) {
        if (reportedUnknown.add(pkey(p.islandId(), p.upgradeKey()))) {
            plugin.getLogger().warning("Upgrade timer for unknown track '" + p.upgradeKey() + "' (tier "
                    + p.targetTier() + ") on island " + p.islandId() + " is kept, not deleted: it was paid for."
                    + " Restore the track (or fix its YAML) and it finishes; to drop it, delete the row by hand.");
        }
    }

    static @Nullable Integer radiusFor(UpgradeDef def, int tier) {
        if (def.effect() != UpgradeEffect.RADIUS) {
            return null;
        }
        double value = def.valueAt(tier);
        return value > 0 ? (int) value : null;
    }

    private void notifyMembers(Island island, UpgradeDef def, int tier, @Nullable UUID except) {
        Profile profile = plugin.profiles().getProfile(island.profileId());
        if (profile == null) {
            return;
        }
        for (ProfileMember m : profile.members()) {
            Player online = m.uuid().equals(except) ? null : Bukkit.getPlayer(m.uuid());
            if (online != null) {
                plugin.messages().send(online, "upgrade.completed", "upgrade", def.displayName(), "tier", String.valueOf(tier));
            }
        }
    }

    /**
     * Load every upgrade track from {@code upgrades/*.yml} (file name is the id) and from a legacy
     * {@code upgrades.yml}, which is never auto-split. A folder file wins if both define the same id. A file
     * that doesn't parse keeps the tracks it gave last time; at startup they stay unloaded (nothing from it
     * is for sale, and its timers are kept, see {@link #claimDue}).
     */
    public void reload() {
        File extension = new File(plugin.getDataFolder(), "extensions/EcoMinions/config.yml");
        try {
            minionTrack = minionTrack(YamlFiles.load(extension, "extensions/EcoMinions/config.yml"));
        } catch (YamlFiles.BadYamlException e) {
            // the extension names the mistake itself, and keeps what it had
        }
        Map<String, UpgradeDef> previous = new LinkedHashMap<>(upgrades);
        Map<String, String> previousSource = new HashMap<>(sourceOf);
        upgrades.clear();
        sourceOf.clear();

        // legacy monolith first, so folder files take precedence over the same id
        File legacy = new File(plugin.getDataFolder(), "upgrades.yml");
        if (legacy.isFile()) {
            YamlConfiguration cfg = loadOrKeep(legacy, "upgrades.yml", previous, previousSource);
            if (cfg != null) {
                for (String key : cfg.getKeys(false)) {
                    loadTrack(key, cfg.getConfigurationSection(key), "upgrades.yml");
                }
            }
        }

        File dir = new File(plugin.getDataFolder(), "upgrades");
        if (!dir.isDirectory() && !legacy.isFile()) {
            // fresh install: ship the folder, not the monolith
            for (String name : DEFAULT_TRACKS) {
                plugin.saveResource("upgrades/" + name + ".yml", false);
            }
        }
        File[] files = dir.listFiles((d, name) -> name.endsWith(".yml") && !name.startsWith("_"));
        if (files != null) {
            for (File f : files) {
                String id = f.getName().substring(0, f.getName().length() - 4);
                String label = "upgrades/" + f.getName();
                YamlConfiguration cfg = loadOrKeep(f, label, previous, previousSource);
                if (cfg != null) {
                    loadTrack(id, cfg, label);
                }
            }
        }
    }

    // The parsed file, or null when it doesn't parse: then the tracks it gave last time are put back as they
    // were, and the error is logged.
    private @Nullable YamlConfiguration loadOrKeep(File file, String label, Map<String, UpgradeDef> previous,
                                                   Map<String, String> previousSource) {
        try {
            return YamlFiles.load(file, label);
        } catch (YamlFiles.BadYamlException e) {
            List<String> kept = new ArrayList<>();
            previousSource.forEach((id, source) -> {
                if (source.equals(label) && previous.containsKey(id)) {
                    upgrades.put(id, previous.get(id));
                    sourceOf.put(id, label);
                    kept.add(id);
                }
            });
            if (kept.isEmpty()) {
                plugin.getLogger().severe("!!! " + e.getMessage());
                plugin.getLogger().severe("!!! " + label + " is broken: its upgrade tracks are NOT loaded (not for"
                        + " sale; running timers are kept) until the file is fixed and /is reload is run.");
            } else {
                plugin.getLogger().severe(e.getMessage() + ": keeping the upgrade track(s) " + kept
                        + " already loaded until the file is fixed.");
            }
            return null;
        }
    }

    // the tracks shipped in the jar, written on a fresh install
    private static final String[] DEFAULT_TRACKS =
            {"size", "guest-limit", "coop-slots", "generator", "minions", "sanctuary"};

    // sec is the file itself for a folder track, or the named section of the legacy monolith
    private void loadTrack(String key, ConfigurationSection sec, String source) {
        {
            if (sec == null) {
                return;
            }
            UpgradeEffect effect = UpgradeEffect.fromString(sec.getString("effect"), UpgradeEffect.RADIUS);
            List<UpgradeTier> tiers = new ArrayList<>();
            boolean ownEffects = false;
            int purchasable = -1;   // set at the first tier whose cost or time didn't parse
            ConfigurationSection tiersSec = sec.getConfigurationSection("tiers");
            if (tiersSec != null) {
                int n = 1;
                while (tiersSec.isConfigurationSection(String.valueOf(n)) || tiersSec.contains(String.valueOf(n))) {
                    ConfigurationSection t = tiersSec.getConfigurationSection(String.valueOf(n));
                    if (t == null) {
                        break;
                    }
                    String where = "upgrades/" + key + ": tier " + n + ": ";
                    Cost cost = parseCost(t, "cost", plugin.getLogger());
                    Cost skipCost = parseCost(t, "skip-cost", plugin.getLogger());
                    long time = parseTime(t.getString("time", "0"));
                    if (time < 0) {
                        plugin.getLogger().warning(where + "'time: " + t.getString("time")
                                + "' is not a duration: expected e.g. 30m, 4h or 2d.");
                    }
                    if ((cost == null || skipCost == null || time < 0) && purchasable < 0) {
                        // a typo must not make a tier free or instant: nothing from here up is for sale until it
                        // is fixed, but islands that already own these tiers keep their effect
                        purchasable = n - 1;
                        plugin.getLogger().warning(where + "can't be bought, along with any tier after it, until"
                                + " the value above is fixed. Islands that already have it keep it.");
                    }
                    ownEffects |= !t.getList("effects", List.of()).isEmpty()
                            && PluginEffects.uselessWithout(t, PluginEffects::installed) == null
                            || !t.getStringList("unlock-commands").isEmpty();
                    String needed = effect == UpgradeEffect.NONE
                            ? PluginEffects.uselessWithout(t, PluginEffects::installed) : null;
                    if (needed != null && purchasable < 0) {
                        purchasable = n - 1;
                        plugin.getLogger().warning(where + "can't be bought, along with any tier after it: it does"
                                + " nothing without " + needed + ".");
                    }
                    tiers.add(new UpgradeTier(n, t.getDouble("value"),
                            cost != null ? cost : new Cost("", 0), skipCost != null ? skipCost : new Cost("", 0),
                            Math.max(0, time), List.copyOf(t.getStringList("unlock-commands"))));
                    n++;
                }
            }
            sourceOf.put(key.toLowerCase(Locale.ROOT), source);
            upgrades.put(key.toLowerCase(Locale.ROOT),
                    new UpgradeDef(key.toLowerCase(Locale.ROOT), sec.getString("display-name", key),
                            sec.getString("icon", "grass_block"), sec.getString("description", ""), effect, tiers,
                            purchasable < 0 ? tiers.size() : purchasable, ownEffects));
        }
    }

    public @Nullable UpgradeDef get(String key) {
        return key == null ? null : upgrades.get(key.toLowerCase(Locale.ROOT));
    }

    public Collection<UpgradeDef> all() {
        return upgrades.values();
    }

    /** Set an island's tier for an upgrade (an admin command), persist it, and apply the effect. */
    public void setTier(Island island, UpgradeDef def, int tier) {
        Integer radius = radiusFor(def, tier);
        plugin.islands().writeIsland(island,
                () -> plugin.storage().updateIslandUpgradeTier(island.id(), def.key(), tier, radius));
        applyTier(island, def, tier);
    }

    // a tier already saved: set it on the cached island and run its effects here
    private void applyTier(Island island, UpgradeDef def, int tier) {
        int before = island.upgradeTier(def.key());
        island.setUpgradeTier(def.key(), Math.max(tier, before));
        Integer radius = radiusFor(def, tier);
        if (radius != null) {
            island.setRadius(radius);
            reapplyBorder(island);
        }
        // the new tier may carry a libreforge effect chain, and libreforge caches a player's holders
        refreshHoldersOnIsland(island);
        runUnlockCommands(island, def, tier);
        if (tier > before) {
            Bukkit.getPluginManager().callEvent(new com.mystipixel.royalskyblock.api.IslandUpgradeEvent(
                    island.id(), island.profileId(), def.key(), before, tier));
        }
    }

    // The owner's real player name, or "" if unresolved. Never the profile name: that's a label the
    // player chose, and "lp user %owner% ..." would target a non-existent account.
    private String ownerName(Profile profile) {
        String name = Bukkit.getOfflinePlayer(profile.owner()).getName();
        return name == null ? "" : name;
    }

    /**
     * Re-run the unlock commands of every tier the island has reached, for its current owner, after an
     * ownership transfer (grants went to the old owner by name). Nothing here revokes the old owner's.
     */
    public void replayUnlockCommands(Island island) {
        for (UpgradeDef def : all()) {
            for (int tier = 1; tier <= island.upgradeTier(def.key()); tier++) {
                runUnlockCommands(island, def, tier);
            }
        }
    }

    // Run a tier's unlock-commands: the hook for an effect that belongs to another plugin. Called from
    // setTier so every path that applies a tier runs them (purchase, timer, admin), so they must be idempotent.
    private void runUnlockCommands(Island island, UpgradeDef def, int tier) {
        UpgradeTier reached = def.tier(tier);
        if (reached == null || reached.unlockCommands().isEmpty()) {
            return;
        }
        Profile profile = plugin.profiles().getProfile(island.profileId());
        String owner = profile == null ? "" : ownerName(profile);
        if (owner.isEmpty()) {
            plugin.getLogger().warning("Upgrade '" + def.key() + "' reached tier " + tier + " but its "
                    + "unlock-commands were skipped: the island's owner could not be resolved.");
            return;
        }
        plugin.currency().reward(profile.owner(), owner, "upgrade-reward", def.key() + " tier " + tier,
                () -> runUnlockCommands(island, def, tier, owner, reached.unlockCommands()));
    }

    private void runUnlockCommands(Island island, UpgradeDef def, int tier, String owner, List<String> commands) {
        for (String command : commands) {
            String parsed = command.replace("%owner%", owner)
                    .replace("%tier%", String.valueOf(tier))
                    .replace("%value%", String.valueOf((int) def.valueAt(tier)))
                    // the island's world, so a per-player grant can be scoped to it and doesn't leak across the owner's
                    // other profiles
                    .replace("%world%", island.worldName())
                    .replace("%island%", island.id().toString());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), parsed);
            } catch (Throwable t) {
                plugin.getLogger().warning("Upgrade unlock command failed ('" + parsed + "'): " + t.getMessage());
            }
        }
    }

    // re-provide libreforge holders for everyone standing on the island
    private void refreshHoldersOnIsland(Island island) {
        org.bukkit.World world = plugin.getServer().getWorld(island.worldName());
        if (world == null) {
            return;                              // island not loaded: holders resolve on next join
        }
        for (org.bukkit.entity.Player player : world.getPlayers()) {
            com.mystipixel.royalskyblock.libreforge.RoyalHolders.refresh(player);
        }
    }

    /** Max concurrent visitors allowed on the island (base + guest-slots upgrade). */
    public int guestLimit(Island island) {
        int base = plugin.conf().getInt("island.base-guest-limit", 3);
        UpgradeDef def = firstWithEffect(UpgradeEffect.GUEST_SLOTS);
        int bonus = def == null ? 0 : (int) def.valueAt(island.upgradeTier(def.key()));
        return base + bonus;
    }

    /** Max coop members allowed on the island's profile (base + coop-slots upgrade). */
    public int coopMemberCap(Island island) {
        int base = plugin.conf().getInt("coop.max-members", 4);
        UpgradeDef def = firstWithEffect(UpgradeEffect.COOP_SLOTS);
        int bonus = def == null ? 0 : (int) def.valueAt(island.upgradeTier(def.key()));
        return base + bonus;
    }

    /** The first upgrade with this effect, or null when no track declares it. */
    public @Nullable UpgradeDef firstWithEffect(UpgradeEffect effect) {
        for (UpgradeDef def : upgrades.values()) {
            if (def.effect() == effect) {
                return def;
            }
        }
        return null;
    }

    /** Re-apply the per-player borders on a loaded island, e.g. after its radius changed. */
    public void reapplyBorder(Island island) {
        World world = plugin.getServer().getWorld(island.worldName());
        if (world == null) {
            return;
        }
        // size changed: refresh the per-player borders for everyone on the island (see BorderService)
        world.getWorldBorder().setSize(59_999_968.0); // Bukkit's max world-border size
        plugin.borders().applyToWorld(world);
    }

    // A tier's cost, compact or as a block; 0 alone (or no key at all) means free, and null means the value is
    // not a cost, which disables the tier:
    //   cost: 5000 coins        cost:
    //                             currency: coins
    //                             amount: 5000
    // static and taking a logger so both config shapes can be tested without a plugin instance
    static @Nullable Cost parseCost(ConfigurationSection tier, String key, java.util.logging.Logger log) {
        ConfigurationSection c = tier.getConfigurationSection(key);
        if (c != null) {
            Object amount = c.get("amount");
            if (amount != null && !(amount instanceof Number)) {
                try {
                    Double.parseDouble(String.valueOf(amount).trim());
                } catch (NumberFormatException notANumber) {
                    log.warning("upgrades: '" + key + ".amount: " + amount + "' is not a number.");
                    return null;
                }
            }
            double value = amount instanceof Number number ? number.doubleValue()
                    : amount == null ? 0 : Double.parseDouble(String.valueOf(amount).trim());
            if (!Double.isFinite(value) || value < 0) {
                log.warning("upgrades: '" + key + ".amount: " + amount + "' must be 0 or more.");
                return null;
            }
            return new Cost(c.getString("currency", "coins"), value);
        }
        String compact = tier.getString(key);
        if (compact == null || compact.isBlank()) {
            return new Cost("", 0);
        }
        String[] parts = compact.trim().split("\\s+", 2);
        double amount;
        try {
            amount = Double.parseDouble(parts[0]);
        } catch (NumberFormatException notANumber) {
            log.warning("upgrades: '" + key + ": " + compact + "' is not a cost: expected e.g. '5000 coins'.");
            return null;
        }
        if (!Double.isFinite(amount) || amount < 0) {
            log.warning("upgrades: '" + key + ": " + compact + "' must be 0 or more.");
            return null;
        }
        return new Cost(parts.length > 1 ? parts[1].trim() : "coins", amount);
    }

    /** Parse {@code 2d} / {@code 4h} / {@code 30m} / {@code 45s} / {@code 0} into seconds; -1 if it isn't one. */
    static long parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("0") || s.equals("instant")) {
            return 0;
        }
        try {
            char unit = s.charAt(s.length() - 1);
            if (Character.isDigit(unit)) {
                return Long.parseLong(s);
            }
            long n = Long.parseLong(s.substring(0, s.length() - 1));
            if (n < 0) {
                return -1;
            }
            return switch (unit) {
                case 'd' -> n * 86_400;
                case 'h' -> n * 3_600;
                case 'm' -> n * 60;
                case 's' -> n;
                default -> -1;
            };
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
