package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.CoopMemberRemoveEvent;
import com.mystipixel.royalskyblock.api.CoopPayoutEvent;
import com.mystipixel.royalskyblock.api.ProfileCreateEvent;
import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent;
import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import com.mystipixel.royalskyblock.bank.BankService;
import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.PlayerHandoff;
import com.mystipixel.royalcommon.storage.VersionPoller;
import com.mystipixel.royalskyblock.data.SqlStorage;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.hooks.EcoPlayerValues;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.message.ReasonException;
import com.mystipixel.royalskyblock.network.PlayerSwitches;
import com.mystipixel.royalskyblock.takeover.EcoMove;
import com.mystipixel.royalskyblock.takeover.EcoMoves;
import com.mystipixel.royalskyblock.takeover.EcoTakeOver;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import com.mystipixel.royalskyblock.util.ReloadSafeTasks;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The profile lifecycle: create, list, switch, delete, plus loading/saving a player's per-profile state
 * on join/quit. Switching swaps the player's whole state and moves them to that profile's island.
 */
public final class ProfileManager {

    private static final String[] FRUIT_NAMES = {
            "Apple", "Banana", "Cherry", "Mango", "Lemon", "Melon", "Papaya", "Peach",
            "Pear", "Kiwi", "Lime", "Coconut", "Guava", "Plum", "Fig", "Orange"};

    // on-demand saves (RoyalSkyblockApi.savePlayerNow) run at most once a second per player
    private static final long SAVE_REQUEST_COOLDOWN_MILLIS = 1_000L;

    private final RoyalSkyblockPlugin plugin;
    private final Storage storage;
    private final PlayerStateService state;
    private final SetAsideItems setAside;
    private final CoopForfeits forfeits;

    private final Map<UUID, UUID> activeProfile = new ConcurrentHashMap<>();  // player to active profile
    // players not online here to their stored active profile (null: none), until when that answer is trusted
    private final Map<UUID, OfflineActive> offlineActive = new ConcurrentHashMap<>();
    private static final long OFFLINE_ACTIVE_TTL_MILLIS = 10_000L;
    private static final int OFFLINE_ACTIVE_MAX = 5_000;
    // profiles no one here has loaded, read for placeholders about offline players, until when each copy is trusted
    private final Map<UUID, OfflineProfile> offlineProfiles = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> peekingProfiles = ConcurrentHashMap.newKeySet();
    // online players' profile ids in list order, until when that list is trusted; menus and tab-complete
    private final Map<UUID, ProfileList> profileLists = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> listing = ConcurrentHashMap.newKeySet();
    // joined while the database couldn't be read: kicked, and nothing they carry is saved over their rows
    private final java.util.Set<UUID> refused = ConcurrentHashMap.newKeySet();
    // per player, raised whenever their list is dropped, so a read that started before the change is not kept
    private final Map<UUID, Long> listChanges = new ConcurrentHashMap<>();
    private static final long PROFILE_LIST_TTL_MILLIS = 30_000L;
    private final SaveRequests saveRequests = new SaveRequests(SAVE_REQUEST_COOLDOWN_MILLIS);
    // kept through a relog, so quitting doesn't skip the wait; main thread only
    private final Map<UUID, Long> lastSwitch = new java.util.HashMap<>();
    // callers of requestSaveTracked; main thread only
    private final SaveAnswers saveAnswers;
    private final Map<UUID, Profile> profileCache = new ConcurrentHashMap<>();
    // null on stores nothing else writes to (eco storage)
    private volatile @Nullable VersionPoller<UUID> poller;
    private final CoopInvites invites;

    // Profiles part-way through deletion, until their ProfileDeleteEvent has fired. Invite accepts are refused for
    // them, or a reload of the still-existing row would be saved straight back; other plugins aren't told about them.
    private final java.util.Set<UUID> deleting = ConcurrentHashMap.newKeySet();

    // prepared: see preparedProfileId
    private record OfflineActive(@Nullable UUID profileId, @Nullable UUID prepared, long until) {
    }

    private @Nullable EcoTakeOver takeOver;
    private @Nullable EcoMoves ecoMoves;
    // players logging in for the first time whose old eco data is already on the profile they are about to get
    private final Map<UUID, UUID> prepared = new ConcurrentHashMap<>();

    private record ProfileList(List<UUID> ids, long until) {
    }

    private record OfflineProfile(Profile profile, long until) {
    }

    // outcomes of tracked saves on their way to the main thread; the caller may be holding items back for one
    private final ReloadSafeTasks answers;

    public ProfileManager(RoyalSkyblockPlugin plugin, Storage storage, PlayerStateService state) {
        this.plugin = plugin;
        this.storage = storage;
        this.state = state;
        this.setAside = new SetAsideItems(plugin, state);
        this.invites = new CoopInvites(storage);
        this.forfeits = new CoopForfeits(plugin, storage, this);
        this.answers = new ReloadSafeTasks(plugin);
        this.saveAnswers = new SaveAnswers(finish -> {
            if (Bukkit.isPrimaryThread()) {
                finish.run();
            } else {
                answers.next(finish);
            }
        }, storage::profileDataLanded);
    }

    public @Nullable Profile getProfile(UUID id) {
        if (id == null) {
            return null;
        }
        Profile cached = profileCache.get(id);
        if (cached != null) {
            return cached;
        }
        Profile loaded = storage.getProfile(id);
        if (loaded != null) {
            cacheProfile(loaded);
        }
        return loaded;
    }

    /** The profile without adding it to the cache, for browsing other players' profiles off the main thread. */
    public @Nullable Profile peekProfile(UUID id) {
        Profile cached = profileCache.get(id);
        return cached != null ? cached : storage.getProfile(id);
    }

    /**
     * A profile for placeholders about players who may not be online. Never reads the store on the calling
     * thread: a profile not cached here is read on the database thread and kept for a few seconds, so this is
     * null until the first read lands. A copy that expired recently is still returned while the next read runs.
     */
    public @Nullable Profile peekProfileOffline(UUID id) {
        Profile cached = profileCache.get(id);
        if (cached != null) {
            return cached;
        }
        long now = System.currentTimeMillis();
        OfflineProfile known = offlineProfiles.get(id);
        if (known != null && known.until() > now) {
            return known.profile();
        }
        DbExecutor db = plugin.db();
        if (db != null && peekingProfiles.add(id)) {
            db.submit("peek profile " + id, () -> storage.getProfile(id))
                    .whenCompleteAsync((read, error) -> {
                        peekingProfiles.remove(id);
                        if (error != null) {
                            return;
                        }
                        if (read == null) {
                            offlineProfiles.remove(id);
                            return;
                        }
                        long at = System.currentTimeMillis();
                        if (offlineProfiles.size() >= OFFLINE_ACTIVE_MAX) {
                            offlineProfiles.values().removeIf(entry -> entry.until() <= at);
                            if (offlineProfiles.size() >= OFFLINE_ACTIVE_MAX) {
                                offlineProfiles.clear();
                            }
                        }
                        offlineProfiles.put(id, new OfflineProfile(read, at + OFFLINE_ACTIVE_TTL_MILLIS));
                    }, db.mainThread());
        }
        return known != null && known.until() + OFFLINE_ACTIVE_TTL_MILLIS > now ? known.profile() : null;
    }

    /**
     * Drops a profile, and its island, from the caches once nothing here needs them: no member online and the
     * island not loaded. Otherwise the caches and their version polls keep every profile this server touched.
     * leaving is a player who is quitting (still online during the quit event). Main thread.
     */
    public void forgetIfUnused(UUID profileId, @Nullable UUID leaving) {
        Profile profile = profileCache.get(profileId);
        if (profile != null) {
            for (ProfileMember member : profile.members()) {
                if (!member.uuid().equals(leaving) && Bukkit.getPlayer(member.uuid()) != null) {
                    return;
                }
            }
        }
        if (activeProfile.containsValue(profileId) || deleting.contains(profileId)
                || !plugin.islands().forgetIfUnloaded(profileId)) {
            return;
        }
        if (profileCache.remove(profileId) != null) {
            VersionPoller<UUID> current = poller;
            if (current != null) {
                current.forget(profileId);
            }
        }
    }

    private void cacheProfile(Profile profile) {
        profileCache.put(profile.id(), profile);
        offlineProfiles.remove(profile.id());
        VersionPoller<UUID> current = poller;
        if (current != null) {
            current.seen(profile.id(), profile.version());
        }
    }

    /**
     * Runs a targeted update of the profile on the database thread. Main thread. When nobody else wrote the
     * row in between, the version it returns is marked as seen, so the poll does not reload (and briefly undo)
     * this server's own change.
     */
    public void writeProfile(Profile profile, java.util.function.LongSupplier update) {
        DbExecutor db = plugin.db();
        if (db == null) {
            update.getAsLong();
            return;
        }
        db.submit("write profile", update::getAsLong).whenCompleteAsync((version, error) -> {
            if (error != null) {
                plugin.getLogger().warning("Could not save profile " + profile.id() + ": " + error.getMessage());
                return;
            }
            if (version <= 0 || version != profile.version() + 1) {
                return;                          // failed, or another server wrote too: let the poll reload it
            }
            profile.setVersion(version);
            VersionPoller<UUID> current = poller;
            if (current != null) {
                current.seen(profile.id(), version);
            }
        }, db.mainThread());
    }

    /**
     * Polls the cached profiles' versions, so a roster or owner change another server made shows up here within
     * a few seconds. Called from createTasks; a no-op unless the store is a shared (MySQL) one.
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
                    VersionPoller.byColumn("profiles", "id", "version", UUID::fromString), this::reload);
            poller = current;
        }
        current.start(plugin, periodTicks, () -> List.copyOf(profileCache.keySet()));
    }

    // A member who plays here was removed on another server: they leave the coop now, not at their next join,
    // so what they carry is saved before anyone can claim it.
    // The minute tick asks about every coop played here, since a poll can miss a change.
    void moveOffRemoved() {
        java.util.Set<UUID> played = new java.util.HashSet<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            UUID active = loadedActiveProfileId(online.getUniqueId());
            Profile profile = active == null ? null : profileCache.get(active);
            if (profile != null && profile.gamemode() == Gamemode.COOP) {
                played.add(active);
            }
        }
        if (!played.isEmpty()) {
            reload(played);
        }
    }

    // coops players here have been told they were removed from; a dead one stays on it until they respawn
    private final Map<UUID, UUID> toldRemoved = new java.util.HashMap<>();
    private final Map<UUID, Long> toldWaiting = new java.util.HashMap<>();
    private static final long WAITING_MESSAGE_MILLIS = 10_000;

    /** Tells a player they were removed from a coop, once per removal. Main thread. */
    public void tellRemoved(Player player, UUID coop) {
        if (!coop.equals(toldRemoved.put(player.getUniqueId(), coop))) {
            plugin.messages().send(player, "coop.you-were-kicked");
        }
    }

    private void moveOffRemoved(Profile coop) {
        for (Player online : List.copyOf(Bukkit.getOnlinePlayers())) {
            UUID uuid = online.getUniqueId();
            if (!coop.id().equals(loadedActiveProfileId(uuid)) || coop.isMember(uuid)) {
                continue;
            }
            try {
                Profile now = storage.findProfile(coop.id());   // the copy above may predate them joining
                if (now == null || now.isMember(uuid)) {
                    continue;
                }
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                continue;
            }
            tellRemoved(online, coop.id());
            forgetProfiles(uuid);
            moveOffProfileIfActive(uuid, coop.id());
            deliverCoopPayouts(online);
        }
    }

    // main thread: reread the changed profiles on the database thread, then update the cached copies in place
    private void reload(java.util.Set<UUID> changed) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return;
        }
        db.submit("reload profiles", () -> {
            Map<UUID, Profile> fresh = new java.util.HashMap<>();
            for (UUID id : changed) {
                Profile profile = storage.getProfile(id);
                if (profile != null) {
                    fresh.put(id, profile);
                }
            }
            return fresh;
        }).thenAcceptAsync(fresh -> fresh.forEach((id, profile) -> {
            Profile cached = profileCache.get(id);
            if (cached != null) {
                List<ProfileMember> joined = profile.members().stream()
                        .filter(member -> !cached.isMember(member.uuid())).toList();
                cached.copyFrom(profile);
                if (cached.gamemode() == Gamemode.COOP) {
                    joined.forEach(member -> notifyJoin(cached, member.uuid(), member.name()));
                }
                moveOffRemoved(cached);
            }
        }), db.mainThread());
    }

    /**
     * All profiles a player can access: the ones they own, plus coop profiles they're a member of. Served from
     * a list kept for a short while, which create, delete and coop changes made here drop at once.
     */
    public List<Profile> getProfiles(UUID player) {
        List<Profile> cached = cachedProfiles(player);
        if (cached != null) {
            return cached;
        }
        List<Profile> profiles = readProfiles(player);
        rememberProfiles(player, profiles);
        return profiles;
    }

    /**
     * As {@link #getProfiles}, but never touches the store: null when no recent list is cached, and a read
     * starts on the database thread so a later call has one. For tab-complete. Main thread.
     */
    public @Nullable List<Profile> peekProfiles(UUID player) {
        List<Profile> cached = cachedProfiles(player);
        DbExecutor db = plugin.db();
        if (cached != null || db == null || !listing.add(player)) {
            return cached;
        }
        Long changesBefore = listChanges.get(player);
        db.submit("list profiles of " + player, () -> {
            List<Profile> found = new java.util.ArrayList<>(storage.getProfilesByOwner(player));
            java.util.Set<UUID> owned = new java.util.HashSet<>();
            found.forEach(p -> owned.add(p.id()));
            for (UUID pid : storage.getProfileIdsByMember(player)) {
                if (owned.contains(pid)) {
                    continue;
                }
                Profile p = profileCache.get(pid);
                if (p == null) {
                    p = storage.getProfile(pid);
                }
                if (p != null) {
                    found.add(p);
                }
            }
            return found;
        }).whenCompleteAsync((found, error) -> {
            listing.remove(player);
            if (error != null) {
                return;
            }
            if (!java.util.Objects.equals(listChanges.get(player), changesBefore)) {
                // a list changed while this read ran; read again so the next Tab still has one
                if (Bukkit.getPlayer(player) != null) {
                    peekProfiles(player);
                }
                return;
            }
            List<Profile> profiles = new java.util.ArrayList<>(found.size());
            for (Profile read : found) {
                if (deleting.contains(read.id())) {
                    continue;
                }
                Profile here = profileCache.get(read.id());
                if (here == null) {
                    cacheProfile(read);
                    here = read;
                }
                profiles.add(here);
            }
            rememberProfiles(player, profiles);
        }, db.mainThread());
        return null;
    }

    private @Nullable List<Profile> cachedProfiles(UUID player) {
        ProfileList list = profileLists.get(player);
        if (list == null || list.until() <= System.currentTimeMillis()) {
            return null;
        }
        List<Profile> profiles = new java.util.ArrayList<>(list.ids().size());
        for (UUID id : list.ids()) {
            Profile profile = profileCache.get(id);
            if (profile == null) {
                return null;
            }
            // the version poll may have taken them off a coop since
            if (canUse(player, profile)) {
                profiles.add(profile);
            }
        }
        return profiles;
    }

    private void forgetProfiles(UUID player) {
        profileLists.remove(player);
        listChanges.merge(player, 1L, Long::sum);
    }

    // drop the player's list and start reading the new one, so the next Tab after a change already has it
    private void reloadProfiles(UUID player) {
        forgetProfiles(player);
        peekProfiles(player);
    }

    private void rememberProfiles(UUID player, List<Profile> profiles) {
        if (Bukkit.getPlayer(player) != null) {
            profileLists.put(player, new ProfileList(profiles.stream().map(Profile::id).toList(),
                    System.currentTimeMillis() + PROFILE_LIST_TTL_MILLIS));
        }
    }

    private List<Profile> readProfiles(UUID player) {
        java.util.LinkedHashMap<UUID, Profile> byId = new java.util.LinkedHashMap<>();
        for (Profile p : storage.getProfilesByOwner(player)) {
            byId.put(p.id(), p);
            cacheProfile(p);
        }
        for (UUID pid : storage.getProfileIdsByMember(player)) {
            if (!byId.containsKey(pid)) {
                Profile p = getProfile(pid);
                if (p != null) {
                    byId.put(pid, p);
                }
            }
        }
        return new java.util.ArrayList<>(byId.values());
    }

    /**
     * The active profile of a player whose profile is loaded on this server, from memory only (never the
     * store): null while it loads, for a player kicked on join, and for players who are not here.
     */
    public @Nullable UUID loadedActiveProfileId(UUID player) {
        return refused.contains(player) || leaving(player) ? null : activeProfile.get(player);
    }

    // on their way to another server of the network: nothing may be saved or changed for them here any more
    private boolean leaving(UUID player) {
        PlayerSwitches network = plugin.network();
        return network != null && network.leaving(player);
    }

    /** Whether the player is still connected here but another server has their data. */
    public boolean handedOver(UUID player) {
        PlayerSwitches network = plugin.network();
        return network != null && network.handedOver(player);
    }

    /** A profile from memory only, or null when it is not cached. */
    public @Nullable Profile cachedProfile(UUID id) {
        return id == null ? null : profileCache.get(id);
    }

    public @Nullable UUID getActiveProfileId(UUID player) {
        if (refused.contains(player) || handedOver(player)) {
            return null;   // kicked on join, or gone to another server: not loaded, must not be cached or saved over
        }
        UUID cached = activeProfile.get(player);
        if (cached != null) {
            return cached;
        }
        UUID stored = storedActive(player);
        if (stored != null) {
            activeProfile.put(player, stored);
        }
        return stored;
    }

    /**
     * The active profile id, for players who may not be online. An offline player's answer is kept only for a
     * few seconds: placeholders and eco data reads ask about the same players over and over, but the player
     * may switch profile on another server.
     */
    public @Nullable UUID peekActiveProfileId(UUID player) {
        UUID cached = activeProfile.get(player);
        if (cached != null) {
            return cached;
        }
        long now = System.currentTimeMillis();
        OfflineActive known = offlineActive.get(player);
        if (known != null && known.until() > now) {
            return known.profileId();
        }
        UUID stored;
        TakeOver waiting;
        try {
            stored = storedActive(player);
            waiting = stored == null && takeOver != null ? storage.findTakeOver(player) : null;
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            return null;   // placeholders and eco reads: no answer this time, and nothing cached
        }
        if (offlineActive.size() >= OFFLINE_ACTIVE_MAX) {
            offlineActive.values().removeIf(entry -> entry.until() <= now);
            if (offlineActive.size() >= OFFLINE_ACTIVE_MAX) {
                offlineActive.clear();
            }
        }
        offlineActive.put(player, new OfflineActive(stored, waiting == null ? null : waiting.profile(),
                now + OFFLINE_ACTIVE_TTL_MILLIS));
        return stored;
    }

    /**
     * The gamemode of the profile a player who may be offline is on, or null if they have none. Throws a
     * StorageException when that can't be read.
     */
    public @Nullable Gamemode storedGamemode(UUID player) {
        UUID active = peekActiveProfileId(player);
        if (active == null) {
            active = storedActive(player);   // none, or it could not be read, which this throws
        }
        if (active == null) {
            return null;
        }
        Profile profile = cachedProfile(active);
        if (profile == null) {
            profile = storage.findProfile(active);
        }
        return profile == null ? null : profile.gamemode();
    }

    /**
     * For a player without a profile whose old eco data was moved: the id their first profile will get, so that what
     * they are paid until then reaches it. Null for everyone else. Ask after {@link #peekActiveProfileId}.
     */
    public @Nullable UUID preparedProfileId(UUID player) {
        UUID joining = prepared.get(player);
        if (joining != null) {
            return joining;
        }
        OfflineActive known = offlineActive.get(player);
        return known == null ? null : known.prepared();
    }

    /** Called once at startup when eco resolves profiles itself. */
    public void setTakeOver(@Nullable EcoTakeOver takeOver) {
        this.takeOver = takeOver;
    }

    /** As {@link #setTakeOver}. */
    public void setEcoMoves(@Nullable EcoMoves ecoMoves) {
        this.ecoMoves = ecoMoves;
    }

    /** Moves eco data that turns up later; null when eco doesn't resolve profiles itself. */
    public @Nullable EcoMoves ecoMoves() {
        return ecoMoves;
    }

    public @Nullable Profile getActiveProfile(Player player) {
        return getProfile(getActiveProfileId(player.getUniqueId()));
    }

    // what preload gathered off-thread, waiting to be applied on join
    private record Preloaded(List<Profile> profiles, UUID active, @Nullable Profile coop, ProfileData data,
                             List<UUID> payouts, @Nullable Island island) {
    }

    // The saved active profile, if it is a coop the player is a member of. A member kicked while offline
    // isn't one any more and falls through to their own profile, where their payout lands.
    private static @Nullable Profile joinedCoop(UUID player, @Nullable UUID active, List<Profile> owned,
                                                java.util.function.Function<UUID, Profile> lookup) {
        if (active == null || owned.stream().anyMatch(p -> p.id().equals(active))) {
            return null;
        }
        Profile profile = lookup.apply(active);
        return profile != null && profile.isMember(player) ? profile : null;
    }

    private final Map<UUID, Preloaded> preloaded = new ConcurrentHashMap<>();

    // How long a joining player waits at the login screen for the server they left to finish saving them.
    private static final java.time.Duration HANDOFF_WAIT = java.time.Duration.ofSeconds(5);

    // players this server has (or is about to have) marked ACTIVE in the hand-off table, each with the
    // generation of that session; a release checks it after its SQL, so no lock is held across database calls
    private final Map<UUID, Long> claimed = new ConcurrentHashMap<>();
    private final Set<UUID> lostHolder = ConcurrentHashMap.newKeySet();   // taken from a server that went silent
    private final java.util.concurrent.atomic.AtomicLong sessions = new java.util.concurrent.atomic.AtomicLong();
    // players whose release (markSaved) failed; the heartbeat retries them
    private final Map<UUID, Long> releasing = new ConcurrentHashMap<>();

    private @Nullable PlayerHandoff handoff() {
        // with network.enabled PlayerSwitches keeps the same table
        return storage instanceof SqlStorage sql && plugin.network() == null ? sql.handoff() : null;
    }

    /**
     * Before a login loads anything: waits for the server the player came from to finish saving them, then
     * records that this server has them. Returns why the login has to be refused, for the player, else null. Off the main thread ({@code AsyncPlayerPreLoginEvent}).
     */
    public @Nullable String claimForLogin(UUID uuid) {
        PlayerSwitches network = plugin.network();
        if (network != null) {
            return network.login(uuid);
        }
        String holder = awaitSaved(uuid);
        return holder == null ? null : plugin.messages().raw("profile.still-saving", "server", holder);
    }

    private @Nullable String awaitSaved(UUID uuid) {
        PlayerHandoff handoff = handoff();
        if (handoff == null) {
            return null;
        }
        lostHolder.remove(uuid);
        try {
            PlayerHandoff.Result wait = handoff.awaitSaved(uuid, HANDOFF_WAIT);
            switch (wait.status()) {
                case TIMED_OUT -> {
                    plugin.getLogger().info("Refused " + uuid + ": server " + wait.holder()
                            + " has not finished saving them yet.");
                    return wait.holder() != null ? wait.holder() : "?";
                }
                case STALE -> {
                    lostHolder.add(uuid);
                    plugin.getLogger().warning("Previous server " + wait.holder() + " of " + uuid
                            + " stopped heartbeating; loading what it last saved.");
                }
                default -> {
                }
            }
            markActive(handoff, uuid);
        } catch (java.sql.SQLException e) {
            plugin.getLogger().warning("Could not check where " + uuid + " was last saved; loading anyway: "
                    + e.getMessage());
        }
        return null;
    }

    private void markActive(PlayerHandoff handoff, UUID uuid) throws java.sql.SQLException {
        // recorded before the SQL: a release of an earlier session that lands meanwhile sees it and re-marks
        claimed.put(uuid, sessions.incrementAndGet());
        releasing.remove(uuid);
        handoff.markActive(uuid);
    }

    // After the player's last write is queued: the database thread runs this after it, so the next server
    // only loads once everything has landed. Skipped if they logged back in here meanwhile.
    private void releaseHandoff(UUID uuid) {
        PlayerHandoff handoff = handoff();
        if (handoff == null) {
            return;
        }
        Long released = claimed.remove(uuid);
        if (released == null) {
            return;
        }
        plugin.writeAsync(() -> markSaved(handoff, uuid, released));
    }

    // Database thread. released is the generation of the session being ended: a newer one means the player
    // logged in here again, and its ACTIVE may have landed before this SAVED, so it is said again after.
    private void markSaved(PlayerHandoff handoff, UUID uuid, long released) {
        if (claimed.containsKey(uuid)) {
            releasing.remove(uuid);
            return;                             // back on this server already
        }
        try {
            handoff.markSaved(uuid);
            releasing.remove(uuid);
            Long current = claimed.get(uuid);
            if (current != null && current > released) {
                handoff.markActive(uuid);
            }
        } catch (java.sql.SQLException e) {
            releasing.put(uuid, released);
            plugin.getLogger().warning("Could not record that " + uuid + " was saved; retrying: " + e.getMessage());
        }
    }

    /** Retries releases that failed. On the database thread, from the heartbeat. */
    public void retryReleases() {
        PlayerHandoff handoff = handoff();
        if (handoff != null) {
            for (Map.Entry<UUID, Long> release : List.copyOf(releasing.entrySet())) {
                markSaved(handoff, release.getKey(), release.getValue());
            }
        }
    }

    /**
     * Read a joining player's profiles and saved state before they enter the world. Called from
     * {@code AsyncPlayerPreLoginEvent}, off the main thread. Best-effort: if it fails or never runs,
     * {@link #handleJoin} loads synchronously. False when the database couldn't be read: the login should be
     * refused, since loading on join would hit the same error.
     */
    public boolean preload(UUID uuid) {
        return preload(uuid, true);
    }

    // moving: may take its time to move old eco data; on the main thread only what is already moved counts
    private boolean preload(UUID uuid, boolean moving) {
        try {
            List<Profile> profiles = storage.getProfilesByOwner(uuid);
            UUID active = storedActive(uuid);
            Profile coop = joinedCoop(uuid, active, profiles, storage::findProfile);
            takeOverEcoData(uuid, active == null && profiles.isEmpty() && coop == null, moving);
            moveEcoData(uuid, profiles, moving);
            ProfileData data = null;
            Island island = null;
            if (coop != null) {
                data = state.savedData(coop.id(), uuid);
                island = storage.getIslandByProfile(coop.id());
            } else if (!profiles.isEmpty()) {
                UUID resolved = active != null && profiles.stream().anyMatch(p -> p.id().equals(active))
                        ? active : profiles.get(0).id();
                data = state.savedData(resolved, uuid);
                island = storage.getIslandByProfile(resolved);
            }
            PlayerSwitches network = plugin.network();
            if (network != null) {
                java.util.Set<UUID> ids = new java.util.HashSet<>(storage.getProfileIdsByMember(uuid));
                profiles.forEach(p -> ids.add(p.id()));
                UUID waiting = prepared.get(uuid);
                if (waiting != null) {
                    ids.add(waiting);
                }
                if (!network.refresh(uuid, ids)) {
                    preloaded.remove(uuid);
                    return false;
                }
            }
            preloaded.put(uuid, new Preloaded(profiles, active, coop, data, storage.getCoopPayouts(uuid), island));
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            preloaded.remove(uuid);
            plugin.getLogger().severe("Refusing login for " + uuid + ": " + e.getMessage() + ": "
                    + (e.getCause() != null ? e.getCause().getMessage() : ""));
            return false;
        } catch (Exception e) {
            preloaded.remove(uuid);
            if (plugin.network() != null) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "Refusing login for " + uuid, e);
                return false;
            }
            plugin.getLogger().warning("Profile preload failed for " + uuid
                    + "; falling back to loading on join: " + e.getMessage());
        }
        return true;
    }

    /** Whether the profile is being deleted right now. Any thread. */
    public boolean isDeleting(UUID profileId) {
        return deleting.contains(profileId);
    }

    private boolean hasMoney(String account) {
        plugin.bank().invalidate(account);
        return plugin.bank().balance(account) > 0;
    }

    private void takeOverEcoData(UUID uuid, boolean noProfile, boolean moving) {
        if (takeOver == null || !moving) {
            return;
        }
        takeOver.beforeLogin(uuid, noProfile && storage.getProfileIdsByMember(uuid).isEmpty(), profile -> {
            if (noProfile) {
                prepared.put(uuid, profile);
                offlineActive.remove(uuid);
            }
        });
    }

    // eco data that turned up after the first profile, or that staff want moved
    private void moveEcoData(UUID uuid, List<Profile> own, boolean moving) {
        if (!moving) {
            return;
        }
        if (ecoMoves == null) {
            if (!plugin.eco().isResolverActive()) {
                noteCopying(uuid);
            }
            return;
        }
        if (own.isEmpty() || Bukkit.getPlayer(uuid) != null) {
            return;
        }
        // nothing new unless it is certain that no other server still saves the profile; what was started has to be
        // finished before they play
        boolean alone = plugin.network() != null || handoff() == null
                || claimed.containsKey(uuid) && !lostHolder.contains(uuid);
        ecoMoves.beforeLogin(uuid, storage.findTakeOver(uuid), id -> own.stream()
                .anyMatch(p -> p.id().equals(id) && p.gamemode() != Gamemode.IRONMAN), alone);
    }

    // from now on what is under their own id can be a copy of a profile
    private void noteCopying(UUID uuid) {
        if (!(storage instanceof SqlStorage)
                && EcoPlayerValues.of(plugin.getServer().getPluginManager().getPlugin("eco")) == null) {
            return;   // stored in an eco that can't be asked: then nothing was ever moved either
        }
        TakeOver first = storage.findTakeOver(uuid);
        if (first != null && !first.plugins().contains(EcoMoves.COPIED)) {
            storage.updateTakeOver(first.withPlugins(Set.of(EcoMoves.COPIED)));
        }
        EcoMove asked = storage.findEcoMove(uuid);
        if (asked != null && asked.wanted()) {
            storage.deleteEcoMove(asked);
        }
    }

    private boolean debug() {
        return plugin.conf().getBoolean("settings.debug", false);
    }

    /** Drop a preload for a player who never joined (failed login, kick at the door), and let them go. */
    public void discardPreload(UUID uuid) {
        preloaded.remove(uuid);
        prepared.remove(uuid);   // stays stored; see peekActiveProfileId
        PlayerSwitches network = plugin.network();
        if (network != null) {
            network.loginEnded(uuid);
        } else if (Bukkit.getPlayer(uuid) == null) {
            releaseHandoff(uuid);               // never joined; after a normal quit this is already done
        }
    }

    /** On join: ensure the player has a profile, then load its state onto them. Main thread. */
    public void handleJoin(Player player) {
        setAside.joined(player);
        refused.remove(player.getUniqueId());   // a quit that never arrived must not block this session's saves
        if (!claimOnJoin(player)) {
            return;
        }
        try {
            boolean mayBeOwed = join(player);
            UUID loaded = activeProfile.get(player.getUniqueId());
            if (loaded != null) {
                Bukkit.getPluginManager().callEvent(new ProfileSwitchEvent(player, null, loaded));
            }
            if (mayBeOwed) {
                deliverCoopPayouts(player);
            }
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            // Their rows couldn't be read. Loading nothing and saving on quit would write the empty slate over
            // the real rows (or hand a returning player a brand-new profile), so send them away untouched.
            UUID uuid = player.getUniqueId();
            refused.add(uuid);
            activeProfile.remove(uuid);
            plugin.getLogger().severe("Could not load " + player.getName() + "'s profile: " + e.getMessage() + ": "
                    + (e.getCause() != null ? e.getCause().getMessage() : "") + ". They were kicked; nothing was saved.");
            player.kick(com.mystipixel.royalskyblock.util.Text.color(plugin.messages().raw("profile.load-failed")));
        }
    }

    // several servers: whether this one still has the player who just joined; if not they are kicked
    private boolean claimOnJoin(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerSwitches network = plugin.network();
        PlayerSwitches.Joined joined = network == null ? PlayerSwitches.Joined.YES : network.joined(uuid);
        if (joined == PlayerSwitches.Joined.READ_AGAIN) {
            preloaded.remove(uuid);
            joined = preload(uuid, false) ? PlayerSwitches.Joined.YES : PlayerSwitches.Joined.NO;
        }
        if (joined == PlayerSwitches.Joined.YES) {
            return true;
        }
        refused.add(uuid);
        activeProfile.remove(uuid);
        player.kick(com.mystipixel.royalskyblock.util.Text.color(plugin.messages().raw("profile.load-failed")));
        return false;
    }

    /** What players carried from a time without this plugin. */
    public SetAsideItems setAside() {
        return setAside;
    }

    /** True if the player was kicked on join because their profile couldn't be read. */
    public boolean refused(UUID player) {
        return refused.contains(player);
    }

    // true unless the preload already showed that no coop payout is waiting
    private boolean join(Player player) {
        UUID uuid = player.getUniqueId();
        Preloaded ready = preloaded.remove(uuid);
        if (ready != null) {
            if (debug()) {
                plugin.getLogger().info("Profile load for " + player.getName() + " served from preload (no queries on join).");
            }
            applyPreloaded(player, ready);
            if (ready.island() != null) {
                plugin.islands().preloaded(ready.island());
            }
            forgetMissingIsland(uuid);
            return !ready.payouts().isEmpty();
        }
        PlayerHandoff handoff = handoff();
        if (handoff != null && !claimed.containsKey(uuid)) {
            try {
                markActive(handoff, uuid);
            } catch (java.sql.SQLException e) {
                plugin.getLogger().warning("Could not record that " + player.getName() + " is on this server: "
                        + e.getMessage());
            }
        }
        loadOnJoin(player);
        forgetMissingIsland(uuid);
        return true;
    }

    // the player may have made their island on another server since this one last looked
    private void forgetMissingIsland(UUID uuid) {
        UUID active = activeProfile.get(uuid);
        if (active != null) {
            plugin.islands().forgetMissing(active);
            plugin.islands().peekIslandByProfile(active);   // warm the cache so placeholders don't read "no island"
        }
        refreshName(uuid);
        peekProfiles(uuid);   // and the profile list, so the first Tab of /is profile switch has names
    }

    // rosters keep the name each member had when they joined; bring it up to date
    private void refreshName(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null) {
            return;
        }
        String name = player.getName();
        for (Profile profile : profileCache.values()) {
            ProfileMember member = profile.member(uuid);
            if (member != null) {
                member.setName(name);
            }
        }
        plugin.writeAsync(() -> storage.renameMember(uuid, name));
    }

    // the synchronous join load, used when no preload is waiting
    private void loadOnJoin(Player player) {
        UUID uuid = player.getUniqueId();
        if (debug()) {
            plugin.getLogger().info("Profile load for " + player.getName()
                    + " falling back to synchronous queries (no preload available).");
        }
        List<Profile> profiles = storage.getProfilesByOwner(uuid);
        UUID active = storedActive(uuid);
        Profile coop = joinedCoop(uuid, active, profiles, id -> {
            Profile cached = profileCache.get(id);
            if (cached != null) {
                return cached;
            }
            Profile loaded = storage.findProfile(id);
            if (loaded != null) {
                cacheProfile(loaded);
            }
            return loaded;
        });

        if (profiles.isEmpty() && coop == null) {
            startNewProfile(player, active);
            return;
        }

        UUID currentActive = active;
        boolean activeValid = coop != null
                || currentActive != null && profiles.stream().anyMatch(p -> p.id().equals(currentActive));
        if (!activeValid) {
            active = profiles.get(0).id();
            storage.setActiveProfile(uuid, active);
        }
        activeProfile.put(uuid, active);
        loadOnJoin(player, active, null, firstProfileAt(uuid, profiles, coop));
    }

    // when they got their first profile, as far as the ones they still have tell
    private static long firstProfileAt(UUID player, List<Profile> own, @Nullable Profile coop) {
        long first = own.stream().mapToLong(Profile::createdAt).min().orElse(Long.MAX_VALUE);
        ProfileMember member = coop == null ? null : coop.member(player);
        if (member != null) {
            first = Math.min(first, member.joinedAt());
        }
        return first == Long.MAX_VALUE ? 0 : first;
    }

    // data: the profile's row if it was read already
    private void loadOnJoin(Player player, UUID profile, @Nullable ProfileData data, long profileSince) {
        if (setAside.waiting(player, profileSince)) {
            data = data != null ? data : state.savedData(profile, player.getUniqueId());
            setAside.store(player, data);
            data = data != null ? data : ProfileData.fresh();   // not asked again: from here on nothing may fail
        }
        state.load(player, profile, data);
        setAside.loaded(player, !(storage instanceof com.mystipixel.royalskyblock.data.EcoStorage));
    }

    // A player who has no profile. Their very first one takes over what they carry, from before this plugin. After
    // that, what they carry belongs to the profile they were last on, so a new one starts empty.
    private void startNewProfile(Player player, @Nullable UUID lastActive) {
        UUID uuid = player.getUniqueId();
        UUID created = createDefaultProfile(player, lastActive == null ? preparedProfile(player) : null).id();
        storage.setActiveProfile(uuid, created);
        activeProfile.put(uuid, created);
        prepared.remove(uuid);
        if (lastActive != null) {
            loadOnJoin(player, created, ProfileData.fresh(), 0);
            return;
        }
        setAside.forget(uuid);   // all they carry becomes the profile's
        state.notes().loaded(uuid, created, Map.of());
        state.save(player, created);
    }

    // The id under which their old eco data waits for their first profile, or null.
    private @Nullable UUID preparedProfile(Player player) {
        if (takeOver == null) {
            // with the resolver off, copying would write their empty own data over it
            TakeOver unused = storage instanceof SqlStorage ? storage.findTakeOver(player.getUniqueId()) : null;
            if (unused != null) {
                plugin.getLogger().severe("The eco data " + player.getName() + " had before was already moved for their"
                        + " first profile, which needs profiles.eco-resolver on. They start without it; it stays"
                        + " stored for profile " + unused.profile() + ".");
            }
            return null;
        }
        TakeOver moved = storage.findTakeOver(player.getUniqueId());
        return moved == null ? null : moved.profile();
    }

    // Apply preloaded state on the main thread, mirroring the synchronous path; only rare corrections
    // (a new player, a stale active id) still query.
    private void applyPreloaded(Player player, Preloaded ready) {
        UUID uuid = player.getUniqueId();
        List<Profile> profiles = ready.profiles();
        for (Profile p : profiles) {
            cacheProfile(p);
        }
        if (ready.coop() != null) {
            cacheProfile(ready.coop());
        }

        if (profiles.isEmpty() && ready.coop() == null) {
            startNewProfile(player, ready.active());
            return;
        }

        long since = firstProfileAt(uuid, profiles, ready.coop());
        UUID saved = ready.active();
        UUID active = saved;
        boolean activeValid = ready.coop() != null
                || saved != null && profiles.stream().anyMatch(p -> p.id().equals(saved));
        if (!activeValid) {
            active = profiles.get(0).id();
            storage.setActiveProfile(uuid, active);
            activeProfile.put(uuid, active);
            loadOnJoin(player, active, null, since);   // preloaded blob was for a different profile
            return;
        }
        activeProfile.put(uuid, active);
        loadOnJoin(player, active, ready.data(), since);
    }

    /**
     * On quit: save the player's live state into their active profile. The row is written on the database thread,
     * ahead of the handoff release queued after it. Main thread.
     */
    public void handleQuit(Player player) {
        quit(player, false);
    }

    /** As {@link #handleQuit}, but the row is written before this returns. For plugin disable. */
    public void handleShutdown(Player player) {
        quit(player, true);
    }

    private void quit(Player player, boolean shuttingDown) {
        prepared.remove(player.getUniqueId());
        setAside.forget(player.getUniqueId());
        UUID active = null;
        if (!refused.remove(player.getUniqueId())) {
            try {
                active = getActiveProfileId(player.getUniqueId());
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                plugin.getLogger().severe("Could not save " + player.getName() + " on quit: " + e.getMessage()
                        + ". Their stored rows are kept as they were.");
            }
        }
        // a save folded into one that now never runs is answered by this final save
        CompletableFuture<Boolean> saved;
        PlayerSwitches network = plugin.network();
        if (network != null) {
            UUID last = active;
            CompletableFuture<Boolean> written = new CompletableFuture<>();
            saved = written;
            network.quit(player.getUniqueId(), last, () -> state.lastState(player, last, written))
                    .whenComplete((ok, error) -> written.complete(error == null && ok));
        } else if (active == null) {
            saved = CompletableFuture.completedFuture(false);
        } else if (shuttingDown) {
            saved = CompletableFuture.completedFuture(state.save(player, active));
        } else {
            saved = state.saveQueued(player, active);
        }
        saveAnswers.answerWith(player.getUniqueId(), active, saved);
        // behind whatever is still queued: a switch just before may not have written the profile it left yet
        state.rows().forgetQueued(player.getUniqueId(), network != null);
        state.notes().forget(player.getUniqueId());
        saveRequests.forget(player.getUniqueId());
        toldInvite.remove(player.getUniqueId());
        toldRemoved.remove(player.getUniqueId());
        toldWaiting.remove(player.getUniqueId());
        activeProfile.remove(player.getUniqueId());
        offlineActive.remove(player.getUniqueId());
        profileLists.remove(player.getUniqueId());
        listChanges.remove(player.getUniqueId());   // a read still running is not kept: they are offline
        // A second login may have preloaded before this session's save above; applying it on join would hand
        // back items given away since.
        preloaded.remove(player.getUniqueId());
        releaseHandoff(player.getUniqueId());
        if (!shuttingDown) {
            for (Profile profile : List.copyOf(profileCache.values())) {
                if (profile.isMember(player.getUniqueId()) || profile.id().equals(active)) {
                    forgetIfUnused(profile.id(), player.getUniqueId());
                }
            }
        }
    }

    /**
     * Periodic save of an online player's active profile: captured now, written on the storage thread.
     * Skips a player whose profile isn't loaded yet rather than querying for it. Main thread.
     */
    public void autosave(Player player) {
        UUID active = loadedActiveProfileId(player.getUniqueId());
        if (active != null) {
            state.saveInBackground(player, active);
        }
    }

    /** See {@link com.mystipixel.royalskyblock.api.RoyalSkyblockApi#profileNote}. */
    public @Nullable String note(UUID player, String key) {
        UUID active = loadedActiveProfileId(player);
        return active == null ? null : state.notes().get(player, active, key);
    }

    /** See {@link com.mystipixel.royalskyblock.api.RoyalSkyblockApi#profileNoteOf}. */
    public CompletableFuture<String> storedNote(UUID player, UUID profile, String key) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("The database is not open"));
        }
        CompletableFuture<String> note = new CompletableFuture<>();
        db.submit("note of profile " + profile, () -> {
            try {
                note.complete(state.storedNote(player, profile, key));
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                note.completeExceptionally(e);   // the caller's to handle: not an error of this plugin
            }
        }).whenComplete((done, error) -> {
            if (error != null) {
                note.completeExceptionally(error);   // it never ran: the plugin stops
            }
        });
        return note;
    }

    /** See {@link com.mystipixel.royalskyblock.api.RoyalSkyblockApi#setProfileNote}. */
    public boolean setNote(UUID player, String key, @Nullable String value) {
        UUID active = loadedActiveProfileId(player);
        return active != null && state.notes().set(player, active, key, value);
    }

    /**
     * On-demand save of an online player's active profile, through the same path as {@link #autosave}.
     * Rate limited by {@link SaveRequests}: a request inside the cooldown becomes one save at its end.
     * False if the player has no loaded profile. Main thread.
     */
    public boolean requestSave(Player player) {
        return requestSave(player, null);
    }

    /**
     * As {@link #requestSave(Player)}, completing on the main thread once a row holding the player's state as
     * it is now has been written: true if it was, false if the write failed or there is nothing to save.
     * Folded requests share one write. Main thread.
     */
    public CompletableFuture<Boolean> requestSaveTracked(Player player) {
        CompletableFuture<Boolean> written = new CompletableFuture<>();
        if (!requestSave(player, written)) {
            written.complete(false);
        }
        return written;
    }

    private boolean requestSave(Player player, @Nullable CompletableFuture<Boolean> written) {
        UUID uuid = player.getUniqueId();
        if (loadedActiveProfileId(uuid) == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        switch (saveRequests.request(uuid, now)) {
            case NOW -> {
                // includes anyone folded into a deferred save that never ran
                if (written != null) {
                    saveAnswers.add(uuid, written);
                }
                saveAnswers.answerWith(uuid, loadedActiveProfileId(uuid), autosaveTracked(player));
            }
            case DEFERRED -> {
                if (written != null) {
                    saveAnswers.add(uuid, written);
                }
                scheduleDeferredSave(uuid);
            }
            case COALESCED -> {
                if (written != null) {
                    saveAnswers.add(uuid, written);
                }
            }
        }
        return true;
    }

    // scheduled twice it still saves once: due() is true for the first only
    private void scheduleDeferredSave(UUID uuid) {
        long ticks = Math.max(1L, (saveRequests.remainingMillis(uuid, System.currentTimeMillis()) + 49L) / 50L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (saveRequests.due(uuid, System.currentTimeMillis())) {
                Player online = Bukkit.getPlayer(uuid);
                saveAnswers.answerWith(uuid, loadedActiveProfileId(uuid), online != null
                        ? autosaveTracked(online) : CompletableFuture.completedFuture(false));
            }
        }, ticks);
    }

    // As autosave, with the outcome of the row write: false too when nothing could be saved.
    private CompletableFuture<Boolean> autosaveTracked(Player player) {
        UUID active = loadedActiveProfileId(player.getUniqueId());
        return active == null ? CompletableFuture.completedFuture(false) : state.saveInBackground(player, active);
    }

    /** Goes on with the folded saves and the save answers a reload cancelled. From createTasks(). */
    public void resumeSaves() {
        answers.resume();
        saveRequests.deferred().forEach(this::scheduleDeferredSave);
    }

    /** Runs a save request that came in off the main thread; at disable if no tick comes before that. */
    public void onNextTick(Runnable request) {
        answers.next(request);
    }

    /**
     * Hands out the save answers no tick will deliver any more. Plugin disable, main thread, once the database
     * thread has finished.
     */
    public void finishAnswers() {
        state.rows().abandonQueued();
        answers.runWaiting();   // a switch tells how its save went from a tick that doesn't come any more
        saveAnswers.finish(java.time.Duration.ofSeconds(2));
        answers.close();
    }

    private Profile createDefaultProfile(Player player, @Nullable UUID id) {
        Profile profile = buildProfile(id != null ? id : UUID.randomUUID(), player, Gamemode.SOLO, null, List.of());
        if (!storage.insertProfile(profile)) {
            // must not become the active one: nothing would lead back to what is saved in it
            throw new com.mystipixel.royalskyblock.data.StorageException("Could not make a profile", null);
        }
        cacheProfile(profile);
        reloadProfiles(player.getUniqueId());
        fireCreated(profile);
        return profile;
    }

    private Profile buildProfile(Player player, Gamemode gamemode, @Nullable String name, List<Profile> existing) {
        return buildProfile(UUID.randomUUID(), player, gamemode, name, existing);
    }

    private Profile buildProfile(UUID id, Player player, Gamemode gamemode, @Nullable String name,
                                 List<Profile> existing) {
        long now = Instant.now().toEpochMilli();
        String finalName = name != null && !name.isBlank() ? name.trim() : nextFruitName(existing);
        Profile profile = new Profile(id, player.getUniqueId(), finalName, gamemode, now);
        profile.putMember(new ProfileMember(player.getUniqueId(), player.getName(), IslandRole.OWNER, now));
        return profile;
    }

    // Why a chosen profile name can't be used, or null if it can: colour codes, length, and duplicate
    // names (which make one unreachable by name).
    private static @Nullable Reason nameProblem(String raw, List<Profile> existing) {
        String name = cleanName(raw);
        if (name.isEmpty() || name.length() > 16) {
            return new Reason("profile.errors.name-length");
        }
        if (!name.matches("[A-Za-z0-9 _-]+")) {
            return new Reason("profile.errors.name-chars");
        }
        if (existing.stream().anyMatch(p -> p.name().equalsIgnoreCase(name))) {
            return new Reason("profile.errors.name-taken", "name", name);
        }
        return null;
    }

    // the name with colour codes removed and surrounding space trimmed
    private static String cleanName(String raw) {
        return raw.replaceAll("(?i)[&\u00a7][0-9a-fk-orx]", "").trim();
    }

    private String nextFruitName(List<Profile> existing) {
        for (String fruit : FRUIT_NAMES) {
            boolean taken = existing.stream().anyMatch(p -> p.name().equalsIgnoreCase(fruit));
            if (!taken) {
                return fruit;
            }
        }
        return "Profile-" + (existing.size() + 1);
    }

    /**
     * Create a new profile for the player and switch to it (fresh island + empty state). Fails if the
     * player is at the profile cap.
     */
    public CompletableFuture<Profile> createProfile(Player player, Gamemode gamemode, @Nullable String name) {
        if (leaving(player.getUniqueId())) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("network.leaving")));
        }
        List<Profile> existing;
        try {
            existing = storage.getProfilesByOwner(player.getUniqueId());
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            plugin.getLogger().severe(e.getMessage() + ": " + (e.getCause() != null ? e.getCause().getMessage() : ""));
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.storage")));
        }
        int max = plugin.conf().getInt("profiles.max-profiles", 3);
        if (existing.size() >= max) {
            return CompletableFuture.failedFuture(
                    new ReasonException(new Reason("profile.errors.limit", "max", String.valueOf(max))));
        }
        if (name != null && !name.isBlank()) {
            Reason problem = nameProblem(name, existing);
            if (problem != null) {
                return CompletableFuture.failedFuture(new ReasonException(problem));
            }
            name = cleanName(name);
        }
        Profile profile = buildProfile(player, gamemode, name, existing);
        // asked before the profile exists: a refused switch must not leave a new profile behind
        UUID current = getActiveProfileId(player.getUniqueId());
        if (current != null) {
            Reason refused = player.isDead() ? new Reason("profile.errors.dead")
                    : readingNext.contains(player.getUniqueId()) ? new Reason("profile.errors.switching")
                    : plugin.bank().moving(player.getUniqueId()) ? new Reason("profile.errors.bank-busy")
                    : askSwitch(player, current, profile.id(), ProfilePreSwitchEvent.Cause.COMMAND);
            if (refused != null) {
                return CompletableFuture.failedFuture(new ReasonException(refused));
            }
        }
        if (!storage.insertProfile(profile)) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.storage")));
        }
        cacheProfile(profile);
        reloadProfiles(player.getUniqueId());
        fireCreated(profile);
        // the caller says "welcome to your new island", so no second line about one being made
        // and a new profile has no saved row to read, so the switch follows at once
        return switchProfile(player, profile.id(), false, null, ProfileData.fresh()).thenApply(ok -> profile);
    }

    /**
     * Switch the player to another of their profiles: save current state, load the target's, and take
     * them to its island (creating one if the profile has none yet). Completes {@code false} if the
     * target isn't theirs.
     */
    public CompletableFuture<Boolean> switchProfile(Player player, UUID targetId) {
        return switchProfile(player, targetId, true, ProfilePreSwitchEvent.Cause.COMMAND);
    }

    // Lets other plugins flush what they hold for the old profile, or refuse while a write of theirs is in
    // flight. Null when the switch may go on.
    private static @Nullable Reason askSwitch(Player player, UUID from, UUID to, ProfilePreSwitchEvent.Cause cause) {
        ProfilePreSwitchEvent pre = new ProfilePreSwitchEvent(player, from, to, cause);
        Bukkit.getPluginManager().callEvent(pre);
        if (!pre.isCancelled()) {
            return null;
        }
        String why = pre.getDenyMessage();
        return why == null || why.isBlank()
                ? new Reason("profile.errors.plugin-busy")
                : new Reason("profile.errors.plugin-refused", "reason", why);
    }

    /** Take a player who accepted an invite to the coop; the switch cooldown doesn't hold them back. */
    public CompletableFuture<Boolean> switchToJoined(Player player, UUID coop) {
        lastSwitch.remove(player.getUniqueId());
        return switchProfile(player, coop);
    }

    // active profiles whose write is still queued; a quick relog must not read the one before
    private final Map<UUID, UUID> savingActive = new ConcurrentHashMap<>();

    private @Nullable UUID storedActive(UUID player) {
        UUID queued = savingActive.get(player);
        return queued != null ? queued : storage.getActiveProfile(player);
    }

    // players whose next profile is being read; a second switch meanwhile is refused
    private final java.util.Set<UUID> readingNext = ConcurrentHashMap.newKeySet();

    // a null cause means the caller has already asked other plugins
    private CompletableFuture<Boolean> switchProfile(Player player, UUID targetId, boolean announceNewIsland,
                                                     @Nullable ProfilePreSwitchEvent.Cause cause) {
        return switchProfile(player, targetId, announceNewIsland, cause, null);
    }

    // Reads the target's row on the database thread and then runs the switch, with every check made again.
    // Someone removed from a coop is moved at once instead: they still carry the coop's things.
    private CompletableFuture<Boolean> readThenSwitch(Player player, UUID targetId, boolean announceNewIsland,
                                                      @Nullable ProfilePreSwitchEvent.Cause cause, DbExecutor db) {
        UUID uuid = player.getUniqueId();
        if (!readingNext.add(uuid)) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.switching")));
        }
        return db.submit("read profile " + targetId, () -> {
            ProfileData row = state.savedData(targetId, uuid);
            return row != null ? row : ProfileData.fresh();
        }).handleAsync((row, error) -> {
            readingNext.remove(uuid);
            if (error != null) {
                plugin.getLogger().severe("Could not switch " + player.getName() + " to profile " + targetId + ": "
                        + error.getMessage());
                return CompletableFuture.<Boolean>failedFuture(
                        new ReasonException(new Reason("profile.errors.storage")));
            }
            if (!stillHere(player)) {
                return CompletableFuture.completedFuture(false);
            }
            return switchProfile(player, targetId, announceNewIsland, cause, row);
        }, db.mainThread()).thenCompose(java.util.function.Function.identity());
    }

    private CompletableFuture<Boolean> switchProfile(Player player, UUID targetId, boolean announceNewIsland,
                                                     @Nullable ProfilePreSwitchEvent.Cause cause,
                                                     @Nullable ProfileData read) {
        UUID uuid = player.getUniqueId();
        if (leaving(uuid)) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("network.leaving")));
        }
        Profile target = getProfile(targetId);
        if (target == null || !canUse(uuid, target)) {
            return CompletableFuture.completedFuture(false);
        }
        UUID current = getActiveProfileId(uuid);
        if (targetId.equals(current)) {
            return CompletableFuture.completedFuture(true);
        }
        if (cause == ProfilePreSwitchEvent.Cause.COMMAND && deleting.contains(targetId)) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.deleting")));
        }
        if (player.isDead()) {
            // the new profile's health would be set on a dead player, and their drops are still being decided
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.dead")));
        }
        long waitMillis = plugin.conf().getLong("profiles.switch-cooldown-seconds", 0) * 1000L;
        long sinceLast = System.currentTimeMillis() - lastSwitch.getOrDefault(uuid, 0L);
        if (cause == ProfilePreSwitchEvent.Cause.COMMAND && sinceLast < waitMillis
                && !player.hasPermission("royalskyblock.bypass")) {
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.switch-cooldown",
                    "seconds", String.valueOf((waitMillis - sinceLast + 999) / 1000))));
        }
        if (plugin.bank().moving(uuid)) {
            // its refund or payout would land in the next profile's purse
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.bank-busy")));
        }

        DbExecutor db = plugin.db();
        if (read == null && db != null && cause != ProfilePreSwitchEvent.Cause.COOP_REMOVED) {
            return readThenSwitch(player, targetId, announceNewIsland, cause, db);
        }
        // read the target first: if it fails, nothing has been saved or switched yet
        ProfileData targetData;
        try {
            ProfileData queued = state.pendingData(targetId, uuid);
            targetData = queued != null ? queued : read != null ? read : state.savedData(targetId, uuid);
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            plugin.getLogger().severe("Could not switch " + player.getName() + " to profile " + targetId + ": "
                    + e.getMessage() + ": " + (e.getCause() != null ? e.getCause().getMessage() : ""));
            return CompletableFuture.failedFuture(new ReasonException(new Reason("profile.errors.storage")));
        }

        // before the close below, so what other plugins hand back is saved with the profile it belongs to
        if (current != null) {
            Reason refused = cause == null ? null : askSwitch(player, current, targetId, cause);
            if (refused != null) {
                return CompletableFuture.failedFuture(new ReasonException(refused));
            }
            if (!player.isOnline() || !current.equals(activeProfile.get(uuid))) {
                return CompletableFuture.completedFuture(false);   // a listener kicked or moved them
            }
        }

        closeView(player);

        if (current != null) {
            CompletableFuture<Boolean> saved = state.saveQueued(player, current);
            // told next tick: a caller may hand something back at once, and the inventory is about to be replaced
            CompletableFuture<Boolean> told = new CompletableFuture<>();
            saveAnswers.answerWith(uuid, current, told);
            answers.next(() -> saved.thenAccept(told::complete));
        }
        savingActive.put(uuid, targetId);
        PlayerSwitches network = plugin.network();
        Runnable store = network == null ? () -> storage.setActiveProfile(uuid, targetId)
                : network.activeProfile(uuid, targetId);
        plugin.writeAsync(() -> {
            try {
                store.run();
            } finally {
                savingActive.remove(uuid, targetId);
            }
        });
        activeProfile.put(uuid, targetId);
        lastSwitch.put(uuid, System.currentTimeMillis());
        state.load(player, targetId, targetData != null ? targetData : ProfileData.fresh());
        state.clearCarriedOver(player);
        Bukkit.getPluginManager().callEvent(new ProfileSwitchEvent(player, current, targetId));
        deliverOwedPayouts(player);   // anything held back while they were on an Ironman profile

        // take them to the target island (creating it if this profile has never had one)
        if (announceNewIsland && plugin.islands().getIslandByProfile(targetId) == null) {
            // a profile without an island gets a new one; say so rather than drop them on a fresh island unannounced
            plugin.messages().send(player, "profile.switch-new-island", "name", target.name());
        }
        return plugin.islands().ensureIsland(targetId)
                .thenCompose(island -> plugin.islands().teleportToIsland(player, island))
                .thenApply(ok -> true);
    }

    // Items on the cursor and in the crafting grid aren't part of the inventory contents, so they would ride along
    // to the next profile. Closing the view puts them back into the inventory before it is saved.
    private static void closeView(Player player) {
        player.closeInventory();
        org.bukkit.inventory.ItemStack carried = player.getItemOnCursor();
        if (!carried.isEmpty()) {
            player.setItemOnCursor(null);
            for (org.bukkit.inventory.ItemStack left : player.getInventory().addItem(carried).values()) {
                player.getWorld().dropItem(player.getLocation(), left);
            }
        }
    }

    // --- moving to another server, see PlayerSwitches ---

    /** Why the player can't go to another server right now, or null. Main thread. */
    public @Nullable Reason holdBack(Player player) {
        UUID uuid = player.getUniqueId();
        UUID active = loadedActiveProfileId(uuid);
        if (player.isDead()) {
            return new Reason("network.dead");
        }
        if (active == null || readingNext.contains(uuid)) {
            return new Reason("profile.errors.switching");
        }
        if (plugin.bank().moving(uuid) || plugin.upgrades().paying(uuid)) {
            return new Reason("profile.errors.bank-busy");
        }
        return askSwitch(player, active, active, ProfilePreSwitchEvent.Cause.SERVER_CHANGE);
    }

    /** Puts what they hold in an open menu into the inventory. False when that got them kicked or moved. */
    public boolean tuckAway(Player player) {
        UUID active = loadedActiveProfileId(player.getUniqueId());
        closeView(player);
        return player.isOnline() && active != null && active.equals(loadedActiveProfileId(player.getUniqueId()));
    }

    /**
     * Takes everything of the profile off the player and returns it, for the server they go to. Null, and nothing
     * taken, when it can't be saved.
     *
     * @param written whether it reached the database
     */
    public @Nullable ProfileData takeAll(Player player, UUID profile, CompletableFuture<Boolean> written) {
        closeView(player);   // again: the crafting grid can be filled without opening anything
        if (!player.isOnline()) {
            return null;
        }
        ProfileData data = state.lastState(player, profile, written);
        if (data != null) {
            saveAnswers.answerWith(player.getUniqueId(), written);
            state.empty(player);
        }
        return data;
    }

    /**
     * Writes the player's rows whose write failed before; the next server must not read the old ones. False when that
     * fails again. Off the main thread.
     */
    public boolean writeFailedSaves(UUID player) {
        return state.rows().writeFailed(player);
    }

    /** Drops them, once the player had a session elsewhere. */
    public void forgetFailedSaves(UUID player) {
        state.rows().dropFailed(player);
    }

    /** They stay here after all: what {@link #takeAll} took is theirs again. */
    public void giveBack(Player player, UUID profile, ProfileData data) {
        state.load(player, profile, data);
    }

    /**
     * The role {@code player} may act with on {@code island} right now. A roster member has their role only
     * while the island's profile is their active one; on another of their profiles they are a visitor, so
     * nothing crosses between profiles through a shared island. {@code island.protection.members-need-active-profile:
     * false} gives the roster role regardless. From memory only.
     */
    public IslandRole actingRole(UUID player, Island island) {
        Profile profile = cachedProfile(island.profileId());
        if (profile == null) {
            return IslandRole.VISITOR;
        }
        return actingRole(profile, player, loadedActiveProfileId(player),
                plugin.conf().getBoolean("island.protection.members-need-active-profile", true));
    }

    /**
     * Whether someone who isn't on the roster may build here because the island trusts them. Never on an Ironman
     * island or an Ironman profile (either would be outside help), only on the profile they were on when they were
     * trusted, and by default only while a
     * member is on this server playing the island's profile. From memory only.
     */
    public boolean trustedBuilder(Player player, Island island) {
        UUID trustedOn = island.trustedProfile(player.getUniqueId());
        if (trustedOn == null || !plugin.conf().getBoolean("island.trust.enabled", true)) {
            return false;
        }
        Profile host = cachedProfile(island.profileId());
        if (!trustedOn.equals(loadedActiveProfileId(player.getUniqueId()))) {
            return false;
        }
        Profile own = cachedProfile(trustedOn);
        boolean memberHere = host != null && host.members().stream()
                .anyMatch(member -> host.id().equals(loadedActiveProfileId(member.uuid())));
        return trustedBuilder(host, own, player.getUniqueId(), memberHere,
                plugin.conf().getBoolean("island.trust.needs-member-online", true));
    }

    /**
     * Whether a visitor's own profile allows them to take things from this island, once its owner lets visitors:
     * never from or to an Ironman profile, and never a member who is on another of their profiles. From memory only.
     */
    public boolean guestMayTake(Player visitor, Island island) {
        UUID active = loadedActiveProfileId(visitor.getUniqueId());
        return active != null && guestMayTake(cachedProfile(island.profileId()), cachedProfile(active),
                visitor.getUniqueId());
    }

    static boolean guestMayTake(@Nullable Profile host, @Nullable Profile own, UUID visitor) {
        return trustedBuilder(host, own, visitor, true, false);
    }

    static boolean trustedBuilder(@Nullable Profile host, @Nullable Profile own, UUID player, boolean memberHere,
                                  boolean needsMember) {
        return host != null && own != null
                && host.gamemode() != Gamemode.IRONMAN && own.gamemode() != Gamemode.IRONMAN
                && !host.isMember(player)   // their own coop, on another profile: items would cross between the two
                && (memberHere || !needsMember);
    }

    static IslandRole actingRole(Profile islandProfile, UUID player, @Nullable UUID activeProfile,
                                 boolean needActive) {
        IslandRole role = islandProfile.roleOf(player);
        if (role == IslandRole.VISITOR || !needActive) {
            return role;
        }
        return islandProfile.id().equals(activeProfile) ? role : IslandRole.VISITOR;
    }

    /**
     * Every profile the player owns or belongs to, oldest first, read on the storage thread. Without those being
     * deleted.
     */
    public CompletableFuture<List<com.mystipixel.royalskyblock.api.ProfileInfo>> listProfiles(UUID player) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        return db.submit("list profiles of " + player, () -> {
            java.util.LinkedHashMap<UUID, Profile> found = new java.util.LinkedHashMap<>();
            for (Profile owned : storage.getProfilesByOwner(player)) {
                found.put(owned.id(), owned);
            }
            for (UUID id : storage.getProfileIdsByMember(player)) {
                Profile joined = found.containsKey(id) ? null : storage.getProfile(id);
                if (joined != null) {
                    found.put(id, joined);
                }
            }
            UUID active = storedActive(player);
            return found.values().stream()
                    // after the reads: a delete that ended since they began has fired its event by now
                    .filter(p -> !deleting.contains(p.id()))
                    .sorted(java.util.Comparator.comparingLong(Profile::createdAt))
                    .map(p -> new com.mystipixel.royalskyblock.api.ProfileInfo(p.id(), p.name(), p.gamemode().key(),
                            p.owner(), p.createdAt(), p.id().equals(active)))
                    .toList();
        });
    }

    private boolean canUse(UUID player, Profile profile) {
        return profile.owner().equals(player) || profile.isMember(player);
    }

    /** Take the player to their active profile's island, creating it if this profile has none yet. */
    public CompletableFuture<Boolean> goToActiveIsland(Player player) {
        UUID active = getActiveProfileId(player.getUniqueId());
        if (active == null) {
            return CompletableFuture.completedFuture(false);
        }
        return plugin.islands().ensureIsland(active)
                .thenCompose(island -> plugin.islands().teleportToIsland(player, island));
    }

    /**
     * Take the player to their active profile's island; false, creating nothing, when it has none (never made,
     * or deleted). {@code /is create} is what makes one.
     */
    public CompletableFuture<Boolean> goHome(Player player) {
        UUID active = getActiveProfileId(player.getUniqueId());
        if (active == null) {
            return CompletableFuture.completedFuture(false);
        }
        Island island;
        try {
            island = plugin.islands().getIslandByProfileFresh(active);
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (island == null) {
            return CompletableFuture.completedFuture(false);
        }
        return plugin.islands().teleportToIsland(player, island);
    }

    /** Whether the player's active profile already has an island. */
    public boolean activeHasIsland(Player player) {
        UUID active = getActiveProfileId(player.getUniqueId());
        return active != null && plugin.islands().getIslandByProfile(active) != null;
    }

    /**
     * Delete one of the player's profiles (and its island). Refuses to delete the active profile or the
     * player's only remaining profile.
     */
    public CompletableFuture<Boolean> deleteProfile(Player player, UUID targetId) {
        UUID uuid = player.getUniqueId();
        Profile target = getProfile(targetId);
        if (target == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!target.owner().equals(uuid)) {
            plugin.messages().sendPlain(player, "profile.delete-not-owner");
            return CompletableFuture.completedFuture(false);
        }
        if (deleting.contains(targetId)) {
            plugin.messages().sendPlain(player, "profile.delete-running");
            return CompletableFuture.completedFuture(false);
        }
        if (targetId.equals(getActiveProfileId(uuid))) {
            plugin.messages().sendPlain(player, "profile.delete-active");
            return CompletableFuture.completedFuture(false);
        }
        if (storage.getProfilesByOwner(uuid).size() <= 1) {
            plugin.messages().sendPlain(player, "profile.delete-only");
            return CompletableFuture.completedFuture(false);
        }
        // Money in any bank on the profile (members' personal accounts included) would become unreachable,
        // so the delete waits until it is withdrawn.
        List<String> funded = new java.util.ArrayList<>();
        plugin.bank().invalidate(BankService.coopId(targetId));   // what is stored now, not a few seconds ago
        double coopBalance = plugin.bank().balance(BankService.coopId(targetId));
        if (coopBalance > 0) {
            funded.add(plugin.messages().raw("profile.delete-bank-coop", "amount", plugin.bank().money(coopBalance)));
        }
        for (ProfileMember member : target.members()) {
            plugin.bank().invalidate(BankService.personalId(targetId, member.uuid()));
            double personal = plugin.bank().balance(BankService.personalId(targetId, member.uuid()));
            if (personal > 0) {
                funded.add(plugin.messages().raw("profile.delete-bank-personal",
                        "amount", plugin.bank().money(personal), "player", member.name()));
            }
        }
        if (!funded.isEmpty()) {
            plugin.messages().sendPlain(player, "profile.delete-banks",
                    "banks", String.join(plugin.messages().raw("profile.delete-bank-separator"), funded));
            return CompletableFuture.completedFuture(false);
        }

        // The island's host claim comes first: while a member has it loaded on another server the delete is
        // refused there, and nothing below may have happened by then.
        // fresh: a coop member on another server may have just created the island
        Island island = plugin.islands().getIslandByProfileFresh(targetId);
        if (island != null) {
            // throwing the island away with its profile is a reset too
            Reason tooSoon = plugin.resetCooldown().refusal(player);
            if (tooSoon != null) {
                return CompletableFuture.failedFuture(new ReasonException(tooSoon));
            }
        }
        java.util.Set<UUID> formerMembers = target.members().stream().map(ProfileMember::uuid)
                .filter(member -> !member.equals(uuid)).collect(java.util.stream.Collectors.toUnmodifiableSet());
        CompletableFuture<Void> claimed = island != null
                ? plugin.islands().claimForDelete(island.id())
                : CompletableFuture.completedFuture(null);
        deleting.add(targetId);   // already while the claim is waiting; fireDeleted takes it out
        return afterClaim(claimed, () -> {
            // asked before anyone is removed: a plugin that refuses must find the coop untouched
            Reason refused = island == null ? null : plugin.islands().askDelete(island,
                    com.mystipixel.royalskyblock.api.IslandPreDeleteEvent.Cause.PROFILE_DELETE, uuid);
            if (refused != null) {
                plugin.islands().releaseUnusedDeleteClaim(island.id());
                throw new ReasonException(refused);
            }
            // paid in while the claim was waiting
            if (target.members().stream().anyMatch(member -> hasMoney(BankService.personalId(targetId, member.uuid())))
                    || hasMoney(BankService.coopId(targetId))) {
                if (island != null) {
                    plugin.islands().releaseUnusedDeleteClaim(island.id());
                }
                throw new ReasonException(new Reason("profile.delete-bank-changed"));
            }
            if (!closeRoster(target) || !recordPayouts(target, formerMembers)) {
                if (island != null) {
                    plugin.islands().releaseUnusedDeleteClaim(island.id());
                }
                throw new ReasonException(new Reason("profile.errors.storage"));
            }
            removeMembersForDelete(uuid, target);
        }, () -> {
            profileCache.remove(targetId);
            offlineProfiles.remove(targetId);
            forgetProfiles(uuid);
            CompletableFuture<Void> worldDelete = island != null
                    ? plugin.islands().deleteIsland(island.id())
                    : CompletableFuture.completedFuture(null);
            return worldDelete
                    .thenRun(() -> {
                        if (island != null) {
                            plugin.resetCooldown().start(uuid);
                        }
                    })
                    .thenRun(() -> {
                        // its own marker goes with it, and rewards-per: player still has to know
                        storage.raisePaidLevel(uuid, target.rewardLevel());
                        if (!storage.deleteProfile(targetId)) {
                            throw new ReasonException(new Reason("profile.errors.storage"));
                        }
                    })
                    .thenRun(() -> dropForfeits(targetId))
                    .whenComplete((ignored, error) -> profileCache.remove(targetId))   // anything that re-read it meanwhile
                    .thenRun(() -> fireDeleted(targetId, uuid, formerMembers))
                    .thenApply(ignored -> true);
        }).whenComplete((ok, error) -> {
            if (error != null) {
                deleting.remove(targetId);
                forgetProfiles(uuid);   // a list read meanwhile lacks it
            }
        });
    }

    private void fireCreated(Profile profile) {
        fireOnMain(() -> new ProfileCreateEvent(profile.id(), profile.owner(), profile.gamemode().key()));
    }

    private void fireRemoved(Profile coop, ProfileMember member, CoopMemberRemoveEvent.Cause cause,
                             @Nullable UUID actor, CoopMemberRemoveEvent.Settlement settlement) {
        Island island = plugin.islands().getIslandByProfile(coop.id());
        UUID islandId = island != null ? island.id() : null;
        fireOnMain(() -> new CoopMemberRemoveEvent(coop.id(), islandId, member.uuid(), member.name(), cause, actor,
                settlement));
    }

    // listeners expect the main thread; a delete can finish on the storage thread
    private void fireOnMain(java.util.function.Supplier<org.bukkit.event.Event> event) {
        onMainThread(() -> Bukkit.getPluginManager().callEvent(event.get()));
    }

    private void onMainThread(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            plugin.reloadSafe().next(task);
        }
    }

    // what former members left with a coop that is now deleted; nobody can claim it any more
    private void dropForfeits(UUID coop) {
        Runnable drop = () -> {
            try {
                storage.getForfeits(coop).forEach(forfeits::expire);
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                plugin.getLogger().warning(e.getMessage() + "; dropped once their time runs out.");
            }
        };
        if (Bukkit.isPrimaryThread()) {
            drop.run();
        } else {
            plugin.reloadSafe().next(drop);
        }
    }

    private void fireDeleted(UUID profileId, UUID owner, java.util.Set<UUID> formerMembers) {
        onMainThread(() -> {
            try {
                Bukkit.getPluginManager().callEvent(new ProfileDeleteEvent(profileId, owner, formerMembers));
            } finally {
                deleting.remove(profileId);
            }
        });
    }

    /**
     * Runs {@code strip} and then {@code rest} once {@code claim} succeeded; a failed claim fails the result
     * with neither run.
     */
    static <T> CompletableFuture<T> afterClaim(CompletableFuture<?> claim, Runnable strip,
                                              java.util.function.Supplier<CompletableFuture<T>> rest) {
        return claim.thenCompose(ignored -> {
            strip.run();
            return rest.get();
        });
    }

    // Nobody can accept an invite to the coop any more. False when that failed, or when someone has just joined
    // on another server and isn't known here yet.
    private boolean closeRoster(Profile target) {
        try {
            invites.drop(target.id());
            Profile now = storage.findProfile(target.id());
            return now != null && now.members().stream().allMatch(member -> target.isMember(member.uuid()));
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            plugin.getLogger().severe("Could not delete profile " + target.id() + ": " + e.getMessage());
            return false;
        }
    }

    // false, with nothing recorded, when one member's payout couldn't be: the delete must not go on without it
    private boolean recordPayouts(Profile target, java.util.Set<UUID> members) {
        for (UUID member : members) {
            if (!storage.addCoopPayout(member, target.id())) {
                members.forEach(recorded -> storage.removeCoopPayout(recorded, target.id()));
                return false;
            }
        }
        return true;
    }

    // Everyone but the owner leaves, exactly as if kicked, so each is moved off or recorded as owed and gets
    // their carried items back. Their bank savings were checked before. Main thread.
    private void removeMembersForDelete(UUID owner, Profile target) {
        List<ProfileMember> others = target.members().stream()
                .filter(member -> !member.uuid().equals(owner))
                .toList();
        for (ProfileMember member : others) {
            target.removeMember(member.uuid());
            storage.removeMember(target.id(), member.uuid());
            storage.addCoopPayout(member.uuid(), target.id());   // again, as in remove()
        }
        for (ProfileMember member : others) {
            // nobody is left to claim anything, so this is a payout whatever the coop rules say
            fireRemoved(target, member, CoopMemberRemoveEvent.Cause.PROFILE_DELETED, owner,
                    CoopMemberRemoveEvent.Settlement.PAYOUT);
            Player online = Bukkit.getPlayer(member.uuid());
            if (online != null) {
                plugin.messages().send(online, "coop.profile-deleted", "profile", target.name());
            }
            try {
                settleRemoved(member.uuid(), target.id());
            } catch (RuntimeException e) {
                // one member's failure must not leave the rest without a payout record
                plugin.getLogger().severe("Coop payout for " + member.uuid() + " from deleted profile " + target.id()
                        + " ran into an error: " + e.getMessage());
            }
        }
    }

    /**
     * Invite a player to the inviter's active Coop profile, and tell them if they are here. Completes on the main
     * thread with why not, or null on success.
     */
    public CompletableFuture<@Nullable Reason> invite(Player inviter, Player target) {
        return invite(inviter, target.getUniqueId(), target.getName());
    }

    /** As {@link #invite(Player, Player)}, for a player who may be on another server. */
    public CompletableFuture<@Nullable Reason> invite(Player inviter, UUID target, String name) {
        Reason refused = refuseInvite(inviter, target, name);
        UUID coop = getActiveProfileId(inviter.getUniqueId());
        if (refused != null || coop == null) {
            return CompletableFuture.completedFuture(refused);
        }
        UUID by = inviter.getUniqueId();
        String byName = inviter.getName();
        java.time.Duration valid = java.time.Duration.ofSeconds(
                plugin.conf().getLong("coop.invite-timeout-seconds", 60));
        return inviteStep(() -> {
            invites.put(target, coop, by, byName, valid);
            return true;
        }).handle((stored, error) -> {
            if (error != null) {
                return new Reason("profile.errors.storage");
            }
            invitesChanged++;
            Player here = Bukkit.getPlayer(target);
            if (here != null) {
                plugin.messages().sendInvite(here, byName);
                toldInvite.put(target, TOLD_AT_ONCE);
            }
            return null;
        });
    }

    // on the database thread; completes on the main thread, an error logged
    private <T> CompletableFuture<T> inviteStep(java.util.concurrent.Callable<T> step) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("shutting down"));
        }
        return db.submit("coop invite", step).whenCompleteAsync((ok, error) -> {
            if (error != null) {
                plugin.getLogger().severe("A coop invite failed: " + error.getMessage());
            }
        }, db.mainThread());
    }

    private @Nullable Reason refuseInvite(Player inviter, UUID target, String name) {
        Profile active = getActiveProfile(inviter);
        if (active == null) {
            return new Reason("coop.errors.no-profile");
        }
        if (active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-coop-profile",
                    "gamemode", active.gamemode().name().toLowerCase(Locale.ROOT), "profile", active.name());
        }
        if (!mayInvite(active, inviter.getUniqueId())) {
            return new Reason("coop.errors.invite-not-owner");
        }
        if (target.equals(inviter.getUniqueId())) {
            return new Reason("coop.errors.invite-self");
        }
        if (active.isMember(target)) {
            return new Reason("coop.errors.already-member", "player", name);
        }
        Island island = plugin.islands().getIslandByProfile(active.id());
        int max = island != null ? plugin.upgrades().coopMemberCap(island)
                : plugin.conf().getInt("coop.max-members", 4);
        if (active.memberCount() >= max) {
            return new Reason("coop.errors.full", "max", String.valueOf(max));
        }
        return null;
    }

    // expiry of the last invite each player here was told of, so the poll tells them once; main thread
    private final Map<UUID, Long> toldInvite = new java.util.HashMap<>();
    // told by the server they were invited on, before the invite was read back
    private static final long TOLD_AT_ONCE = -1;
    // raised with every invite sent or used here; a list read before that is out of date
    private long invitesChanged;

    /** Tells players here about invites from before they came, or sent on another server. Main thread. */
    public void announceInvites() {
        DbExecutor db = plugin.db();
        if (db == null || !storage.keepsInvites()) {
            return;
        }
        long before = invitesChanged;
        db.submit("read coop invites", invites::stored).whenCompleteAsync((open, error) -> {
            if (error != null) {
                return;                          // an outage is reported where something depends on it
            }
            if (before != invitesChanged) {
                announceInvites();
                return;
            }
            toldInvite.values().removeIf(until -> until != TOLD_AT_ONCE && open.stream().noneMatch(invite -> invite.expiresAt() == until));
            for (CoopInvite invite : open) {
                Player player = Bukkit.getPlayer(invite.player());
                if (player == null || loadedActiveProfileId(invite.player()) == null) {
                    continue;
                }
                Long told = toldInvite.put(invite.player(), invite.expiresAt());
                if (told == null || told != TOLD_AT_ONCE && told != invite.expiresAt()) {
                    plugin.messages().sendInvite(player, invite.inviterName());
                }
            }
        }, db.mainThread());
    }


    private static boolean mayInvite(Profile coop, UUID inviter) {
        IslandRole role = coop.roleOf(inviter);
        return role == IslandRole.OWNER || role == IslandRole.CO_OWNER;
    }

    /** Outcome of an accept attempt: the joined profile on success, else a reason code. */
    public record AcceptResult(@Nullable Profile profile, @Nullable String error) {
    }

    /** Accept a pending coop invite. Re-checks the member cap at accept time (it may have filled since). */
    public CompletableFuture<AcceptResult> acceptInvite(Player target) {
        return takeInvite(target).handle((invite, error) -> {
            if (error != null) {
                return new AcceptResult(null, "storage");
            }
            // gone, or being moved to another server
            return stillHere(target) && loadedActiveProfileId(target.getUniqueId()) != null
                    ? join(target, invite) : new AcceptResult(null, "none");
        });
    }

    private CompletableFuture<@Nullable CoopInvite> takeInvite(Player target) {
        UUID uuid = target.getUniqueId();
        return inviteStep(() -> invites.take(uuid)).whenComplete((invite, error) -> {
            if (error == null) {
                invitesChanged++;
                toldInvite.remove(uuid);
            }
        });
    }

    private AcceptResult join(Player target, @Nullable CoopInvite invite) {
        if (invite == null) {
            return new AcceptResult(null, "none");
        }
        if (invite.expired()) {
            return new AcceptResult(null, "expired");
        }
        if (deleting.contains(invite.profileId())) {
            return new AcceptResult(null, "none");       // being deleted: joining would bring it back
        }
        Profile profile = getProfile(invite.profileId());
        if (profile == null) {
            return new AcceptResult(null, "none");
        }
        if (profile.isMember(target.getUniqueId())) {
            return new AcceptResult(profile, null); // already joined
        }
        if (!mayInvite(profile, invite.inviter())) {
            return new AcceptResult(null, "none");       // demoted or gone since: the invite went with their right
        }
        Island island = plugin.islands().getIslandByProfile(profile.id());
        int max = island != null ? plugin.upgrades().coopMemberCap(island)
                : plugin.conf().getInt("coop.max-members", 4);
        ProfileMember joining = new ProfileMember(target.getUniqueId(), target.getName(),
                IslandRole.MEMBER, Instant.now().toEpochMilli());
        // counted in the database: another server may have filled the roster since this copy was read
        boolean joined = false;
        switch (storage.addMember(profile.id(), joining, max)) {
            case FULL -> {
                return new AcceptResult(null, "full");
            }
            case FAILED -> {
                return new AcceptResult(null, "none");
            }
            case ALREADY -> profile.putMember(joining);
            case ADDED -> {
                profile.putMember(joining);
                joined = true;
                record(profile, CoopEvent.Type.JOIN, joining, invite.inviter(), invite.inviterName());
            }
        }
        storage.removeCoopPayout(target.getUniqueId(), profile.id());
        toldRemoved.remove(target.getUniqueId());
        if (island != null && island.removeGuest(target.getUniqueId())) {
            // or an old trust would give a former member their rights back after they leave
            plugin.islands().writeIsland(island,
                    () -> storage.updateIslandGuest(island.id(), target.getUniqueId(), null));
        }
        try {
            if (storage.removeForfeit(profile.id(), target.getUniqueId())) {
                plugin.messages().send(target, "coop.claim.back");   // not claimed yet: it is all theirs again
            }
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            // it stays listed; a claim and the expiry both check the roster first
            plugin.getLogger().warning(e.getMessage());
        }
        forgetProfiles(target.getUniqueId());
        notifyJoin(profile, target.getUniqueId(), target.getName());
        if (joined) {
            Bukkit.getPluginManager().callEvent(new com.mystipixel.royalskyblock.api.CoopMemberJoinEvent(
                    profile.id(), target.getUniqueId(), invite.inviter()));
        }
        return new AcceptResult(profile, null);
    }

    /** Tell the online members of a profile that someone just joined. */
    private void notifyJoin(Profile profile, UUID joiner, String name) {
        for (ProfileMember m : profile.members()) {
            if (m.uuid().equals(joiner)) {
                continue;
            }
            Player online = Bukkit.getPlayer(m.uuid());
            if (online != null) {
                plugin.messages().send(online, "coop.member-joined", "player", name);
            }
        }
    }

    /** Whether there was an invite to deny. */
    public CompletableFuture<Boolean> denyInvite(Player target) {
        return takeInvite(target).thenApply(java.util.Objects::nonNull);
    }

    /** The coop rules as configured right now. */
    public CoopRules coopRules() {
        return CoopRules.of(plugin.conf());
    }

    public CoopForfeits forfeits() {
        return forfeits;
    }

    /**
     * What came of a kick: refused with a reason, the member removed, or (with {@code coop.kick.mode: vote})
     * one more vote counted.
     */
    public record KickResult(@Nullable Reason error, boolean removed, int votes, int needed) {
        private static KickResult refused(Reason error) {
            return new KickResult(error, false, 0, 0);
        }

        private static KickResult of(@Nullable Reason error) {
            return new KickResult(error, error == null, 0, 0);
        }
    }

    /** Kick a member from the actor's active Coop profile, or vote for it, whichever the coop rules say. */
    public KickResult kick(Player actor, String targetName) {
        Profile active = getActiveProfile(actor);
        if (active == null || active.gamemode() != Gamemode.COOP) {
            return KickResult.refused(new Reason("coop.errors.not-on-coop"));
        }
        CoopRules rules = coopRules();
        if (rules.vote()) {
            try {
                return voteKick(actor, active, targetName, rules);
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                plugin.getLogger().severe("Could not count a coop vote: " + e.getMessage());
                return KickResult.refused(new Reason("profile.errors.storage"));
            }
        }
        IslandRole role = active.roleOf(actor.getUniqueId());
        if (role != IslandRole.OWNER && role != IslandRole.CO_OWNER) {
            return KickResult.refused(new Reason("coop.errors.kick-not-owner"));
        }
        ProfileMember target = memberByName(active, targetName);
        if (target == null) {
            return KickResult.refused(new Reason("coop.errors.no-member", "player", targetName));
        }
        if (target.role() == IslandRole.OWNER) {
            return KickResult.refused(new Reason("coop.errors.kick-owner"));
        }
        if (role == IslandRole.CO_OWNER && target.role() == IslandRole.CO_OWNER) {
            return KickResult.refused(new Reason("coop.errors.kick-co-owner"));
        }
        if (target.uuid().equals(actor.getUniqueId())) {
            return KickResult.refused(new Reason("coop.errors.kick-self"));
        }
        return KickResult.of(remove(active, target, CoopMemberRemoveEvent.Cause.KICK, actor.getUniqueId(), rules));
    }

    // coop.kick.mode: vote. Any member may call one; being on the coop profile is what makes a vote count.
    private KickResult voteKick(Player actor, Profile active, String targetName, CoopRules rules) {
        Profile fresh = storage.findProfile(active.id());   // votes come from every server, so count on the stored roster
        if (fresh == null) {
            return KickResult.refused(new Reason("coop.errors.not-on-coop"));
        }
        active.copyFrom(fresh);
        if (!active.isMember(actor.getUniqueId())) {
            return KickResult.refused(new Reason("coop.errors.not-member"));
        }
        ProfileMember target = memberByName(active, targetName);
        if (target == null) {
            return KickResult.refused(new Reason("coop.errors.no-member", "player", targetName));
        }
        if (target.uuid().equals(actor.getUniqueId())) {
            return KickResult.refused(new Reason("coop.errors.kick-self"));
        }
        long now = System.currentTimeMillis();
        ProfileMember voter = active.member(actor.getUniqueId());
        if (!rules.mayVote(voter, target, now)) {
            return KickResult.refused(new Reason("coop.errors.vote-too-new", "player", target.name(),
                    "days", String.valueOf(CoopRules.days(rules.voterMillis()))));
        }
        java.util.Set<UUID> voters = active.members().stream().filter(member -> rules.mayVote(member, target, now))
                .map(ProfileMember::uuid).collect(java.util.stream.Collectors.toSet());
        boolean inactive = rules.inactive(lastSeen(target, now), now);
        switch (rules.step(voters.size(), target.role() == IslandRole.OWNER, inactive)) {
            case TWO_PLAYERS_ACTIVE -> {
                return KickResult.refused(rules.inactiveMillis() == 0
                        ? new Reason("coop.errors.kick-two-players-never")
                        : new Reason("coop.errors.kick-two-players", "player", target.name(),
                        "days", String.valueOf(rules.inactiveDays())));
            }
            case OWNER_ACTIVE -> {
                return KickResult.refused(rules.inactiveMillis() == 0 ? new Reason("coop.errors.kick-owner")
                        : new Reason("coop.errors.kick-owner-active", "days", String.valueOf(rules.inactiveDays())));
            }
            case REMOVE_INACTIVE -> {
                return KickResult.of(remove(active, target, CoopMemberRemoveEvent.Cause.INACTIVE, null, rules));
            }
            case VOTE -> {
                // counted below
            }
        }
        long since = now - rules.voteMillis();
        boolean voted = storage.getKickVotes(active.id(), target.uuid(), since).contains(actor.getUniqueId());
        if (!storage.addKickVote(active.id(), target.uuid(), actor.getUniqueId(), now)) {
            return KickResult.refused(new Reason("profile.errors.storage"));
        }
        int needed = rules.votesNeeded(voters.size());
        int votes = (int) storage.getKickVotes(active.id(), target.uuid(), since).stream()
                .filter(voters::contains).count();
        if (votes >= needed) {
            return KickResult.of(remove(active, target, CoopMemberRemoveEvent.Cause.VOTE_KICK, null, rules));
        }
        for (ProfileMember member : active.members()) {
            Player online = Bukkit.getPlayer(member.uuid());
            // voting again renews the vote, but the others have already been told
            if (!voted && online != null && !online.equals(actor) && voters.contains(member.uuid())) {
                plugin.messages().send(online, "coop.vote-called", "voter", actor.getName(), "player", target.name(),
                        "votes", String.valueOf(votes), "needed", String.valueOf(needed));
            }
        }
        return new KickResult(null, false, votes, needed);
    }

    // the last time any server of this network had them online, or when they joined the coop if later
    private long lastSeen(ProfileMember member, long now) {
        if (Bukkit.getPlayer(member.uuid()) != null) {
            return now;
        }
        long stored = storage.lastSeen(member.uuid());
        // with nothing in a shared database, this server can't tell whether they play on another one
        boolean blind = stored <= 0 && storage instanceof SqlStorage sql && sql.shared();
        return CoopRules.lastSeen(member.joinedAt(), stored,
                blind ? 0 : Bukkit.getOfflinePlayer(member.uuid()).getLastSeen(), now);
    }

    /** Leave the player's active Coop profile (non-owner only). Returns why not, or null on success. */
    public @Nullable Reason leave(Player player) {
        Reason refused = leaveRefusal(player);
        if (refused != null) {
            return refused;
        }
        Profile active = getActiveProfile(player);
        return remove(active, active.member(player.getUniqueId()), CoopMemberRemoveEvent.Cause.LEAVE,
                player.getUniqueId(), coopRules());
    }

    /** Why the player can't leave the profile they are on, or null if they can. */
    public @Nullable Reason leaveRefusal(Player player) {
        Profile active = getActiveProfile(player);
        if (active == null || active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-on-coop");
        }
        if (active.roleOf(player.getUniqueId()) == IslandRole.OWNER) {
            return new Reason("coop.errors.owner-cant-leave");
        }
        return active.isMember(player.getUniqueId()) ? null : new Reason("coop.errors.not-member");
    }

    // Takes a member off the roster and settles what they had there. What they are owed, or what the coop may
    // claim, is on record before they are gone: a failed write refuses the removal instead of losing it.
    private @Nullable Reason remove(Profile coop, ProfileMember member, CoopMemberRemoveEvent.Cause cause,
                                    @Nullable UUID actor, CoopRules rules) {
        UUID uuid = member.uuid();
        long now = System.currentTimeMillis();
        java.util.function.BooleanSupplier record = () -> rules.forfeit()
                ? storage.addForfeit(new CoopForfeit(coop.id(), uuid, nameOf(member), now, now + rules.claimMillis(), null))
                : storage.addCoopPayout(uuid, coop.id());
        if (!record.getAsBoolean()) {
            return new Reason("profile.errors.storage");
        }
        if (member.role() == IslandRole.OWNER && !handToSuccessor(coop, member)
                || !storage.removeMember(coop.id(), uuid)) {
            undoRecord(coop.id(), uuid, rules);
            return new Reason("profile.errors.storage");
        }
        // again: another server that looked in between saw them still on the roster and dropped the record
        record.getAsBoolean();
        if (rules.forfeit()) {
            storage.removeCoopPayout(uuid, coop.id());   // one or the other, never both
        } else {
            dropForfeit(coop.id(), uuid);
        }
        coop.removeMember(uuid);
        ProfileMember by = cause == CoopMemberRemoveEvent.Cause.KICK ? coop.member(actor) : null;
        record(coop, switch (cause) {
            case VOTE_KICK -> CoopEvent.Type.VOTE_KICK;
            case INACTIVE -> CoopEvent.Type.INACTIVE;
            case LEAVE -> CoopEvent.Type.LEAVE;
            default -> CoopEvent.Type.KICK;
        }, member, by);
        storage.clearKickVotes(coop.id(), uuid);
        fireRemoved(coop, member, cause, actor, rules.forfeit()
                ? CoopMemberRemoveEvent.Settlement.FORFEIT : CoopMemberRemoveEvent.Settlement.PAYOUT);
        if (rules.forfeit()) {
            tellForfeited(coop, member, rules);
        }
        settleRemoved(uuid, coop.id());
        return null;
    }

    // adds to the history members can open; by is null when nobody in the coop did it alone
    private void record(Profile coop, CoopEvent.Type type, ProfileMember member, @Nullable ProfileMember by) {
        record(coop, type, member, by == null ? null : by.uuid(), by == null ? null : nameOf(by));
    }

    private void record(Profile coop, CoopEvent.Type type, ProfileMember member, @Nullable UUID by,
                        @Nullable String byName) {
        try {
            storage.addCoopEvent(coop.id(), new CoopEvent(type, member.uuid(), nameOf(member), by, byName,
                    System.currentTimeMillis()));
        } catch (RuntimeException e) {
            // it already happened: the rest of it must still run
            plugin.getLogger().warning("Could not add to the history of coop " + coop.id() + ": " + e.getMessage());
        }
    }

    /** Who joined, left, was removed or changed rank, newest first. Throws StorageException. */
    public List<CoopEvent> coopHistory(Profile coop, int limit) {
        return storage.getCoopHistory(coop.id(), limit);
    }

    // old rosters can lack a name; what they leave behind is claimed by name, so it needs one
    private static String nameOf(ProfileMember member) {
        if (member.name() != null && !member.name().isEmpty()) {
            return member.name();
        }
        String known = Bukkit.getOfflinePlayer(member.uuid()).getName();
        return known != null ? known : member.uuid().toString().substring(0, 8);
    }

    private void undoRecord(UUID coop, UUID member, CoopRules rules) {
        if (rules.forfeit()) {
            dropForfeit(coop, member);
        } else {
            storage.removeCoopPayout(member, coop);
        }
    }

    private void dropForfeit(UUID coop, UUID member) {
        try {
            storage.removeForfeit(coop, member);
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            // harmless: a claim and the expiry both find them still on the roster
            plugin.getLogger().warning(e.getMessage());
        }
    }

    private void tellForfeited(Profile coop, ProfileMember gone, CoopRules rules) {
        String time = forfeits.format(rules.claimMillis());
        for (ProfileMember member : coop.members()) {
            Player online = Bukkit.getPlayer(member.uuid());
            if (online != null) {
                plugin.messages().send(online, "coop.claim.available", "player", nameOf(gone), "time", time);
            }
        }
        Player online = Bukkit.getPlayer(gone.uuid());
        if (online != null) {
            plugin.messages().send(online, "coop.claim.forfeited", "profile", coop.name());
        }
    }

    // an owner voted out for being away: the longest-serving co-owner takes over, else the longest-serving member
    private boolean handToSuccessor(Profile coop, ProfileMember owner) {
        ProfileMember next = successor(coop.members(), owner.uuid());
        if (next == null || !makeOwner(coop, next, owner)) {
            return false;
        }
        record(coop, CoopEvent.Type.TRANSFER, next, null);
        return true;
    }

    static @Nullable ProfileMember successor(java.util.Collection<ProfileMember> members, UUID owner) {
        return members.stream().filter(member -> !member.uuid().equals(owner))
                .min(java.util.Comparator.comparing((ProfileMember member) -> member.role() != IslandRole.CO_OWNER)
                        .thenComparingLong(ProfileMember::joinedAt)).orElse(null);
    }

    // the new owner in the store, the cached copy and the upgrade grants; the old one steps down to co-owner
    private boolean makeOwner(Profile coop, ProfileMember next, ProfileMember previous) {
        if (!storage.transferOwner(coop.id(), next.uuid(), previous.uuid())) {
            return false;
        }
        coop.putMember(new ProfileMember(next.uuid(), next.name(), IslandRole.OWNER, next.joinedAt()));
        coop.putMember(new ProfileMember(previous.uuid(), previous.name(), IslandRole.CO_OWNER, previous.joinedAt()));
        coop.setOwner(next.uuid());
        forgetProfiles(next.uuid());
        forgetProfiles(previous.uuid());
        // upgrade and perk grants were made to the old owner by name; give the new owner the same
        // next tick: Paper would hold them back until a running /is transfer is over
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            Island island = plugin.islands().getIslandByProfile(coop.id());
            if (island != null && next.uuid().equals(coop.owner())) {
                plugin.upgrades().replayUnlockCommands(island);
                plugin.perks().replayUnlockCommands(island);
            }
        });
        return true;
    }

    /** Promote a member to co-owner. Owner only. Returns why not, or null on success. */
    public @Nullable Reason promote(Player actor, String targetName) {
        return changeRole(actor, targetName, IslandRole.MEMBER, IslandRole.CO_OWNER,
                new Reason("coop.errors.already-co-owner", "player", targetName));
    }

    /** Demote a co-owner back to member. Owner only. Returns why not, or null on success. */
    public @Nullable Reason demote(Player actor, String targetName) {
        return changeRole(actor, targetName, IslandRole.CO_OWNER, IslandRole.MEMBER,
                new Reason("coop.errors.not-co-owner", "player", targetName));
    }

    private @Nullable Reason changeRole(Player actor, String targetName, IslandRole from, IslandRole to,
                                        Reason wrongState) {
        Profile active = getActiveProfile(actor);
        if (active == null || active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-on-coop");
        }
        if (active.roleOf(actor.getUniqueId()) != IslandRole.OWNER) {
            return new Reason("coop.errors.rank-not-owner");
        }
        ProfileMember target = memberByName(active, targetName);
        if (target == null) {
            return new Reason("coop.errors.no-member", "player", targetName);
        }
        if (target.uuid().equals(actor.getUniqueId())) {
            return new Reason("coop.errors.rank-self");
        }
        if (target.role() != from) {
            return wrongState;
        }
        if (!storage.setMemberRole(active.id(), target.uuid(), to)) {
            return new Reason("profile.errors.storage");
        }
        active.putMember(new ProfileMember(target.uuid(), target.name(), to, target.joinedAt()));
        record(active, to == IslandRole.CO_OWNER ? CoopEvent.Type.PROMOTE : CoopEvent.Type.DEMOTE, target,
                active.member(actor.getUniqueId()));
        return null;
    }

    /**
     * Transfer ownership of the actor's active Coop profile to another member: the target becomes OWNER
     * and the current owner steps down to co-owner. Current owner only. Returns why not, or null on ok.
     */
    public @Nullable Reason transferOwnership(Player actor, String targetName) {
        Profile active = getActiveProfile(actor);
        if (active == null || active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-on-coop");
        }
        if (active.roleOf(actor.getUniqueId()) != IslandRole.OWNER || !active.owner().equals(actor.getUniqueId())) {
            return new Reason("coop.errors.transfer-not-owner");
        }
        return transferOwnership(active, targetName, CoopEvent.Type.TRANSFER);
    }

    /**
     * A co-owner becomes the owner of a coop whose owner has been away for {@code coop.kick.inactive-days}; the old
     * owner steps down to co-owner and loses nothing. Not with {@code coop.kick.mode: vote}, where the members decide.
     * Returns why not, or null on success.
     */
    public @Nullable Reason takeOver(Player actor) {
        Profile active = getActiveProfile(actor);
        if (active == null || active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-on-coop");
        }
        CoopRules rules = coopRules();
        if (!rules.takeOver()) {
            return new Reason(rules.vote() ? "coop.errors.takeover-vote" : "coop.errors.takeover-off");
        }
        try {
            Profile fresh = storage.findProfile(active.id());   // a rank or owner may have changed on another server
            if (fresh == null) {
                return new Reason("coop.errors.not-on-coop");
            }
            active.copyFrom(fresh);
            IslandRole role = active.roleOf(actor.getUniqueId());
            if (role != IslandRole.CO_OWNER) {
                return new Reason(role == IslandRole.OWNER ? "coop.errors.transfer-self"
                        : "coop.errors.takeover-not-co-owner");
            }
            ProfileMember owner = active.member(active.owner());
            long now = System.currentTimeMillis();
            if (owner == null || !rules.inactive(lastSeen(owner, now), now)) {
                return new Reason("coop.errors.takeover-owner-active", "days", String.valueOf(rules.inactiveDays()));
            }
            Reason refused = transferOwnership(active, active.member(actor.getUniqueId()), CoopEvent.Type.TAKEOVER);
            if (refused != null) {
                return refused;
            }
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            plugin.getLogger().severe("Could not check a coop takeover: " + e.getMessage());
            return new Reason("profile.errors.storage");
        }
        for (ProfileMember member : active.members()) {
            Player online = Bukkit.getPlayer(member.uuid());
            if (online != null && !online.equals(actor)) {
                plugin.messages().send(online, "coop.taken-over", "player", actor.getName());
            }
        }
        return null;
    }

    /** A player's active profile and its island as the store has them now. */
    public record StaffView(Profile profile, @Nullable Island island) {
    }

    /**
     * The profile a player is on, online or not, for staff commands. Read fresh and kept out of the caches, which
     * would go on answering for a player who then switches on another server. Null when they have none, or when
     * the stored one is a coop they were removed from while offline (their next join moves them off it). Database
     * thread; throws StorageException.
     */
    public @Nullable StaffView staffView(UUID player) {
        UUID loaded = loadedActiveProfileId(player);
        UUID active = loaded != null ? loaded : storedActive(player);
        Profile profile = active == null ? null : storage.findProfile(active);
        return profile == null || !profile.isMember(player) ? null
                : new StaffView(profile, storage.getIslandByProfile(active));
    }

    /** As {@link #transferOwnership(Player, String)}, for staff, from a roster just read. Main thread. */
    public @Nullable Reason transferAsStaff(Profile fresh, String targetName) {
        Profile cached = cachedProfile(fresh.id());
        if (cached != null) {
            cached.copyFrom(fresh);
        }
        return transferOwnership(cached != null ? cached : fresh, targetName, CoopEvent.Type.STAFF_TRANSFER);
    }

    /** As {@link #transferOwnership(Player, String)}, for whoever owns the coop now, online or not. */
    private @Nullable Reason transferOwnership(Profile active, String targetName, CoopEvent.Type type) {
        if (active.gamemode() != Gamemode.COOP) {
            return new Reason("coop.errors.not-on-coop");
        }
        ProfileMember target = memberByName(active, targetName);
        return target == null ? new Reason("coop.errors.no-member", "player", targetName)
                : transferOwnership(active, target, type);
    }

    private @Nullable Reason transferOwnership(Profile active, ProfileMember target, CoopEvent.Type type) {
        UUID owner = active.owner();
        if (target.uuid().equals(owner)) {
            return new Reason("coop.errors.transfer-self");
        }
        // the coop counts towards the new owner's profile cap from now on
        int max = plugin.conf().getInt("profiles.max-profiles", 3);
        if (storage.getProfilesByOwner(target.uuid()).size() >= max) {
            return new Reason("coop.errors.transfer-profile-limit", "max", String.valueOf(max), "player", target.name());
        }
        ProfileMember self = active.member(owner);
        String name = Bukkit.getOfflinePlayer(owner).getName();
        ProfileMember previous = new ProfileMember(owner, name != null || self == null ? name : self.name(),
                IslandRole.OWNER, self != null ? self.joinedAt() : Instant.now().toEpochMilli());
        if (!makeOwner(active, target, previous)) {
            return new Reason("profile.errors.storage");
        }
        record(active, type, target, type == CoopEvent.Type.STAFF_TRANSFER ? null : previous);
        return null;
    }

    private ProfileMember memberByName(Profile profile, String name) {
        return profile.members().stream()
                .filter(m -> name.equalsIgnoreCase(m.name())).findFirst().orElse(null);
    }

    // if the player is online and on profileId, move them to one of their own profiles
    private void moveOffProfileIfActive(UUID player, UUID profileId) {
        moveOffProfileIfActive(player, profileId, 0);
    }

    private void moveOffProfileIfActive(UUID player, UUID profileId, int attempt) {
        Player online = Bukkit.getPlayer(player);
        if (online == null || !profileId.equals(getActiveProfileId(player))) {
            return;
        }
        // any open menu was drawn for the profile they lost; a kick arrives from outside the GUI, so close it
        online.closeInventory();
        UUID landing;
        try {
            landing = landingProfile(online);
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            // they can't stay on a coop they are no longer in; their quit save goes into the coop row (kept for
            // the payout), and their next join lands them on one of their own profiles
            kickOffCoop(online, e);
            return;
        }
        switchProfile(online, landing, true, ProfilePreSwitchEvent.Cause.COOP_REMOVED).whenComplete((ok, error) -> {
            if (error == null) {
                // other servers may change what they left there from now on
                plugin.eco().transiently(com.mystipixel.royalskyblock.hooks.EcoProfileBridge
                        .shadowUuid(player, profileId), () -> {
                });
            }
            if (error != null && online.isOnline()) {
                if (online.isDead()) {
                    // for as long as they stay on the death screen
                    Bukkit.getScheduler().runTaskLater(plugin,
                            () -> moveOffProfileIfActive(player, profileId, attempt), 20L);
                    return;
                }
                if (mayPass(error) && attempt < BANK_BUSY_RETRIES) {
                    // a bank write of theirs is still in flight, or they are dead: try again shortly instead of kicking them
                    Bukkit.getScheduler().runTaskLater(plugin,
                            () -> moveOffProfileIfActive(player, profileId, attempt + 1), 20L);
                    return;
                }
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (online.isOnline() && profileId.equals(activeProfile.get(online.getUniqueId()))) {
                        kickOffCoop(online, error);
                    }
                });
            }
        });
    }

    // A player with no other profile gets a fresh one to land on, where their coop payout is delivered.
    // Avoid Ironman (no outside help) unless they own nothing else and have no room for another profile.
    private UUID landingProfile(Player player) {
        List<Profile> owned = storage.getProfilesByOwner(player.getUniqueId());
        for (Profile profile : owned) {
            if (profile.gamemode() != Gamemode.IRONMAN && !deleting.contains(profile.id())) {
                return profile.id();
            }
        }
        int max = plugin.conf().getInt("profiles.max-profiles", 3);
        return owned.size() < max ? createDefaultProfile(player, null).id()
                : owned.stream().map(Profile::id).filter(id -> !deleting.contains(id)).findFirst().orElse(owned.get(0).id());
    }

    private static final int BANK_BUSY_RETRIES = 10;

    // a refusal that goes away by itself within moments
    private static boolean mayPass(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ReasonException re && ("profile.errors.bank-busy".equals(re.reason().key())
                    || "profile.errors.dead".equals(re.reason().key()) || "network.leaving".equals(re.reason().key()))) {
                return true;
            }
        }
        return false;
    }

    private void kickOffCoop(Player online, Throwable why) {
        plugin.getLogger().severe("Could not move " + online.getName() + " off a coop they left: " + why.getMessage()
                + ". They were kicked and land on their own profile next time they join.");
        online.kick(com.mystipixel.royalskyblock.util.Text.color(plugin.messages().raw("profile.load-failed")));
    }

    // A member is off the coop and what happens to their things is on record: move them off it if they are on
    // it, then pay out what they are owed. Their row and bank account on the coop are kept until then.
    private void settleRemoved(UUID member, UUID coop) {
        forgetProfiles(member);
        moveOffProfileIfActive(member, coop);   // saves what they carry into the coop row first
        Player online = Bukkit.getPlayer(member);
        if (online != null) {
            deliverCoopPayouts(online);
        }
        // offline: delivered on their next join, onto whichever profile they land on
    }

    // deliverCoopPayouts, but the usual answer (nothing owed) never makes the server thread wait
    private void deliverOwedPayouts(Player player) {
        DbExecutor db = plugin.db();
        if (db == null) {
            deliverCoopPayouts(player);
            return;
        }
        db.submit("coop payouts of " + player.getUniqueId(), () -> storage.getCoopPayouts(player.getUniqueId()))
                .thenAcceptAsync(owed -> {
                    if (!owed.isEmpty() && stillHere(player)) {
                        deliverCoopPayouts(player);
                    }
                }, db.mainThread());
    }

    /**
     * Runs {@code then} on the main thread once the player's profile list is in memory, so {@link #getProfiles}
     * does not have to read it there. At once when it already is. Main thread.
     */
    public void whenListed(Player player, Runnable then) {
        UUID uuid = player.getUniqueId();
        DbExecutor db = plugin.db();
        if (db == null || peekProfiles(uuid) != null) {
            then.run();
            return;
        }
        // one database thread: this runs after the read peekProfiles has just queued
        db.submit("await profile list", () -> {
        }).whenCompleteAsync((ignored, error) -> {
            if (!stillHere(player)) {
                return;
            }
            try {
                then.run();
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                plugin.getLogger().severe("Could not read the profiles of " + player.getName() + ": " + e.getMessage());
                plugin.messages().send(player, new Reason("profile.errors.storage"));
            }
        }, db.mainThread());
    }

    // Not isOnline(): that is also true for the old Player of someone who has relogged since, and giving items
    // to it loses them.
    private static boolean stillHere(Player player) {
        return Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    /**
     * Deliver every payout {@code player} is owed: personal bank savings from each coop they left into
     * their purse, and their carried items into inventory, then ender chest. Anything that doesn't fit or
     * can't be paid now stays owed and is retried on next join. Main thread.
     */
    public void deliverCoopPayouts(Player player) {
        UUID uuid = player.getUniqueId();
        if (leaving(uuid)) {
            return;   // delivered where they are going
        }
        UUID current = getActiveProfileId(uuid);
        List<UUID> owed = storage.getCoopPayouts(uuid);
        if (owed.isEmpty()) {
            return;
        }
        Profile here = getProfile(current);
        if (here != null && !here.isMember(uuid)) {
            return;   // on their way off a coop they lost: it would land there; delivered after the switch
        }
        if (here != null && here.gamemode() == Gamemode.IRONMAN) {
            // coop coins and items would be outside help, which Ironman forbids; they stay owed until the player
            // is on another profile
            // asked before and after the switch off the coop
            long now = System.currentTimeMillis();
            Long told = toldWaiting.put(uuid, now);
            if (told == null || now - told > WAITING_MESSAGE_MILLIS) {
                plugin.messages().send(player, "coop.payout-waiting-ironman");
            }
            return;
        }
        for (UUID from : owed) {
            Profile coop;
            try {
                // from the store, not the cache: a copy from before the kick would read as "re-invited" and
                // cancel what they are owed
                coop = storage.findProfile(from);
            } catch (com.mystipixel.royalskyblock.data.StorageException e) {
                plugin.getLogger().severe("Could not check " + player.getName() + "'s coop payout from " + from + ": "
                        + e.getMessage() + "; it stays owed and is retried on next join.");
                continue;
            }
            if (coop != null && coop.isMember(uuid)) {
                storage.removeCoopPayout(uuid, from);   // re-invited: everything is back where it was
                continue;
            }
            if (from.equals(current)) {
                continue;                               // never pay a profile into itself
            }
            String name = coop != null ? coop.name() : plugin.messages().raw("coop.former-coop");
            java.util.concurrent.atomic.AtomicReference<Map<String, String>> notes =
                    new java.util.concurrent.atomic.AtomicReference<>();
            if (handOver(player, from, uuid, current, name, HandOverText.PAYOUT, notes::set)) {
                if (current != null) {
                    // Other plugins move what they keep for this player on the coop to where the payout went.
                    // Before the record goes, so a crash in between fires it again rather than never.
                    Bukkit.getPluginManager().callEvent(new CoopPayoutEvent(player, from, current, notes.get()));
                }
                storage.removeCoopPayout(uuid, from);
            }
        }
    }

    /** The lang.yml keys a hand-over reports with; {@code former} fills %player% when it is a claim. */
    record HandOverText(String coins, String items, String partial, String former) {
        static final HandOverText PAYOUT =
                new HandOverText("coop.payout-coins", "coop.payout-items", "coop.payout-partial", "");
    }

    /**
     * Give {@code player} what {@code former} had on the coop {@code from}: personal bank savings and purse into
     * the purse, carried items into inventory, then ender chest. For a payout both are the same player.
     *
     * @return true once nothing is left there; false when something didn't fit or couldn't be moved, which stays
     *         where it was for the next try
     */
    boolean handOver(Player player, UUID from, UUID former, @Nullable UUID current, String name, HandOverText text) {
        return handOver(player, from, former, current, name, text, notes -> {
        });
    }

    /** @param notes told what other plugins kept with the row, null when that isn't known, before anything is given */
    boolean handOver(Player player, UUID from, UUID former, @Nullable UUID current, String name, HandOverText text,
                     java.util.function.Consumer<@Nullable Map<String, String>> notes) {
        boolean settled = true;
        ProfileData row;
        try {
            row = state.savedData(from, former);   // before paying anything, so a failed read pays nothing
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            plugin.getLogger().severe("Could not read what " + former + " had on coop " + from + ": "
                    + e.getMessage() + "; it stays there and can be tried again.");
            return false;
        }
        Map<String, String> kept = row == null ? null : row.notes();
        notes.accept(kept);

        double savings = plugin.bank().payOutAll(player, BankService.personalId(from, former),
                plugin.messages().raw("bank.notes.coop-payout", "profile", name,
                        "player", text.former().isEmpty() ? player.getName() : text.former()),
                former, text.former().isEmpty() ? player.getName() : text.former());
        double purse = plugin.bank().payOutPurse(player, from, former,
                text.former().isEmpty() ? player.getName() : text.former());
        if (savings < 0 || purse < 0) {
            settled = false;
        }
        double paid = Math.max(0, savings) + Math.max(0, purse);
        if (paid > 0) {
            plugin.messages().send(player, text.coins(), "amount", plugin.bank().money(paid), "profile", name,
                    "player", text.former());
        }

        List<org.bukkit.inventory.ItemStack> items = row == null ? List.of() : state.itemsOf(row);
        if (items == null) {
            // undecodable: keep the row, never guess
            plugin.getLogger().severe("Could not read the items " + former + " had on coop " + from
                    + "; they are kept and can be tried again.");
            return false;
        }
        if (items.isEmpty()) {
            if (row != null && settled) {
                state.rows().deleteNow(from, former);
            }
            return settled;
        }
        List<org.bukkit.inventory.ItemStack> rest = new java.util.ArrayList<>();
        CoopItemPayout.Result result = CoopItemPayout.deliver(items, pockets(player),
                () -> current == null || state.save(player, current),
                left -> {
                    rest.addAll(left);
                    ProfileData leftover = state.leftoverRow(left, kept);
                    return leftover != null && state.rows().saveNow(from, former, leftover);
                },
                () -> state.rows().deleteNow(from, former));
        switch (result) {
            case ALL_GIVEN -> plugin.messages().send(player, text.items(),
                    "count", String.valueOf(items.size()), "profile", name, "player", text.former());
            case PARTIAL -> {
                plugin.messages().send(player, text.partial(), "count", String.valueOf(rest.size()),
                        "profile", name, "player", text.former());
                settled = false;
            }
            case ROLLED_BACK -> {
                plugin.getLogger().severe("Could not store the rest of what " + former + " had on coop " + from
                        + "; the items handed to " + player.getName() + " were taken back and the original row is"
                        + " kept, to be tried again.");
                settled = false;
            }
        }
        return settled;
    }

    /** Delete the saved row of a former coop member. */
    void discard(UUID coop, UUID former) {
        state.rows().deleteNow(coop, former);
    }

    // the player's inventory, then ender chest, for a coop item payout
    static CoopItemPayout.Pockets<org.bukkit.inventory.ItemStack> pockets(Player player) {
        return new CoopItemPayout.Pockets<>() {
            @Override
            public Object snapshot() {
                return new org.bukkit.inventory.ItemStack[][]{
                        copy(player.getInventory().getContents()), copy(player.getEnderChest().getContents())};
            }

            @Override
            public void restore(Object snapshot) {
                org.bukkit.inventory.ItemStack[][] both = (org.bukkit.inventory.ItemStack[][]) snapshot;
                player.getInventory().setContents(both[0]);
                player.getEnderChest().setContents(both[1]);
            }

            @Override
            public List<org.bukkit.inventory.ItemStack> add(List<org.bukkit.inventory.ItemStack> items) {
                List<org.bukkit.inventory.ItemStack> left = new java.util.ArrayList<>(player.getInventory()
                        .addItem(items.toArray(new org.bukkit.inventory.ItemStack[0])).values());
                if (!left.isEmpty()) {
                    left = new java.util.ArrayList<>(player.getEnderChest()
                            .addItem(left.toArray(new org.bukkit.inventory.ItemStack[0])).values());
                }
                return left;
            }
        };
    }

    private static org.bukkit.inventory.ItemStack[] copy(org.bukkit.inventory.ItemStack[] contents) {
        org.bukkit.inventory.ItemStack[] out = new org.bukkit.inventory.ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            out[i] = contents[i] != null ? contents[i].clone() : null;
        }
        return out;
    }

    public String describe(Profile profile) {
        return plugin.messages().raw("profile.label",
                "gamemode", profile.gamemode().name().toLowerCase(Locale.ROOT), "name", profile.name());
    }
}
