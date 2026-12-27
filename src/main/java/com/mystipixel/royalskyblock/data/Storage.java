package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.bank.BankTxn;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.profile.CoopEvent;
import com.mystipixel.royalskyblock.profile.CoopForfeit;
import com.mystipixel.royalskyblock.profile.CoopInvite;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileData;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.takeover.EcoMove;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import com.mystipixel.royalskyblock.upgrade.PendingUpgrade;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Everything RoyalSkyblock persists. Implemented by {@link SqlStorage} (SQLite/MySQL) and
 * {@link EcoStorage} (eco's data layer). {@link #getAllIslands()} is the one full scan, which a
 * key-value store has to answer with its own index.
 */
public interface Storage {

    /** Open the store. Returns false if it could not be initialised, which disables the plugin. */
    boolean connect();

    /** Release resources. Called on disable. */
    void close();

    /**
     * The island, or {@code null} if there is no such island.
     *
     * @throws StorageException if the store could not answer. Never {@code null} for that: callers
     *         treat {@code null} as "gone" and delete things accordingly.
     */
    @Nullable Island getIsland(UUID id);

    /** As {@link #getIsland}: {@code null} only when the profile has no island. */
    @Nullable Island getIslandByProfile(UUID profileId);

    /** Every island. A full scan: used by the level leaderboard and to warm the island cache at boot. */
    List<Island> getAllIslands();

    /** Writes a new island. Never overwrites an existing row. */
    boolean insertIsland(Island island);

    /*
     * Targeted island writes. Each changes only its own columns, so servers sharing a database don't undo
     * each other's changes, and returns the row's new version, or -1 when nothing was written.
     */

    long updateIslandHome(UUID id, double x, double y, double z, float yaw, float pitch);

    long updateIslandGuestHome(UUID id, String serializedGuestHome);

    /** The reward marker only ever goes up. */
    long updateIslandLevel(UUID id, double level, int rewardLevel);

    /** Only ever goes up. */
    long updateIslandPerkLevel(UUID id, int perkLevel);

    long updateIslandUnloadedAt(UUID id, long unloadedAt);

    /**
     * Clears the island's unload stamp and returns what it was (0 when it was already clear), so exactly one
     * load pays the offline catch-up for that downtime.
     */
    long claimUnloadStamp(UUID id);

    /** Sets one upgrade tier, keeping the others, and the radius too when it is not null. */
    long updateIslandUpgradeTier(UUID id, String upgradeKey, int tier, @Nullable Integer radius);

    /** Sets one setting, keeping the others. */
    long updateIslandSetting(UUID id, String settingKey, boolean enabled);

    /** Bans or trusts one player on the island, keeping the others; null removes them. */
    long updateIslandGuest(UUID id, UUID player, Island.@Nullable Guest guest);

    boolean deleteIsland(UUID id);

    @Nullable Profile getProfile(UUID id);

    /**
     * As {@link #getProfile}, but throws {@link StorageException} when the store can't answer, for the join
     * paths where "no such profile" would move the player off their coop or make them a new profile.
     */
    default @Nullable Profile findProfile(UUID id) {
        return getProfile(id);
    }

    /** Empty only when the player owns none. Throws {@link StorageException} when the store can't answer. */
    List<Profile> getProfilesByOwner(UUID owner);

    /** Profiles this player belongs to but does not own, i.e. coop membership. */
    List<UUID> getProfileIdsByMember(UUID uuid);

    /** Writes a new profile and its roster. Never overwrites an existing row. */
    boolean insertProfile(Profile profile);

    enum AddMemberResult { ADDED, ALREADY, FULL, FAILED }

    /** Adds a member unless the roster already has maxMembers, counted in the store, not in a cached copy. */
    AddMemberResult addMember(UUID profileId, ProfileMember member, int maxMembers);

    boolean removeMember(UUID profileId, UUID member);

    boolean setMemberRole(UUID profileId, UUID member, IslandRole role);

    /** Updates the player's name on every roster that still has an older one. */
    void renameMember(UUID member, String name);

    /** Makes newOwner the owner and steps oldOwner down to co-owner, together. False when oldOwner isn't the owner. */
    boolean transferOwner(UUID profileId, UUID newOwner, UUID oldOwner);

    /** Only ever goes up. */
    /** @return the row's new version, or -1 when the profile is gone or the write failed */
    long updateProfileRewardLevel(UUID id, int rewardLevel);

    boolean deleteProfile(UUID id);

    /**
     * Which profile the player is currently on, or null if they have never picked one. Throws
     * {@link StorageException} when the store can't answer.
     */
    @Nullable UUID getActiveProfile(UUID player);

    void setActiveProfile(UUID player, UUID profileId);

    /**
     * What the player's first profile took over from their old eco data, or null if nothing was moved. Throws
     * {@link StorageException} when the store can't answer.
     */
    @Nullable TakeOver findTakeOver(UUID player);

    /**
     * Stores it unless the player already has one, and returns the one that counts. Not before it is safely
     * stored: throws {@link StorageException} otherwise.
     */
    TakeOver addTakeOver(TakeOver takeOver);

    /** Replaces the player's. Throws {@link StorageException} when it can't be stored. */
    void updateTakeOver(TakeOver takeOver);

    /** The eco data on its way for the player, or null. Throws {@link StorageException} when the store can't answer. */
    @Nullable EcoMove findEcoMove(UUID player);

    /**
     * Stores it in place of {@code was}. Not before it is safely stored: throws {@link StorageException} otherwise.
     *
     * @param was what {@link #findEcoMove} gave, null for nothing
     * @return false, and nothing stored, when there is something else by now
     */
    boolean saveEcoMove(EcoMove move, @Nullable EcoMove was);

    /** As {@link #saveEcoMove}, with nothing in its place. */
    boolean deleteEcoMove(EcoMove was);

    /** The highest island level this player was ever paid for on any profile ({@code rewards-per: player}). */
    int getPaidLevel(UUID player);

    /** Raises {@link #getPaidLevel}; never lowers it. */
    void raisePaidLevel(UUID player, int level);

    /** When the player last deleted an island, in epoch milliseconds; 0 if never or if it can't be read. */
    long getLastIslandReset(UUID player);

    void setLastIslandReset(UUID player, long atMillis);

    /** Null only when there is no such row. Throws {@link StorageException} when the store can't answer. */
    @Nullable ProfileData getProfileData(UUID profileId, UUID playerUuid);

    boolean saveProfileData(UUID profileId, UUID playerUuid, ProfileData data);

    /**
     * Whether the row {@link #saveProfileData} wrote last is in the database, for a store that writes later than it
     * returns. Never completes exceptionally.
     */
    default CompletableFuture<Boolean> profileDataLanded(UUID profileId, UUID playerUuid) {
        return CompletableFuture.completedFuture(true);
    }

    /** Other plugins' notes as the database holds them; null when there is no row. Throws when it can't be read. */
    default @Nullable Map<String, String> getStoredNotes(UUID profileId, UUID playerUuid) {
        ProfileData row = getProfileData(profileId, playerUuid);
        return row == null ? null : row.notes();
    }

    void deleteProfileData(UUID profileId, UUID playerUuid);

    /**
     * Record that {@code player} is owed what they had on {@code fromProfile} (their personal bank
     * savings and the items they carried) after leaving or being kicked from that coop. Their
     * {@code profile_data} row and bank account there are kept until the payout is delivered.
     *
     * @return false when it could not be recorded, so the member must not be removed
     */
    boolean addCoopPayout(UUID player, UUID fromProfile);

    /** Coop profiles {@code player} is still owed a payout from. */
    List<UUID> getCoopPayouts(UUID player);

    void removeCoopPayout(UUID player, UUID fromProfile);

    /** Records what a removed member left with the coop, replacing an older record. False when it failed. */
    boolean addForfeit(CoopForfeit forfeit);

    /** Everything left behind on a coop, expired records included. Throws {@link StorageException}. */
    List<CoopForfeit> getForfeits(UUID profileId);

    /** Every forfeit whose time ran out by {@code now}. */
    List<CoopForfeit> getExpiredForfeits(long now);

    /**
     * Reserves a forfeit for one member; false when it is gone or someone else has it.
     *
     * @param gone an earlier claimer who is no longer on the coop, whose reservation no longer counts
     */
    boolean claimForfeit(UUID profileId, UUID member, UUID claimer, @Nullable UUID gone);

    /** @return true when this call removed it, false when there was none. Throws {@link StorageException}. */
    boolean removeForfeit(UUID profileId, UUID member);

    /** A member's vote to remove {@code target}, replacing their older one. False when it failed. */
    boolean addKickVote(UUID profileId, UUID target, UUID voter, long at);

    /** Who voted to remove {@code target} since {@code since}. Throws {@link StorageException}. */
    Set<UUID> getKickVotes(UUID profileId, UUID target, long since);

    /** Drops every vote against and by a member who is gone. */
    void clearKickVotes(UUID profileId, UUID member);

    /** Adds to a coop's history. A failure is only logged: what it describes has already happened. */
    void addCoopEvent(UUID profileId, CoopEvent event);

    /** The coop's latest history, newest first. Throws {@link StorageException}. */
    List<CoopEvent> getCoopHistory(UUID profileId, int limit);

    /**
     * When any server sharing this store last had the player online, in epoch milliseconds; 0 when the store
     * doesn't record that. Throws {@link StorageException}.
     */
    default long lastSeen(UUID player) {
        return 0L;
    }

    /** Whether coop invites are stored here; otherwise the server they were sent on keeps them in memory. */
    default boolean keepsInvites() {
        return false;
    }

    /** Stores an invite, replacing the player's last one. */
    default void putInvite(CoopInvite invite, java.time.Duration valid) {
        throw new UnsupportedOperationException();
    }

    /** Removes the player's invite and returns it, also when it has run out; null when there is none. */
    default @Nullable CoopInvite takeInvite(UUID player) {
        return null;
    }

    default void dropInvites(UUID profileId) {
    }

    /** Every invite that can still be accepted. */
    default List<CoopInvite> openInvites() {
        return List.of();
    }

    /** Players on any profile's roster with this name, ignoring case; two after a name changed hands. */
    default List<ProfileMember> membersNamed(String name) {
        return List.of();
    }

    /**
     * Whether another server has the player online with this profile active, so what they carry there may
     * still change. Throws {@link StorageException}.
     */
    default boolean playingElsewhere(UUID player, UUID profileId) {
        return false;
    }

    enum ReserveResult { RESERVED, TIER_CHANGED, IN_PROGRESS, FAILED }

    /**
     * Reserves the next tier with the island row locked: refused when the island is no longer at
     * {@code expectedTier} or another tier of that upgrade is already cooking, so two servers never sell
     * the same tier.
     */
    ReserveResult reservePending(PendingUpgrade p, int expectedTier);

    /** The upgrades cooking on one island. */
    List<PendingUpgrade> getPending(UUID islandId);

    /** The upgrades on these islands whose timer ran out by {@code now}. */
    List<PendingUpgrade> duePending(long now, Collection<UUID> islandIds);

    /** @return the rows removed: 0 when there was nothing left to remove */
    int deletePending(UUID islandId, String upgradeKey);

    /**
     * Finishes a pending upgrade in one step: removes its row and raises the tier (and radius, when given).
     * Never lowers a tier set higher meanwhile.
     *
     * @return false when the row was already gone, so another server or a skip finished it
     * @throws StorageException when the store failed; the row is then normally still there
     */
    boolean completePending(PendingUpgrade p, @Nullable Integer radius);

    @Nullable BankAccount getBankAccount(String accountId);

    /**
     * One bank movement: the account is created if missing (balance 0 at startingLevel) and locked, work
     * decides on that locked copy, and a written outcome is stored with its ledger row before the lock is
     * released. Servers sharing the database therefore never act on a stale balance.
     */
    BankOutcome bankTransaction(String accountId, int startingLevel, BankMutation work);

    /**
     * As {@link #bankTransaction}, but a written outcome counts once per account and reference: asked again, work
     * does not run and the outcome is a {@link BankOutcome#repeated} one with the amount of the first time.
     */
    BankOutcome bankTransactionOnce(String accountId, int startingLevel, String reference, BankMutation work);

    /**
     * The most recent {@code limit} transactions for an account, newest first. Never the whole history,
     * so a non-relational store can keep a capped list per account.
     */
    List<BankTxn> getBankTransactions(String accountId, int limit);
}
