package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.bank.BankTxn;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.CoopEvent;
import com.mystipixel.royalskyblock.profile.CoopForfeit;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileData;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.profile.ProfileNotes;
import com.mystipixel.royalskyblock.hooks.EcoPlayerValues;
import com.mystipixel.royalskyblock.takeover.EcoMove;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import com.mystipixel.royalskyblock.upgrade.PendingUpgrade;
import com.willfp.eco.core.config.Configs;
import com.willfp.eco.core.config.interfaces.Config;
import com.willfp.eco.core.data.PlayerProfile;
import com.willfp.eco.core.data.ServerProfile;
import com.willfp.eco.core.data.keys.PersistentDataKey;
import com.willfp.eco.core.data.keys.PersistentDataKeyType;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * {@link Storage} on eco's data layer ({@code storage.type: ECO}): islands, profiles, rosters and
 * banks go wherever eco's {@code data-handler} keeps everything else. Each row is one
 * {@link PersistentDataKeyType#CONFIG} value on a UUID (eco accepts any UUID, not just a player's);
 * rows without their own UUID get a name-based one from {@link #derived}.
 *
 * <p>Player-scoped keys live on {@code rsb-player:<uuid>}, never the player's own UUID:
 * {@link com.mystipixel.royalskyblock.hooks.EcoProfileBridge} swaps every non-local key on the player's
 * profile when they switch profiles. Keys are built in the constructor, not statically, so a server on
 * SQL storage never registers them. Writes are buffered by eco, so a hard crash loses the last save
 * interval.
 *
 * <p>Single-node only: eco caches non-player profiles for the whole uptime, and the index lists are
 * read-modify-write under a JVM-local lock, so two nodes would drop each other's entries. Networks use
 * SQL storage; the plugin warns at boot when this store sits on a shared handler.
 */
public final class EcoStorage implements Storage {

    // bumped only if a stored layout changes incompatibly; also marks a row as present at all
    private static final int SCHEMA = 1;
    // how long the storage thread waits for a save to get through eco; as long as for a bank movement
    private static final Duration SAVE_WAIT = Duration.ofSeconds(2);
    // the same for someone who waits to hear of their save, which holds up nothing else
    private static final Duration LAND_WAIT = Duration.ofSeconds(10);

    // ledger entries kept per account; older ones are dropped
    private static final int MAX_TXNS = 100;
    private static final int MAX_COOP_EVENTS = 100;

    private final RoyalSkyblockPlugin plugin;
    // the stamp of the profile data given to eco last, until it is known to be in the database
    private final Map<UUID, Long> given = new ConcurrentHashMap<>();

    // Rows. CONFIG for anything with more than one field, so a row is one read and one write.
    private final PersistentDataKey<Config> islandKey;
    private final PersistentDataKey<Config> profileKey;
    private final PersistentDataKey<Config> pendingKey;
    private final PersistentDataKey<Config> profileDataKey;
    private final PersistentDataKey<Config> bankKey;
    private final PersistentDataKey<List<String>> bankTxnsKey;

    // lookups SQL answered with an index; each lives on the UUID it is looked up by
    private final PersistentDataKey<String> activeProfileKey;   // on rsb-player:<player>
    private final PersistentDataKey<String> islandOfKey;        // on the profile's UUID
    private final PersistentDataKey<List<String>> ownedKey;     // on rsb-player:<player>
    private final PersistentDataKey<List<String>> memberOfKey;  // on rsb-player:<player>
    private final PersistentDataKey<List<String>> payoutKey;    // on rsb-player:<player>
    private final PersistentDataKey<Config> takeOverKey;        // on rsb-player:<player>
    private final PersistentDataKey<Config> ecoMoveKey;         // on rsb-player:<player>
    private final PersistentDataKey<String> lastResetKey;       // on rsb-player:<player>, epoch millis
    private final PersistentDataKey<String> paidLevelKey;       // on rsb-player:<player>
    private final PersistentDataKey<List<String>> forfeitKey;   // on the server profile, as is the next
    private final PersistentDataKey<List<String>> kickVoteKey;
    private final PersistentDataKey<List<String>> coopHistoryKey;   // on the profile's UUID, newest first

    // full scans, on the server profile (nil UUID) so every node shares one list
    private final PersistentDataKey<List<String>> islandIndexKey;
    private final PersistentDataKey<List<String>> pendingIndexKey;

    private final PersistentDataKey<String> migratedFromKey;

    // guards read-modify-write on the shared index lists; eco has no atomic update
    private final Object indexLock = new Object();

    public EcoStorage(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;

        this.islandKey = config("island");
        this.profileKey = config("profile");
        this.pendingKey = config("pending");
        this.profileDataKey = config("profile_data");
        this.bankKey = config("bank");
        this.bankTxnsKey = stringList("bank_txns");

        this.activeProfileKey = string("active_profile");
        this.islandOfKey = string("island_of");
        this.ownedKey = stringList("owned_profiles");
        this.memberOfKey = stringList("member_profiles");
        this.payoutKey = stringList("coop_payouts");
        this.takeOverKey = config("eco_take_over");
        this.ecoMoveKey = config("eco_move");
        this.lastResetKey = string("last_island_reset");
        this.paidLevelKey = string("paid_island_level");
        this.forfeitKey = stringList("coop_forfeits");
        this.kickVoteKey = stringList("coop_kick_votes");
        this.coopHistoryKey = stringList("coop_history");

        this.islandIndexKey = stringList("island_index");
        this.pendingIndexKey = stringList("pending_index");
        this.migratedFromKey = string(SqliteMigration.MARKER_KEY);
    }

    private PersistentDataKey<Config> config(String name) {
        return new PersistentDataKey<>(new NamespacedKey(plugin, name), PersistentDataKeyType.CONFIG,
                Configs.empty());
    }

    private PersistentDataKey<String> string(String name) {
        return new PersistentDataKey<>(new NamespacedKey(plugin, name), PersistentDataKeyType.STRING, "");
    }

    private PersistentDataKey<List<String>> stringList(String name) {
        return new PersistentDataKey<>(new NamespacedKey(plugin, name), PersistentDataKeyType.STRING_LIST,
                List.of());
    }

    @Override
    public boolean connect() {
        if (!Bukkit.getPluginManager().isPluginEnabled("eco")) {
            plugin.getLogger().severe("storage.type is ECO but eco is not enabled: cannot continue.");
            return false;
        }
        plugin.getLogger().info("RoyalSkyblock connected to ECO storage (eco data-handler: " + handlerName() + ").");
        return true;
    }

    private String handlerName() {
        try {
            org.bukkit.plugin.Plugin eco = Bukkit.getPluginManager().getPlugin("eco");
            String handler = eco == null ? null : eco.getConfig().getString("data-handler");
            return handler == null || handler.isBlank() ? "unknown" : handler.toLowerCase(Locale.ROOT);
        } catch (RuntimeException ignored) {
            return "unknown";
        }
    }

    /** Whether this store already holds islands, so a migration won't merge into a live store. */
    public boolean hasIslands() {
        return !readIndex(islandIndexKey).isEmpty();
    }

    /** The source a previous migration came from, or blank if this store was never migrated into. */
    public String migrationMarker() {
        return orEmpty(ServerProfile.load().read(migratedFromKey));
    }

    public void setMigrationMarker(String source) {
        ServerProfile.load().write(migratedFromKey, source);
    }

    @Override
    public void close() {
        // Nothing to release: eco owns the connection and flushes on its own disable, which runs after
        // ours because it is a hard dependency.
    }

    @Override
    public @Nullable Island getIsland(UUID id) {
        Config row = read(id, islandKey);
        if (!present(row)) {
            return null;
        }
        String worldName = row.getStringOrNull("world-name");
        String profileId = row.getStringOrNull("profile-id");
        if (worldName == null || profileId == null) {
            plugin.getLogger().severe("Island " + id + " is stored without a world or profile: skipping it.");
            return null;
        }
        Island island = new Island(id, uuid(profileId), worldName, getLong(row, "created-at"));
        island.setRadius(row.getInt("radius"));
        island.setLevel(row.getDouble("level"));
        island.setHome(row.getDouble("home-x"), row.getDouble("home-y"), row.getDouble("home-z"),
                (float) row.getDouble("home-yaw"), (float) row.getDouble("home-pitch"));
        island.loadSettings(row.getStringOrNull("settings"));
        island.loadGuestHome(row.getStringOrNull("guest-home"));
        island.loadGuests(row.getStringOrNull("guests"));
        island.loadUpgrades(row.getStringOrNull("upgrades"));
        island.setRewardLevel(row.getInt("reward-level"));
        island.setPerkLevel(row.getInt("perk-level"));
        island.setUnloadedAt(getLong(row, "unloaded-at"));
        return island;
    }

    @Override
    public @Nullable Island getIslandByProfile(UUID profileId) {
        String islandId = read(profileId, islandOfKey);
        return islandId == null || islandId.isBlank() ? null : getIsland(uuid(islandId));
    }

    /**
     * Every island, resolved one keyed read at a time from the shared index. The index can drift after a
     * crash; {@link #saveIsland} re-adds membership on every save, and ids that no longer resolve are
     * pruned here.
     */
    @Override
    public List<Island> getAllIslands() {
        List<String> index = readIndex(islandIndexKey);
        List<Island> out = new ArrayList<>(index.size());
        List<String> stale = new ArrayList<>();
        for (String id : index) {
            Island island = getIsland(uuid(id));
            if (island == null) {
                stale.add(id);
            } else {
                out.add(island);
            }
        }
        if (!stale.isEmpty()) {
            synchronized (indexLock) {
                List<String> current = new ArrayList<>(readIndex(islandIndexKey));
                if (current.removeAll(stale)) {
                    writeIndex(islandIndexKey, current);
                }
            }
            plugin.getLogger().warning("Pruned " + stale.size() + " island id(s) from the index that no "
                    + "longer resolve to an island.");
        }
        return out;
    }

    // a whole-row upsert: the SqliteMigration target, and what the targeted writes below go through
    public boolean saveIsland(Island island) {
        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("profile-id", island.profileId().toString());
        row.set("world-name", island.worldName());
        putLong(row, "created-at", island.createdAt());
        row.set("radius", island.radius());
        row.set("level", island.level());
        row.set("home-x", island.homeX());
        row.set("home-y", island.homeY());
        row.set("home-z", island.homeZ());
        row.set("home-yaw", (double) island.homeYaw());
        row.set("home-pitch", (double) island.homePitch());
        row.set("settings", island.serializeSettings());
        row.set("guest-home", island.serializeGuestHome());
        row.set("guests", island.serializeGuests());
        row.set("upgrades", island.serializeUpgrades());
        row.set("reward-level", island.rewardLevel());
        row.set("perk-level", island.perkLevel());
        putLong(row, "unloaded-at", island.unloadedAt());

        write(island.id(), islandKey, row);
        write(island.profileId(), islandOfKey, island.id().toString());
        addToIndex(islandIndexKey, island.id().toString());
        return true;
    }

    @Override
    public boolean insertIsland(Island island) {
        return saveIsland(island);
    }

    // One server only (see the class comment), so a read-modify-write under one lock is as good as targeted SQL.
    // The version stays 0: nothing polls it on this store.
    private synchronized long updateIsland(UUID id, java.util.function.Consumer<Island> change) {
        Island island = getIsland(id);
        if (island == null) {
            return -1;
        }
        change.accept(island);
        return saveIsland(island) ? 0 : -1;
    }

    @Override
    public long updateIslandHome(UUID id, double x, double y, double z, float yaw, float pitch) {
        return updateIsland(id, island -> island.setHome(x, y, z, yaw, pitch));
    }

    @Override
    public long updateIslandGuestHome(UUID id, String serializedGuestHome) {
        return updateIsland(id, island -> island.loadGuestHome(serializedGuestHome));
    }

    @Override
    public long updateIslandLevel(UUID id, double level, int rewardLevel) {
        return updateIsland(id, island -> {
            island.setLevel(level);
            island.setRewardLevel(Math.max(island.rewardLevel(), rewardLevel));
        });
    }

    @Override
    public long updateIslandPerkLevel(UUID id, int perkLevel) {
        return updateIsland(id, island -> island.setPerkLevel(Math.max(island.perkLevel(), perkLevel)));
    }

    @Override
    public long updateIslandUnloadedAt(UUID id, long unloadedAt) {
        return updateIsland(id, island -> island.setUnloadedAt(unloadedAt));
    }

    @Override
    public synchronized long claimUnloadStamp(UUID id) {
        Island island = getIsland(id);
        if (island == null || island.unloadedAt() <= 0) {
            return 0;
        }
        long stamp = island.unloadedAt();
        island.setUnloadedAt(0);
        return saveIsland(island) ? stamp : 0;
    }

    @Override
    public long updateIslandUpgradeTier(UUID id, String upgradeKey, int tier, @Nullable Integer radius) {
        return updateIsland(id, island -> {
            island.setUpgradeTier(upgradeKey, tier);
            if (radius != null) {
                island.setRadius(radius);
            }
        });
    }

    @Override
    public long updateIslandSetting(UUID id, String settingKey, boolean enabled) {
        return updateIsland(id, island -> island.loadSettings(Island.withSetting(island.serializeSettings(),
                settingKey, enabled)));
    }

    @Override
    public long updateIslandGuest(UUID id, UUID player, Island.@Nullable Guest guest) {
        return updateIsland(id, island -> island.loadGuests(Island.withGuest(island.serializeGuests(), player, guest)));
    }

    @Override
    public boolean insertProfile(Profile profile) {
        return saveProfile(profile);
    }

    private synchronized boolean updateProfile(UUID id, java.util.function.Predicate<Profile> change) {
        Profile profile = getProfile(id);
        return profile != null && change.test(profile) && saveProfile(profile);
    }

    @Override
    public synchronized AddMemberResult addMember(UUID profileId, ProfileMember member, int maxMembers) {
        Profile profile = getProfile(profileId);
        if (profile == null) {
            return AddMemberResult.FAILED;
        }
        if (profile.isMember(member.uuid())) {
            return AddMemberResult.ALREADY;
        }
        if (profile.memberCount() >= maxMembers) {
            return AddMemberResult.FULL;
        }
        profile.putMember(member);
        return saveProfile(profile) ? AddMemberResult.ADDED : AddMemberResult.FAILED;
    }

    @Override
    public boolean removeMember(UUID profileId, UUID member) {
        return updateProfile(profileId, profile -> {
            profile.removeMember(member);
            return true;
        });
    }

    @Override
    public boolean setMemberRole(UUID profileId, UUID member, IslandRole role) {
        return updateProfile(profileId, profile -> {
            ProfileMember current = profile.member(member);
            if (current == null) {
                return false;
            }
            profile.putMember(new ProfileMember(member, current.name(), role, current.joinedAt()));
            return true;
        });
    }

    @Override
    public void renameMember(UUID member, String name) {
        for (UUID profileId : getProfileIdsByMember(member)) {
            updateProfile(profileId, profile -> {
                ProfileMember current = profile.member(member);
                if (current == null || name.equals(current.name())) {
                    return false;
                }
                profile.putMember(new ProfileMember(member, name, current.role(), current.joinedAt()));
                return true;
            });
        }
    }

    @Override
    public boolean transferOwner(UUID profileId, UUID newOwner, UUID oldOwner) {
        return updateProfile(profileId, profile -> {
            ProfileMember next = profile.member(newOwner);
            if (next == null || !oldOwner.equals(profile.owner())) {
                return false;
            }
            profile.putMember(new ProfileMember(newOwner, next.name(), IslandRole.OWNER, next.joinedAt()));
            ProfileMember previous = profile.member(oldOwner);
            if (previous != null) {
                profile.putMember(new ProfileMember(oldOwner, previous.name(), IslandRole.CO_OWNER, previous.joinedAt()));
            }
            profile.setOwner(newOwner);
            return true;
        });
    }

    @Override
    public long updateProfileRewardLevel(UUID id, int rewardLevel) {
        return updateProfile(id, profile -> {
            profile.setRewardLevel(Math.max(profile.rewardLevel(), rewardLevel));
            return true;
        }) ? 0 : -1;
    }

    @Override
    public boolean deleteIsland(UUID id) {
        Island island = getIsland(id);
        if (island != null) {
            write(island.profileId(), islandOfKey, "");
        }
        write(id, islandKey, Configs.empty());
        write(id, pendingKey, Configs.empty());
        removeFromIndex(islandIndexKey, id.toString());
        removeFromIndex(pendingIndexKey, id.toString());
        return true;
    }

    @Override
    public @Nullable Profile findProfile(UUID id) {
        Profile found = getProfile(id);
        EcoPlayerValues values = found != null ? null
                : EcoPlayerValues.of(Bukkit.getPluginManager().getPlugin("eco"));
        if (values == null) {
            return found;
        }
        try {
            if (present((Config) values.read(id, List.of(profileKey)).get(profileKey))) {
                throw new StorageException("Profile " + id + " is stored but could not be loaded", null);
            }
            return null;
        } catch (ReflectiveOperationException e) {
            throw new StorageException("Could not load profile " + id, e);
        }
    }

    @Override
    public @Nullable Profile getProfile(UUID id) {
        Config row = read(id, profileKey);
        if (!present(row)) {
            return null;
        }
        String owner = row.getStringOrNull("owner");
        if (owner == null) {
            plugin.getLogger().severe("Profile " + id + " is stored without an owner: skipping it.");
            return null;
        }
        Profile profile = new Profile(id, uuid(owner), orEmpty(row.getStringOrNull("name")),
                Gamemode.fromString(row.getStringOrNull("gamemode"), Gamemode.SOLO), getLong(row, "created-at"));
        profile.setRewardLevel(row.getInt("reward-level"));
        for (String entry : orEmpty(row.getStringsOrNull("members"))) {
            ProfileMember member = readMember(entry);
            if (member == null) {
                plugin.getLogger().warning("Ignoring malformed roster entry on profile " + id + ": " + entry);
                continue;
            }
            profile.putMember(member);
        }
        String islandId = read(id, islandOfKey);
        if (islandId != null && !islandId.isBlank()) {
            profile.setIslandId(uuid(islandId));
        }
        return profile;
    }

    @Override
    public List<Profile> getProfilesByOwner(UUID owner) {
        List<Profile> out = new ArrayList<>();
        for (String id : orEmpty(read(derived("rsb-player", owner.toString()), ownedKey))) {
            Profile profile = getProfile(uuid(id));
            if (profile != null) {
                out.add(profile);
            }
        }
        out.sort(java.util.Comparator.comparingLong(Profile::createdAt));
        return out;
    }

    @Override
    public List<UUID> getProfileIdsByMember(UUID uuid) {
        List<UUID> out = new ArrayList<>();
        for (String id : orEmpty(read(derived("rsb-player", uuid.toString()), memberOfKey))) {
            out.add(uuid(id));
        }
        return out;
    }

    /**
     * Save a profile and reconcile the lookups that point at it. The roster is replaced wholesale, so the
     * previous row is read first to drop removed members' {@code member_profiles} entries.
     */
    public boolean saveProfile(Profile profile) {
        List<String> previousMembers = orEmpty(read(profile.id(), profileKey).getStringsOrNull("members"));

        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("owner", profile.owner().toString());
        row.set("name", profile.name());
        row.set("gamemode", profile.gamemode().name());
        putLong(row, "created-at", profile.createdAt());
        row.set("reward-level", profile.rewardLevel());

        List<String> members = new ArrayList<>();
        for (ProfileMember member : profile.members()) {
            members.add(writeMember(member));
        }
        row.set("members", members);
        write(profile.id(), profileKey, row);

        addToIndex(ownedKey, derived("rsb-player", profile.owner().toString()), profile.id().toString());
        for (String entry : previousMembers) {
            ProfileMember was = readMember(entry);
            if (was != null && !profile.isMember(was.uuid())) {
                removeFromIndex(memberOfKey, derived("rsb-player", was.uuid().toString()), profile.id().toString());
            }
        }
        for (ProfileMember member : profile.members()) {
            addToIndex(memberOfKey, derived("rsb-player", member.uuid().toString()), profile.id().toString());
        }
        return true;
    }

    @Override
    public boolean deleteProfile(UUID id) {
        Profile profile = getProfile(id);
        if (profile != null) {
            for (ProfileMember member : profile.members()) {
                removeFromIndex(memberOfKey, derived("rsb-player", member.uuid().toString()), id.toString());
                deleteProfileData(id, member.uuid());
            }
            removeFromIndex(ownedKey, derived("rsb-player", profile.owner().toString()), id.toString());
        }
        changeIndex(kickVoteKey, rows -> rows.removeIf(row -> row.startsWith(id + ";")));
        write(id, coopHistoryKey, List.of());
        write(id, profileKey, Configs.empty());
        write(id, islandOfKey, "");
        return true;
    }

    // parse one roster entry, or null if malformed; callers report
    static @Nullable ProfileMember readMember(String entry) {
        // uuid;name;role;joinedAt (a name is [A-Za-z0-9_] so it never contains the separator)
        String[] parts = entry.split(";", -1);
        if (parts.length != 4) {
            return null;
        }
        IslandRole role;
        try {
            role = IslandRole.valueOf(parts[2]);
        } catch (IllegalArgumentException unknown) {
            role = IslandRole.MEMBER;
        }
        return new ProfileMember(uuid(parts[0]), parts[1], role, parseLong(parts[3]));
    }

    static String writeMember(ProfileMember member) {
        return member.uuid() + ";" + orEmpty(member.name()) + ";" + member.role().name() + ";" + member.joinedAt();
    }

    @Override
    public @Nullable UUID getActiveProfile(UUID player) {
        String id = read(derived("rsb-player", player.toString()), activeProfileKey);
        return id == null || id.isBlank() ? null : uuid(id);
    }

    @Override
    public void setActiveProfile(UUID player, UUID profileId) {
        write(derived("rsb-player", player.toString()), activeProfileKey,
                profileId == null ? "" : profileId.toString());
    }

    @Override
    public @Nullable TakeOver findTakeOver(UUID player) {
        Config row = readStrictly(player, takeOverKey);
        return present(row) ? TakeOver.read(player, UUID.fromString(row.getString("profile")), row.getString("server"),
                row.getString("moved"), row.getString("plugins"), row.getBool("done")) : null;
    }

    @Override
    public TakeOver addTakeOver(TakeOver takeOver) {
        TakeOver known = findTakeOver(takeOver.player());
        if (known != null) {
            return known;
        }
        storeTakeOver(takeOver);
        return takeOver;
    }

    @Override
    public void updateTakeOver(TakeOver takeOver) {
        storeTakeOver(takeOver);
    }

    @Override
    public @Nullable EcoMove findEcoMove(UUID player) {
        Config row = readStrictly(player, ecoMoveKey);
        return present(row) ? EcoMove.read(player, UUID.fromString(row.getString("profile")), row.getString("server"),
                "", row.getString("steps"), Long.parseLong(row.getString("at"))) : null;
    }

    @Override
    public boolean saveEcoMove(EcoMove move, @Nullable EcoMove was) {   // one server only: nobody else changes it
        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("profile", move.profile().toString());
        row.set("server", move.server());
        row.set("steps", move.stepsText());
        row.set("at", String.valueOf(move.at()));
        writeSafely(move.player(), ecoMoveKey, row);
        if (!move.equals(findEcoMove(move.player()))) {
            throw new StorageException("The eco data on its way for " + move.player() + " did not read back as it was"
                    + " written", null);
        }
        return true;
    }

    @Override
    public boolean deleteEcoMove(EcoMove was) {
        UUID player = was.player();
        writeSafely(player, ecoMoveKey, Configs.empty());
        if (findEcoMove(player) != null) {
            throw new StorageException("The eco data on its way for " + player + " could not be deleted", null);
        }
        return true;
    }

    // asks the database: a failed read through the profile would look like a player there is nothing for
    private Config readStrictly(UUID player, PersistentDataKey<Config> key) {
        try {
            return (Config) values().read(derived("rsb-player", player.toString()), List.of(key)).get(key);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new StorageException("Could not load " + key.getKey() + " of " + player, e);
        }
    }

    // returns once it is in the database, unless eco gave up on it
    private void writeSafely(UUID player, PersistentDataKey<Config> key, Config row) {
        UUID id = derived("rsb-player", player.toString());
        write(id, key, row);
        try {
            if (!values().settle(id, Duration.ofSeconds(10))) {
                throw new StorageException("eco did not write it in time", null);
            }
        } catch (ReflectiveOperationException e) {
            throw new StorageException("Could not store " + key.getKey() + " of " + player, e);
        }
    }

    private void storeTakeOver(TakeOver takeOver) {
        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("profile", takeOver.profile().toString());
        row.set("server", takeOver.server());
        row.set("moved", takeOver.movedText());
        row.set("plugins", takeOver.pluginsText());
        row.set("done", takeOver.done());
        writeSafely(takeOver.player(), takeOverKey, row);
        if (!takeOver.equals(findTakeOver(takeOver.player()))) {
            throw new StorageException("What the first profile of " + takeOver.player() + " takes over did not read"
                    + " back as it was written", null);
        }
    }

    // only there on an eco that EcoTakeOver works with too
    private EcoPlayerValues values() {
        EcoPlayerValues values = EcoPlayerValues.of(Bukkit.getPluginManager().getPlugin("eco"));
        if (values == null) {
            throw new StorageException("This eco can't be asked what is stored", null);
        }
        return values;
    }

    @Override
    public @Nullable ProfileData getProfileData(UUID profileId, UUID playerUuid) {
        Config row = read(profileDataUuid(profileId, playerUuid), profileDataKey);
        if (!present(row)) {
            return null;
        }
        return new ProfileData(decode(row.getStringOrNull("inventory")), decode(row.getStringOrNull("ender-chest")),
                row.getInt("exp-level"), (float) row.getDouble("exp-progress"), row.getDouble("health"),
                row.getInt("food"), (float) row.getDouble("saturation"),
                ProfileNotes.decode(noteText(row)));
    }

    private static @Nullable String noteText(Config row) {
        byte[] notes = decode(row.getStringOrNull("notes"));
        return notes == null ? null : new String(notes, StandardCharsets.UTF_8);
    }

    @Override
    public boolean saveProfileData(UUID profileId, UUID playerUuid, ProfileData data) {
        Config row = Configs.empty();
        row.set("v", SCHEMA);
        // Inventories are Paper's item bytes; base64 keeps them intact through a text-backed handler.
        row.set("inventory", encode(data.inventory()));
        row.set("ender-chest", encode(data.enderChest()));
        row.set("exp-level", data.expLevel());
        row.set("exp-progress", (double) data.expProgress());
        row.set("health", data.health());
        row.set("food", data.food());
        row.set("saturation", (double) data.saturation());
        // base64 as well: the text has tabs and line ends in it
        String notes = ProfileNotes.encode(data.notes());
        if (notes == null) {
            Config stored = read(profileDataUuid(profileId, playerUuid), profileDataKey);
            row.set("notes", present(stored) ? stored.getStringOrNull("notes") : null);
        } else {
            row.set("notes", encode(notes.getBytes(StandardCharsets.UTF_8)));
        }
        UUID id = profileDataUuid(profileId, playerUuid);
        putLong(row, "saved", given.compute(id, (key, before) -> nextStamp(before)));
        write(id, profileDataKey, row);
        return true;
    }

    // Later for every save, also after a restart.
    private static long nextStamp(@Nullable Long before) {
        return Math.max(System.currentTimeMillis(), before == null ? 0 : before + 1);
    }

    /** Asks eco until the row given last is in the database. An eco that can't be asked is taken at its word. */
    @Override
    public CompletableFuture<Boolean> profileDataLanded(UUID profileId, UUID playerUuid) {
        UUID id = profileDataUuid(profileId, playerUuid);
        Long stamp = given.get(id);
        EcoPlayerValues values = stamp == null ? null
                : EcoPlayerValues.of(Bukkit.getPluginManager().getPlugin("eco"));
        if (values == null) {
            return CompletableFuture.completedFuture(true);
        }
        CompletableFuture<Boolean> landed = new CompletableFuture<>();
        // its own thread: the storage thread has other players to save while eco takes its time
        Thread.ofVirtual().name("RoyalSkyblock-eco-save").start(() -> {
            try {
                boolean stored = landed(values, id, profileDataKey, stamp, LAND_WAIT, plugin.getLogger());
                if (stored) {
                    given.remove(id, stamp);
                }
                landed.complete(stored);
            } finally {
                landed.complete(false);
            }
        });
        return landed;
    }

    static boolean landed(EcoPlayerValues values, UUID id, PersistentDataKey<Config> key, long stamp, Duration max,
                          Logger logger) {
        String problem = "it is still on its way";
        try {
            if (values.settle(id, max)) {
                if (stampOf(storedRow(values, id, key)) >= stamp) {
                    return true;
                }
                problem = "the database has an older one";
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            problem = String.valueOf(e.getMessage());
        }
        logger.warning("Could not confirm that eco stored the profile data " + id + ": " + problem);
        return false;
    }

    private static @Nullable Config storedRow(EcoPlayerValues values, UUID id, PersistentDataKey<Config> key)
            throws ReflectiveOperationException {
        return (Config) values.read(id, List.of(key)).get(key);
    }

    private static long stampOf(@Nullable Config row) {
        return row == null ? 0 : getLong(row, "saved");
    }

    @Override
    public @Nullable Map<String, String> getStoredNotes(UUID profileId, UUID playerUuid) {
        UUID id = profileDataUuid(profileId, playerUuid);
        try {
            EcoPlayerValues values = values();
            if (!values.settle(id, SAVE_WAIT)) {
                throw new StorageException("eco has not written the profile data " + id + " yet", null);
            }
            Config row = storedRow(values, id, profileDataKey);
            Long stamp = given.get(id);
            if (stamp != null && stampOf(row) < stamp) {
                throw new StorageException("eco could not write the profile data " + id, null);
            }
            return present(row) ? ProfileNotes.decode(noteText(row)) : null;
        } catch (ReflectiveOperationException e) {
            throw new StorageException("Could not load the profile data " + id, e);
        }
    }

    @Override
    public void deleteProfileData(UUID profileId, UUID playerUuid) {
        UUID id = profileDataUuid(profileId, playerUuid);
        given.remove(id);
        write(id, profileDataKey, Configs.empty());
    }

    @Override
    public int getPaidLevel(UUID player) {
        String stored = orEmpty(read(derived("rsb-player", player.toString()), paidLevelKey));
        try {
            return stored.isEmpty() ? 0 : Integer.parseInt(stored);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public void raisePaidLevel(UUID player, int level) {
        if (level > getPaidLevel(player)) {
            write(derived("rsb-player", player.toString()), paidLevelKey, Integer.toString(level));
        }
    }

    @Override
    public long getLastIslandReset(UUID player) {
        String stored = orEmpty(read(derived("rsb-player", player.toString()), lastResetKey));
        try {
            return stored.isEmpty() ? 0L : Long.parseLong(stored);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    @Override
    public void setLastIslandReset(UUID player, long atMillis) {
        write(derived("rsb-player", player.toString()), lastResetKey, Long.toString(atMillis));
    }

    @Override
    public boolean addCoopPayout(UUID player, UUID fromProfile) {
        addToIndex(payoutKey, derived("rsb-player", player.toString()), fromProfile.toString());
        return true;
    }

    @Override
    public List<UUID> getCoopPayouts(UUID player) {
        List<UUID> out = new ArrayList<>();
        for (String id : orEmpty(read(derived("rsb-player", player.toString()), payoutKey))) {
            out.add(uuid(id));
        }
        return out;
    }

    @Override
    public void removeCoopPayout(UUID player, UUID fromProfile) {
        removeFromIndex(payoutKey, derived("rsb-player", player.toString()), fromProfile.toString());
    }

    // One list each on the server profile: a handful of entries, and eco storage is for one server.

    @Override
    public boolean addForfeit(CoopForfeit f) {
        changeIndex(forfeitKey, rows -> {
            rows.removeIf(row -> isForfeit(row, f.profileId(), f.member()));
            rows.add(writeForfeit(f));
        });
        return true;
    }

    // profile;member;name;removedAt;expiresAt;claimedBy (a name is [A-Za-z0-9_])
    static String writeForfeit(CoopForfeit f) {
        return String.join(";", f.profileId().toString(), f.member().toString(), f.name(),
                Long.toString(f.removedAt()), Long.toString(f.expiresAt()),
                f.claimedBy() != null ? f.claimedBy().toString() : "");
    }

    static @Nullable CoopForfeit readForfeit(String row) {
        String[] parts = row.split(";", -1);
        try {
            return parts.length != 6 ? null : new CoopForfeit(UUID.fromString(parts[0]), UUID.fromString(parts[1]),
                    parts[2], Long.parseLong(parts[3]), Long.parseLong(parts[4]),
                    parts[5].isEmpty() ? null : UUID.fromString(parts[5]));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static boolean isForfeit(String row, UUID profileId, UUID member) {
        return row.startsWith(profileId + ";" + member + ";");
    }

    private List<CoopForfeit> forfeits(Predicate<CoopForfeit> wanted) {
        return readIndex(forfeitKey).stream().map(EcoStorage::readForfeit)
                .filter(f -> f != null && wanted.test(f)).toList();
    }

    @Override
    public List<CoopForfeit> getForfeits(UUID profileId) {
        return forfeits(f -> f.profileId().equals(profileId));
    }

    @Override
    public List<CoopForfeit> getExpiredForfeits(long now) {
        return forfeits(f -> f.expiresAt() <= now);
    }

    @Override
    public boolean claimForfeit(UUID profileId, UUID member, UUID claimer, @Nullable UUID gone) {
        synchronized (indexLock) {
            for (CoopForfeit f : getForfeits(profileId)) {
                if (f.member().equals(member) && (f.claimedBy() == null
                        || f.claimedBy().equals(claimer) || f.claimedBy().equals(gone))) {
                    return addForfeit(new CoopForfeit(profileId, member, f.name(), f.removedAt(), f.expiresAt(), claimer));
                }
            }
            return false;
        }
    }

    @Override
    public boolean removeForfeit(UUID profileId, UUID member) {
        return changeIndex(forfeitKey, rows -> rows.removeIf(row -> isForfeit(row, profileId, member)));
    }

    // profile;target;voter;votedAt
    @Override
    public boolean addKickVote(UUID profileId, UUID target, UUID voter, long at) {
        String vote = profileId + ";" + target + ";" + voter + ";";
        changeIndex(kickVoteKey, rows -> {
            rows.removeIf(row -> row.startsWith(vote));
            rows.add(vote + at);
        });
        return true;
    }

    @Override
    public Set<UUID> getKickVotes(UUID profileId, UUID target, long since) {
        Set<UUID> out = new HashSet<>();
        for (String row : readIndex(kickVoteKey)) {
            String[] parts = row.split(";", -1);
            if (parts.length == 4 && parts[0].equals(profileId.toString()) && parts[1].equals(target.toString())
                    && parseLong(parts[3]) >= since) {
                out.add(uuid(parts[2]));
            }
        }
        return out;
    }

    @Override
    public void clearKickVotes(UUID profileId, UUID member) {
        changeIndex(kickVoteKey, rows -> rows.removeIf(row -> row.startsWith(profileId + ";")
                && row.contains(";" + member + ";")));
    }

    @Override
    public void addCoopEvent(UUID profileId, CoopEvent event) {
        synchronized (indexLock) {
            List<String> rows = new ArrayList<>(orEmpty(read(profileId, coopHistoryKey)));
            rows.addFirst(writeCoopEvent(event));
            write(profileId, coopHistoryKey, new ArrayList<>(rows.subList(0, Math.min(rows.size(), MAX_COOP_EVENTS))));
        }
    }

    @Override
    public List<CoopEvent> getCoopHistory(UUID profileId, int limit) {
        return orEmpty(read(profileId, coopHistoryKey)).stream().map(EcoStorage::readCoopEvent)
                .filter(java.util.Objects::nonNull).limit(limit).toList();
    }

    // type;player;playerName;actor;actorName;at
    static String writeCoopEvent(CoopEvent e) {
        return String.join(";", e.type().name(), e.player().toString(), e.playerName(),
                e.actor() == null ? "" : e.actor().toString(), e.actorName() == null ? "" : e.actorName(),
                Long.toString(e.at()));
    }

    static @Nullable CoopEvent readCoopEvent(String row) {
        String[] parts = row.split(";", -1);
        try {
            CoopEvent.Type type = CoopEvent.Type.byName(parts[0]);
            return type == null || parts.length != 6 ? null : new CoopEvent(type, UUID.fromString(parts[1]), parts[2],
                    parts[3].isEmpty() ? null : UUID.fromString(parts[3]), parts[4].isEmpty() ? null : parts[4],
                    Long.parseLong(parts[5]));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    // whether the change altered the list
    private boolean changeIndex(PersistentDataKey<List<String>> key, Consumer<List<String>> change) {
        synchronized (indexLock) {
            List<String> before = readIndex(key);
            List<String> updated = new ArrayList<>(before);
            change.accept(updated);
            if (updated.equals(before)) {
                return false;
            }
            writeIndex(key, updated);
            return true;
        }
    }

    static UUID profileDataUuid(UUID profileId, UUID playerUuid) {
        return derived("rsb-data", profileId + ":" + playerUuid);
    }

    /** Every pending upgrade; the SQLite import checks its copy with it. */
    public List<PendingUpgrade> getAllPending() {
        List<PendingUpgrade> out = new ArrayList<>();
        for (String id : readIndex(pendingIndexKey)) {
            UUID islandId = uuid(id);
            out.addAll(readPending(islandId));
        }
        return out;
    }

    private List<PendingUpgrade> readPending(UUID islandId) {
        List<PendingUpgrade> out = new ArrayList<>();
        for (String entry : orEmpty(read(islandId, pendingKey).getStringsOrNull("entries"))) {
            // upgradeKey;targetTier;completeAt (upgrade keys are config ids, so no separator in them)
            String[] parts = entry.split(";", -1);
            if (parts.length != 3) {
                plugin.getLogger().warning("Ignoring malformed pending upgrade on " + islandId + ": " + entry);
                continue;
            }
            out.add(new PendingUpgrade(islandId, parts[0], (int) parseLong(parts[1]), parseLong(parts[2])));
        }
        return out;
    }

    /** Writes a pending upgrade as is; the SQLite import uses it. */
    public synchronized boolean savePending(PendingUpgrade p) {
        List<PendingUpgrade> current = readPending(p.islandId());
        current.removeIf(existing -> existing.upgradeKey().equals(p.upgradeKey()));
        current.add(p);
        writePending(p.islandId(), current);
        return true;
    }

    @Override
    public synchronized ReserveResult reservePending(PendingUpgrade p, int expectedTier) {
        Island island = getIsland(p.islandId());
        if (island == null) {
            return ReserveResult.FAILED;
        }
        if (island.upgradeTier(p.upgradeKey()) != expectedTier) {
            return ReserveResult.TIER_CHANGED;
        }
        List<PendingUpgrade> current = readPending(p.islandId());
        if (current.stream().anyMatch(existing -> existing.upgradeKey().equals(p.upgradeKey()))) {
            return ReserveResult.IN_PROGRESS;
        }
        current.add(p);
        writePending(p.islandId(), current);
        return ReserveResult.RESERVED;
    }

    @Override
    public List<PendingUpgrade> getPending(UUID islandId) {
        return readPending(islandId);
    }

    @Override
    public List<PendingUpgrade> duePending(long now, Collection<UUID> islandIds) {
        List<PendingUpgrade> out = new ArrayList<>();
        for (UUID islandId : islandIds) {
            for (PendingUpgrade p : readPending(islandId)) {
                if (p.isDone(now)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    @Override
    public synchronized int deletePending(UUID islandId, String upgradeKey) {
        List<PendingUpgrade> current = readPending(islandId);
        if (current.removeIf(existing -> existing.upgradeKey().equals(upgradeKey))) {
            writePending(islandId, current);
            return 1;
        }
        return 0;
    }

    @Override
    public synchronized boolean completePending(PendingUpgrade p, @Nullable Integer radius) {
        List<PendingUpgrade> current = readPending(p.islandId());
        if (!current.removeIf(existing -> existing.upgradeKey().equals(p.upgradeKey())
                && existing.targetTier() == p.targetTier())) {
            return false;
        }
        writePending(p.islandId(), current);
        Island island = getIsland(p.islandId());
        if (island != null && island.upgradeTier(p.upgradeKey()) < p.targetTier()) {
            updateIslandUpgradeTier(p.islandId(), p.upgradeKey(), p.targetTier(), radius);
        }
        return true;
    }

    private void writePending(UUID islandId, List<PendingUpgrade> pending) {
        Config row = Configs.empty();
        row.set("v", SCHEMA);
        List<String> entries = new ArrayList<>();
        for (PendingUpgrade p : pending) {
            entries.add(p.upgradeKey() + ";" + p.targetTier() + ";" + p.completeAt());
        }
        row.set("entries", entries);
        write(islandId, pendingKey, row);
        // the index only carries islands with something cooking, so getAllPending stays proportional to
        // running timers
        if (entries.isEmpty()) {
            removeFromIndex(pendingIndexKey, islandId.toString());
        } else {
            addToIndex(pendingIndexKey, islandId.toString());
        }
    }

    @Override
    public @Nullable BankAccount getBankAccount(String accountId) {
        Config row = read(bankUuid(accountId), bankKey);
        if (!present(row)) {
            return null;
        }
        return new BankAccount(accountId, row.getDouble("balance"), row.getInt("level"),
                getLong(row, "last-interest"),
                row.has("interest-floor") ? row.getDouble("interest-floor") : -1.0);
    }

    /**
     * Write the balance and append the ledger entry. eco has no transactions, so these are two writes;
     * the balance goes first, so a crash between them loses a ledger line, never the balance.
     */
    // one server only, so a read-mutate-write under one lock is enough
    @Override
    public synchronized BankOutcome bankTransaction(String accountId, int startingLevel, BankMutation work) {
        return bankTransaction(accountId, startingLevel, null, work);
    }

    @Override
    public synchronized BankOutcome bankTransactionOnce(String accountId, int startingLevel, String reference,
                                                        BankMutation work) {
        UUID id = bankUuid(accountId);
        EcoPlayerValues values;
        try {
            values = values();
            values.read(id, List.of(bankKey));   // a failed read would look like an empty account below
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLogger().warning("Bank account " + accountId + " can't be read: " + e.getMessage());
            return BankOutcome.failure();
        }
        BankOutcome outcome = bankTransaction(accountId, startingLevel, reference, work);
        if (outcome.failed() || outcome.refusal() != null) {
            return outcome;
        }
        try {
            // whoever asked forgets the money now, so it may not be only in eco's memory
            if (values.settle(id, Duration.ofSeconds(2))
                    && values.read(id, List.of(bankKey)).get(bankKey) instanceof Config stored
                    && paidBefore(orEmpty(stored.getStringsOrNull("references")), reference) != null) {
                return outcome;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // unknown, as below
        }
        return BankOutcome.unknown();
    }

    // each entry is amount;reference
    private static @Nullable Double paidBefore(List<String> references, String reference) {
        for (String known : references) {
            int end = known.indexOf(';');
            if (known.substring(end + 1).equals(reference)) {
                return parseDouble(known.substring(0, end));
            }
        }
        return null;
    }

    private BankOutcome bankTransaction(String accountId, int startingLevel, @Nullable String reference,
                                        BankMutation work) {
        BankAccount stored = getBankAccount(accountId);
        List<String> references = new ArrayList<>(
                orEmpty(read(bankUuid(accountId), bankKey).getStringsOrNull("references")));
        Double before = reference == null ? null : paidBefore(references, reference);
        if (before != null) {
            return BankOutcome.repeated(stored, before);
        }
        BankOutcome outcome = work.apply(stored != null ? stored : new BankAccount(accountId, 0.0, startingLevel, 0L));
        if (!outcome.written()) {
            return outcome;
        }
        BankAccount updated = outcome.account();
        if (reference != null) {
            references.add(outcome.amount() + ";" + reference);
        }
        return saveBankAccountWithTxn(updated, references, outcome.type(), outcome.amount(), updated.balance(),
                outcome.note())
                ? outcome : BankOutcome.failure();
    }

    // references are in the account's own row, so they are never stored without the money or the other way round
    private boolean saveBankAccountWithTxn(BankAccount account, List<String> references, String type, double amount,
                                          double balanceAfter, String note) {
        UUID id = bankUuid(account.id());

        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("balance", account.balance());
        row.set("level", account.level());
        putLong(row, "last-interest", account.lastInterest());
        row.set("interest-floor", account.interestFloor());
        if (!references.isEmpty()) {
            row.set("references", references);
        }
        write(id, bankKey, row);

        List<String> ledger = new ArrayList<>();
        ledger.add(writeTxn(new BankTxn(type, amount, balanceAfter,
                java.time.Instant.now().getEpochSecond(), note == null ? "" : note)));
        ledger.addAll(orEmpty(read(id, bankTxnsKey)));
        if (ledger.size() > MAX_TXNS) {
            ledger = new ArrayList<>(ledger.subList(0, MAX_TXNS));
        }
        write(id, bankTxnsKey, ledger);
        return true;
    }

    // For SqliteMigration only: writes the account and its existing ledger (newest first) without
    // appending a transaction, so the migrated history is kept.
    void importBankAccount(BankAccount account, Map<String, Double> references, List<BankTxn> newestFirst) {
        UUID id = bankUuid(account.id());

        Config row = Configs.empty();
        row.set("v", SCHEMA);
        row.set("balance", account.balance());
        row.set("level", account.level());
        putLong(row, "last-interest", account.lastInterest());
        row.set("interest-floor", account.interestFloor());
        if (!references.isEmpty()) {
            row.set("references", references.entrySet().stream().map(e -> e.getValue() + ";" + e.getKey()).toList());
        }
        write(id, bankKey, row);

        List<String> ledger = new ArrayList<>();
        for (BankTxn txn : newestFirst) {
            if (ledger.size() >= MAX_TXNS) {
                break;
            }
            ledger.add(writeTxn(txn));
        }
        write(id, bankTxnsKey, ledger);
    }

    /** The newest {@code limit} entries; the list is already newest-first and capped at {@link #MAX_TXNS}. */
    @Override
    public List<BankTxn> getBankTransactions(String accountId, int limit) {
        List<String> ledger = orEmpty(read(bankUuid(accountId), bankTxnsKey));
        List<BankTxn> out = new ArrayList<>();
        for (String entry : ledger) {
            if (out.size() >= Math.max(1, limit)) {
                break;
            }
            BankTxn txn = readTxn(entry);
            if (txn == null) {
                plugin.getLogger().warning("Ignoring malformed ledger entry on " + accountId + ": " + entry);
                continue;
            }
            out.add(txn);
        }
        return out;
    }

    static String writeTxn(BankTxn txn) {
        // The note is player text, so it is base64'd rather than trusted not to contain the separator.
        return txn.type() + ";" + txn.amount() + ";" + txn.balanceAfter() + ";" + txn.timestamp()
                + ";" + encode(txn.note().getBytes(StandardCharsets.UTF_8));
    }

    static @Nullable BankTxn readTxn(String entry) {
        String[] parts = entry.split(";", -1);
        if (parts.length != 5) {
            return null;
        }
        byte[] note = decode(parts[4]);
        return new BankTxn(parts[0], parseDouble(parts[1]), parseDouble(parts[2]), parseLong(parts[3]),
                note == null ? "" : new String(note, StandardCharsets.UTF_8));
    }

    static UUID bankUuid(String accountId) {
        return derived("rsb-bank", accountId);
    }

    private <T> T read(UUID uuid, PersistentDataKey<T> key) {
        return PlayerProfile.load(uuid).read(key);
    }

    private <T> void write(UUID uuid, PersistentDataKey<T> key, T value) {
        PlayerProfile.load(uuid).write(key, value);
    }

    private List<String> readIndex(PersistentDataKey<List<String>> key) {
        return orEmpty(ServerProfile.load().read(key));
    }

    private void writeIndex(PersistentDataKey<List<String>> key, List<String> value) {
        ServerProfile.load().write(key, value);
    }

    private void addToIndex(PersistentDataKey<List<String>> key, String value) {
        synchronized (indexLock) {
            List<String> current = readIndex(key);
            if (current.contains(value)) {
                return;
            }
            List<String> updated = new ArrayList<>(current);
            updated.add(value);
            writeIndex(key, updated);
        }
    }

    private void removeFromIndex(PersistentDataKey<List<String>> key, String value) {
        synchronized (indexLock) {
            List<String> updated = new ArrayList<>(readIndex(key));
            if (updated.remove(value)) {
                writeIndex(key, updated);
            }
        }
    }

    private void addToIndex(PersistentDataKey<List<String>> key, UUID owner, String value) {
        synchronized (indexLock) {
            // a LinkedHashSet: these lists are rewritten on every profile save, so a duplicate would be permanent
            LinkedHashSet<String> updated = new LinkedHashSet<>(orEmpty(read(owner, key)));
            if (updated.add(value)) {
                write(owner, key, new ArrayList<>(updated));
            }
        }
    }

    private void removeFromIndex(PersistentDataKey<List<String>> key, UUID owner, String value) {
        synchronized (indexLock) {
            List<String> updated = new ArrayList<>(orEmpty(read(owner, key)));
            if (updated.remove(value)) {
                write(owner, key, updated);
            }
        }
    }

    // Name-based (version 3), so the same key maps to the same UUID on every node and restart and can't
    // collide with random (version 4) ids. Prefixes follow EcoProfileBridge's convention.
    static UUID derived(String prefix, String key) {
        return UUID.nameUUIDFromBytes((prefix + ":" + key).getBytes(StandardCharsets.UTF_8));
    }

    // whether a config holds a row rather than the empty default of an absent key
    private static boolean present(Config config) {
        return config != null && config.getInt("v") > 0;
    }

    // Longs go in as strings: eco's Config has no long accessor, and getInt would truncate a timestamp.
    private static void putLong(Config config, String path, long value) {
        config.set(path, Long.toString(value));
    }

    private static long getLong(Config config, String path) {
        return parseLong(config.getStringOrNull(path));
    }

    private static long parseLong(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException malformed) {
            return 0L;
        }
    }

    private static double parseDouble(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return 0d;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException malformed) {
            return 0d;
        }
    }

    private static String encode(byte @Nullable [] bytes) {
        return bytes == null ? "" : Base64.getEncoder().encodeToString(bytes);
    }

    private static byte @Nullable [] decode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(raw);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static UUID uuid(String raw) {
        return UUID.fromString(raw.trim());
    }

    private static String orEmpty(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static <T> List<T> orEmpty(@Nullable List<T> value) {
        return value == null ? List.of() : value;
    }
}
