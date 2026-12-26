package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.profile.CoopEvent;
import com.mystipixel.royalskyblock.profile.CoopForfeit;
import com.mystipixel.royalskyblock.profile.CoopInvite;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileData;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.takeover.EcoMove;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import com.mystipixel.royalskyblock.upgrade.PendingUpgrade;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two {@link SqlStorage}s on one database stand in for two servers. Here both open one SQLite file;
 * {@link MySqlSqlStorageSharedTest} runs the same cases on MariaDB/MySQL.
 */
class SqlStorageSharedTest {

    @TempDir
    Path dir;

    private final List<SqlStorage> opened = new ArrayList<>();

    @AfterEach
    void closeAll() {
        synchronized (opened) {
            opened.forEach(SqlStorage::close);
            opened.clear();
        }
    }

    SqlSettings settings(String serverId) {
        Path file = dir.resolve("islands.db");
        return new SqlSettings(SqlStorage.Type.SQLITE, "jdbc:sqlite:" + file.toAbsolutePath(),
                SqlSettings.SQLITE_DRIVER, null, null, SqliteSettings.POOL_SIZE, SqliteSettings.properties(),
                serverId, folder(serverId));
    }

    Connection raw() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("islands.db").toAbsolutePath());
    }

    final java.io.File folder(String serverId) {
        try {
            return Files.createDirectories(dir.resolve(serverId)).toFile();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    final SqlStorage open(String serverId) {
        SqlStorage storage = tryOpen(serverId, Logger.getLogger("rsb-test-" + serverId));
        assertTrue(storage != null, "storage " + serverId + " connects");
        return storage;
    }

    final SqlStorage open(String serverId, java.time.Duration hostTtl) {
        SqlStorage storage = new SqlStorage(settings(serverId), Logger.getLogger("rsb-test-" + serverId));
        storage.hostTtl(hostTtl);
        assertTrue(storage.connect(), "storage " + serverId + " connects");
        synchronized (opened) {
            opened.add(storage);
        }
        return storage;
    }

    // null when connect() refused
    final SqlStorage tryOpen(String serverId, Logger logger) {
        SqlStorage storage = new SqlStorage(settings(serverId), logger);
        if (!storage.connect()) {
            return null;
        }
        synchronized (opened) {
            opened.add(storage);
        }
        return storage;
    }

    final int schemaVersion() throws SQLException {
        try (Connection c = raw(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT version FROM rsb_schema_version WHERE id = 1")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    final boolean hasColumn(String table, String column) throws SQLException {
        try (Connection c = raw(); ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), null, table, column)) {
            return rs.next();
        }
    }

    @Test
    void migrationStampsVersionOneOnAFreshDatabase() throws Exception {
        open("a");
        assertEquals(SqlStorage.SCHEMA_VERSION, schemaVersion());
        assertTrue(hasColumn("islands", "version"));
        assertTrue(hasColumn("profiles", "version"));
        assertTrue(hasColumn("rsb_island_hosts", "holder"));
        assertTrue(hasColumn("rsb_player_session", "state"));
        // a second server finds nothing to do
        open("b");
        assertEquals(SqlStorage.SCHEMA_VERSION, schemaVersion());
    }

    @Test
    void legacyTablesWithoutNewColumnsAreUpgradedOnce() throws Exception {
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE islands (id VARCHAR(36) PRIMARY KEY, profile_id VARCHAR(36) NOT NULL, "
                    + "world_name VARCHAR(255) NOT NULL, created_at BIGINT NOT NULL, radius INT NOT NULL DEFAULT 50, "
                    + "level DOUBLE NOT NULL DEFAULT 0, home_x DOUBLE NOT NULL DEFAULT 0, home_y DOUBLE NOT NULL DEFAULT 0, "
                    + "home_z DOUBLE NOT NULL DEFAULT 0, home_yaw FLOAT NOT NULL DEFAULT 0, "
                    + "home_pitch FLOAT NOT NULL DEFAULT 0)");
            st.executeUpdate("INSERT INTO islands (id, profile_id, world_name, created_at) VALUES "
                    + "('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002', 'island_x', 5)");
        }
        assertFalse(hasColumn("islands", "settings"));
        SqlStorage a = open("a");
        assertTrue(hasColumn("islands", "settings"));
        assertTrue(hasColumn("islands", "unloaded_at"));
        assertTrue(hasColumn("islands", "version"));
        assertEquals(SqlStorage.SCHEMA_VERSION, schemaVersion());
        assertEquals("island_x", a.getIsland(UUID.fromString("00000000-0000-0000-0000-000000000001"))
                .worldName());
    }

    @Test
    void aNewerSchemaRefusesToConnect() throws Exception {
        open("a");
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE rsb_schema_version SET version = 99 WHERE id = 1");
        }
        assertEquals(null, tryOpen("b", Logger.getLogger("rsb-test-b")));
    }

    final Island newIsland(SqlStorage storage) {
        UUID id = UUID.randomUUID();
        Island island = new Island(id, UUID.randomUUID(), "island_" + id, 1L);
        island.setRadius(50);
        assertTrue(storage.insertIsland(island));
        return island;
    }

    final Profile newProfile(SqlStorage storage, UUID owner) {
        Profile profile = new Profile(UUID.randomUUID(), owner, "Apple", Gamemode.COOP, 1L);
        profile.putMember(new ProfileMember(owner, "owner", IslandRole.OWNER, 1L));
        assertTrue(storage.insertProfile(profile));
        return profile;
    }

    @Test
    void theIslandResetTimeIsSharedAndKeepsTheActiveProfile() {
        SqlStorage a = open("reset-a");
        SqlStorage b = open("reset-b");
        UUID player = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        assertEquals(0L, a.getLastIslandReset(player));

        a.setActiveProfile(player, profile);
        a.setLastIslandReset(player, 1234L);
        assertEquals(1234L, b.getLastIslandReset(player));
        assertEquals(profile, b.getActiveProfile(player));

        b.setActiveProfile(player, UUID.randomUUID());
        assertEquals(1234L, a.getLastIslandReset(player));
    }

    @Test
    void insertNeverOverwritesAnExistingRow() {
        SqlStorage a = open("a");
        Island island = newIsland(a);
        island.setLevel(99);
        assertFalse(a.insertIsland(island));
        assertEquals(0, a.getIsland(island.id()).level());
    }

    @Test
    void homeOnOneServerAndLevelOnAnotherBothPersist() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        long before = a.getIsland(island.id()).version();
        assertTrue(a.updateIslandHome(island.id(), 1, 2, 3, 4f, 5f) > before);
        long after = b.updateIslandLevel(island.id(), 12.5, 0);
        assertEquals(before + 2, after);
        Island read = b.getIsland(island.id());
        assertEquals(2, read.homeY());
        assertEquals(12.5, read.level());
        assertEquals(after, read.version());
        assertEquals(-1, a.updateIslandHome(UUID.randomUUID(), 0, 0, 0, 0f, 0f));
    }

    @Test
    void rewardAndPerkLevelsNeverGoDown() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        Profile profile = newProfile(a, UUID.randomUUID());
        a.updateIslandLevel(island.id(), 10, 7);
        b.updateIslandLevel(island.id(), 9, 4);
        a.updateIslandPerkLevel(island.id(), 6);
        b.updateIslandPerkLevel(island.id(), 2);
        long first = a.updateProfileRewardLevel(profile.id(), 8);
        assertTrue(first > 0);
        assertEquals(first + 1, b.updateProfileRewardLevel(profile.id(), 3));
        assertEquals(-1, a.updateProfileRewardLevel(UUID.randomUUID(), 3));
        Island read = a.getIsland(island.id());
        assertEquals(9, read.level());
        assertEquals(7, read.rewardLevel());
        assertEquals(6, read.perkLevel());
        assertEquals(8, b.getProfile(profile.id()).rewardLevel());
    }

    @Test
    void settingAndUpgradeTierUpdatesMergeRatherThanReplace() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        a.updateIslandUpgradeTier(island.id(), "size", 2, 75);
        b.updateIslandUpgradeTier(island.id(), "guest-limit", 1, null);
        a.updateIslandSetting(island.id(), "pvp", true);
        b.updateIslandSetting(island.id(), "listed", false);
        Island read = a.getIsland(island.id());
        assertEquals(2, read.upgradeTier("size"));
        assertEquals(1, read.upgradeTier("guest-limit"));
        assertEquals(75, read.radius());
        assertTrue(read.serializeSettings().contains("pvp=1"));
        assertTrue(read.serializeSettings().contains("listed=0"));
    }

    @Test
    void reservePendingRefusesASecondReservationAndAStaleTier() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        PendingUpgrade first = new PendingUpgrade(island.id(), "size", 1, 1_000L);
        assertEquals(Storage.ReserveResult.RESERVED, a.reservePending(first, 0));
        assertEquals(Storage.ReserveResult.IN_PROGRESS,
                b.reservePending(new PendingUpgrade(island.id(), "size", 1, 2_000L), 0));
        assertEquals(Storage.ReserveResult.RESERVED,
                b.reservePending(new PendingUpgrade(island.id(), "generator", 1, 2_000L), 0));
        assertTrue(b.completePending(first, 75));
        assertFalse(a.completePending(first, 75));
        Island read = a.getIsland(island.id());
        assertEquals(1, read.upgradeTier("size"));
        assertEquals(75, read.radius());
        // a server that still sees tier 0 can't sell tier 1 again
        assertEquals(Storage.ReserveResult.TIER_CHANGED,
                b.reservePending(new PendingUpgrade(island.id(), "size", 1, 3_000L), 0));
        assertEquals(Storage.ReserveResult.FAILED,
                a.reservePending(new PendingUpgrade(UUID.randomUUID(), "size", 1, 3_000L), 0));
    }

    @Test
    void completePendingNeverLowersATier() {
        SqlStorage a = open("a");
        Island island = newIsland(a);
        PendingUpgrade p = new PendingUpgrade(island.id(), "size", 1, 0L);
        assertEquals(Storage.ReserveResult.RESERVED, a.reservePending(p, 0));
        a.updateIslandUpgradeTier(island.id(), "size", 3, 90);
        assertTrue(a.completePending(p, 75));
        Island read = a.getIsland(island.id());
        assertEquals(3, read.upgradeTier("size"));
        assertEquals(90, read.radius());
        assertTrue(a.getPending(island.id()).isEmpty());
    }

    @Test
    void duePendingOnlyListsTheGivenIslands() {
        SqlStorage a = open("a");
        Island hosted = newIsland(a);
        Island elsewhere = newIsland(a);
        a.reservePending(new PendingUpgrade(hosted.id(), "size", 1, 100L), 0);
        a.reservePending(new PendingUpgrade(hosted.id(), "generator", 1, 900L), 0);
        a.reservePending(new PendingUpgrade(elsewhere.id(), "size", 1, 100L), 0);
        List<PendingUpgrade> due = a.duePending(500L, List.of(hosted.id()));
        assertEquals(List.of(new PendingUpgrade(hosted.id(), "size", 1, 100L)), due);
        assertEquals(2, a.duePending(1_000L, List.of(hosted.id())).size());
        assertEquals(3, a.duePending(1_000L, List.of(hosted.id(), elsewhere.id())).size());
        assertTrue(a.duePending(1_000L, List.of()).isEmpty());
        assertEquals(2, a.getPending(hosted.id()).size());
    }

    @Test
    void deletePendingReportsWhetherItRemovedAnything() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        a.reservePending(new PendingUpgrade(island.id(), "size", 1, 100L), 0);
        assertEquals(1, b.deletePending(island.id(), "size"));
        assertEquals(0, a.deletePending(island.id(), "size"));
    }

    @Test
    void addMemberRefusesBeyondTheCapAndDuplicates() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Profile profile = newProfile(a, UUID.randomUUID());
        ProfileMember first = new ProfileMember(UUID.randomUUID(), "first", IslandRole.MEMBER, 2L);
        ProfileMember second = new ProfileMember(UUID.randomUUID(), "second", IslandRole.MEMBER, 3L);
        assertEquals(Storage.AddMemberResult.ADDED, a.addMember(profile.id(), first, 2));
        assertEquals(Storage.AddMemberResult.ALREADY, b.addMember(profile.id(), first, 2));
        assertEquals(Storage.AddMemberResult.FULL, b.addMember(profile.id(), second, 2));
        assertEquals(Storage.AddMemberResult.FAILED, b.addMember(UUID.randomUUID(), second, 2));
        assertEquals(2, a.getProfile(profile.id()).memberCount());
    }

    @Test
    void removeMemberAndRoleChangesDoNotTouchOtherMembers() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Profile profile = newProfile(a, UUID.randomUUID());
        ProfileMember kicked = new ProfileMember(UUID.randomUUID(), "kicked", IslandRole.MEMBER, 2L);
        ProfileMember promoted = new ProfileMember(UUID.randomUUID(), "promoted", IslandRole.MEMBER, 3L);
        a.addMember(profile.id(), kicked, 10);
        // b read the roster before the second member joined; its kick must not drop them
        b.getProfile(profile.id());
        a.addMember(profile.id(), promoted, 10);
        assertTrue(b.removeMember(profile.id(), kicked.uuid()));
        assertTrue(a.setMemberRole(profile.id(), promoted.uuid(), IslandRole.CO_OWNER));
        Profile read = b.getProfile(profile.id());
        assertFalse(read.isMember(kicked.uuid()));
        assertEquals(IslandRole.CO_OWNER, read.roleOf(promoted.uuid()));
        assertEquals(IslandRole.OWNER, read.roleOf(profile.owner()));
        assertFalse(a.setMemberRole(profile.id(), kicked.uuid(), IslandRole.CO_OWNER));
    }

    @Test
    void transferOwnerSwapsRolesAtomically() {
        SqlStorage a = open("a");
        UUID owner = UUID.randomUUID();
        Profile profile = newProfile(a, owner);
        ProfileMember heir = new ProfileMember(UUID.randomUUID(), "heir", IslandRole.MEMBER, 2L);
        a.addMember(profile.id(), heir, 10);
        long before = a.getProfile(profile.id()).version();
        assertTrue(open("b").transferOwner(profile.id(), heir.uuid(), owner));
        Profile read = a.getProfile(profile.id());
        assertEquals(heir.uuid(), read.owner());
        assertEquals(IslandRole.OWNER, read.roleOf(heir.uuid()));
        assertEquals(IslandRole.CO_OWNER, read.roleOf(owner));
        assertTrue(read.version() > before);
        // someone no longer on the roster can't be made owner, and nothing changes
        assertFalse(a.transferOwner(profile.id(), UUID.randomUUID(), heir.uuid()));
        // owner is not the owner any more: a server with an old roster must not take it from the heir
        assertFalse(a.transferOwner(profile.id(), owner, owner));
        assertEquals(heir.uuid(), a.getProfile(profile.id()).owner());
        assertEquals(IslandRole.OWNER, a.getProfile(profile.id()).roleOf(heir.uuid()));
        assertEquals(heir.uuid(), a.getProfile(profile.id()).owner());
    }

    private static final Reason NOT_ENOUGH = new Reason("bank.result.account.withdraw.not-enough-money");

    static BankOutcome withdrawOne(BankAccount locked) {
        return locked.balance() < 1 ? BankOutcome.refuse(locked, NOT_ENOUGH)
                : BankOutcome.write(locked.withBalance(locked.balance() - 1), "WITHDRAW", 1, "test");
    }

    @Test
    void withdrawalsNeverExceedTheBalance() throws Exception {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        String account = "c:" + UUID.randomUUID();
        a.bankTransaction(account, 1, locked -> BankOutcome.write(locked.withBalance(100), "DEPOSIT", 100, "seed"));
        java.util.concurrent.atomic.AtomicInteger paid = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger refused = new java.util.concurrent.atomic.AtomicInteger();
        List<Throwable> problems = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            SqlStorage server = i % 2 == 0 ? a : b;
            threads.add(new Thread(() -> {
                for (int n = 0; n < 100; n++) {
                    BankOutcome outcome = server.bankTransaction(account, 1, SqlStorageSharedTest::withdrawOne);
                    if (outcome.failed()) {
                        problems.add(new AssertionError("a withdrawal failed"));
                    } else if (outcome.written()) {
                        paid.incrementAndGet();
                    } else if (outcome.refusal() == NOT_ENOUGH) {
                        refused.incrementAndGet();
                    } else {
                        problems.add(new AssertionError("unexpected refusal " + outcome.refusal()));
                    }
                }
            }));
        }
        threads.forEach(Thread::start);
        for (Thread t : threads) {
            t.join();
        }
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals(100, paid.get());
        assertEquals(300, refused.get());
        assertEquals(0, b.getBankAccount(account).balance());
        long withdrawals = a.getBankTransactions(account, 1000).stream().filter(t -> t.type().equals("WITHDRAW")).count();
        assertEquals(100, withdrawals);
    }

    @Test
    void depositIsCappedAtTheLockedBalance() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        String account = "p:" + UUID.randomUUID();
        double max = 1000;
        BankMutation depositUpToMax = locked -> {
            double credit = Math.min(700, max - locked.balance());
            return credit <= 0 ? BankOutcome.refuse(locked, null)
                    : BankOutcome.write(locked.withBalance(locked.balance() + credit), "DEPOSIT", credit, "test");
        };
        assertEquals(700, a.bankTransaction(account, 1, depositUpToMax).amount());
        // b's cached view said 0; the locked row says 700, so only 300 fits
        BankOutcome second = b.bankTransaction(account, 1, depositUpToMax);
        assertEquals(300, second.amount());
        assertEquals(max, second.account().balance());
        assertFalse(a.bankTransaction(account, 1, depositUpToMax).written());
    }

    @Test
    void interestIsPaidOncePerPeriod() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        String account = "c:" + UUID.randomUUID();
        a.bankTransaction(account, 1, locked -> BankOutcome.write(locked.withBalance(100), "DEPOSIT", 100, "seed"));
        long now = 1_000_000L;
        BankMutation claim = locked -> locked.lastInterest() > 0 && now < locked.lastInterest() + 3600
                ? BankOutcome.refuse(locked, new Reason("bank.result.interest-not-ready"))
                : BankOutcome.write(locked.withBalance(locked.balance() + 5).withLastInterest(now), "INTEREST", 5, "i");
        assertTrue(a.bankTransaction(account, 1, claim).written());
        assertFalse(b.bankTransaction(account, 1, claim).written());
        assertEquals(105, a.getBankAccount(account).balance());
    }

    @Test
    void aNewAccountStartsAtTheStartingLevel() {
        SqlStorage a = open("a");
        BankOutcome outcome = a.bankTransaction("p:" + UUID.randomUUID(), 3, locked -> BankOutcome.refuse(locked, null));
        assertEquals(3, outcome.account().level());
        assertEquals(0, outcome.account().balance());
    }

    @Test
    void onlyOneServerClaimsTheUnloadStamp() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        a.updateIslandUnloadedAt(island.id(), 12345L);
        assertEquals(12345L, b.claimUnloadStamp(island.id()));
        assertEquals(0L, a.claimUnloadStamp(island.id()));
        assertEquals(0L, a.getIsland(island.id()).unloadedAt());
    }

    @Test
    void hostLockIsExclusiveUntilReleasedOrExpired() throws Exception {
        SqlStorage a = open("a", java.time.Duration.ofMillis(500));
        SqlStorage b = open("b", java.time.Duration.ofMillis(500));
        UUID island = UUID.randomUUID();
        assertTrue(a.hosts().tryAcquireOrRenew(island));
        assertTrue(a.hosts().tryAcquireOrRenew(island), "the holder may renew");
        assertFalse(b.hosts().tryAcquireOrRenew(island));
        a.hosts().release(island);
        assertTrue(b.hosts().tryAcquireOrRenew(island), "a released island is free at once");
        assertFalse(a.hosts().tryAcquireOrRenew(island));
        Thread.sleep(900);
        assertTrue(a.hosts().tryAcquireOrRenew(island), "an expired claim can be taken");
    }

    @Test
    void aSaveIsRefusedOnceAnotherServerHostsTheIsland() throws Exception {
        SqlStorage a = open("a", java.time.Duration.ofMillis(500));
        SqlStorage b = open("b", java.time.Duration.ofMillis(500));
        UUID island = UUID.randomUUID();
        assertFalse(a.hosts().renewIfHeld(island), "never claimed");
        assertEquals(null, a.hosts().holderOf(island), "asking claims nothing");
        assertTrue(a.hosts().tryAcquireOrRenew(island));
        assertTrue(a.hosts().renewIfHeld(island));
        assertFalse(b.hosts().renewIfHeld(island));
        Thread.sleep(900);
        assertTrue(a.hosts().renewIfHeld(island), "lapsed, but nobody took it");
        assertFalse(b.hosts().tryAcquireOrRenew(island), "and asking renewed it");
        Thread.sleep(900);
        assertTrue(b.hosts().tryAcquireOrRenew(island));
        assertFalse(a.hosts().renewIfHeld(island));
        b.hosts().release(island);
        assertFalse(a.hosts().renewIfHeld(island), "b saved a newer copy before it let go");
    }

    @Test
    void aNewNameReachesEveryRosterAndNobodyElse() {
        SqlStorage a = open("a");
        UUID player = UUID.randomUUID();
        Profile own = newProfile(a, player);
        Profile coop = newProfile(a, UUID.randomUUID());
        a.addMember(coop.id(), new ProfileMember(player, "Old", IslandRole.CO_OWNER, 2L), 5);
        String owner = a.getProfile(coop.id()).member(coop.owner()).name();
        long version = a.getProfile(coop.id()).version();
        a.renameMember(player, "New");
        assertEquals("New", a.getProfile(own.id()).member(player).name());
        assertEquals("New", a.getProfile(coop.id()).member(player).name());
        assertEquals(IslandRole.CO_OWNER, a.getProfile(coop.id()).roleOf(player));
        assertEquals(owner, a.getProfile(coop.id()).member(coop.owner()).name());
        assertEquals(version + 1, a.getProfile(coop.id()).version(), "other servers reload the roster");
        a.renameMember(player, "New");
        assertEquals(version + 1, a.getProfile(coop.id()).version(), "nothing written when it is current");
    }

    @Test
    void aBankThatCannotBeReadIsNotAnEmptyOne() throws Exception {
        SqlStorage a = open("a");
        assertEquals(null, a.getBankAccount("p:none"));
        try (java.sql.Connection c = a.dataSource().getConnection(); java.sql.Statement st = c.createStatement()) {
            st.executeUpdate("ALTER TABLE bank_accounts RENAME TO bank_accounts_gone");
        }
        try {
            org.junit.jupiter.api.Assertions.assertThrows(StorageException.class, () -> a.getBankAccount("p:none"));
        } finally {
            try (java.sql.Connection c = a.dataSource().getConnection(); java.sql.Statement st = c.createStatement()) {
                st.executeUpdate("ALTER TABLE bank_accounts_gone RENAME TO bank_accounts");
            }
        }
    }

    @Test
    void thePaidLevelOnlyRisesAndKeepsTheResetTime() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID player = UUID.randomUUID();
        assertEquals(0, a.getPaidLevel(player));
        a.setLastIslandReset(player, 77L);
        a.raisePaidLevel(player, 12);
        b.raisePaidLevel(player, 5);
        assertEquals(12, b.getPaidLevel(player));
        assertEquals(77L, b.getLastIslandReset(player));
    }

    @Test
    void bansAndTrustFromTwoServersMerge() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        Island island = newIsland(a);
        UUID banned = UUID.randomUUID();
        UUID trusted = UUID.randomUUID();
        assertFalse(a.getIsland(island.id()).isBanned(banned));
        a.updateIslandGuest(island.id(), banned, new Island.Guest(banned, "Bad", Island.GuestStatus.BANNED, null));
        b.updateIslandGuest(island.id(), trusted, new Island.Guest(trusted, ".Bed:rock", Island.GuestStatus.TRUSTED, island.profileId()));
        Island read = a.getIsland(island.id());
        assertTrue(read.isBanned(banned));
        assertEquals(island.profileId(), read.trustedProfile(trusted));
        assertEquals(null, read.trustedProfile(banned));
        assertEquals(".Bed:rock", read.guests(Island.GuestStatus.TRUSTED).get(0).name());
        b.updateIslandGuest(island.id(), banned, null);
        assertFalse(a.getIsland(island.id()).isBanned(banned));
        assertEquals(island.profileId(), a.getIsland(island.id()).trustedProfile(trusted));
    }

    @Test
    void renewAllReportsLostIslands() throws Exception {
        SqlStorage a = open("a", java.time.Duration.ofMillis(500));
        SqlStorage b = open("b", java.time.Duration.ofMillis(500));
        UUID kept = UUID.randomUUID();
        UUID taken = UUID.randomUUID();
        assertTrue(a.hosts().tryAcquireOrRenew(kept));
        assertTrue(a.hosts().tryAcquireOrRenew(taken));
        Thread.sleep(900);
        // a stopped renewing; b takes one of the two, the other is still a's for the asking
        assertTrue(b.hosts().tryAcquireOrRenew(taken));
        assertEquals(1, a.hosts().renewAll());
        assertEquals(java.util.Set.of(kept), a.hosts().heldBy());
        assertFalse(b.hosts().tryAcquireOrRenew(kept));
        assertEquals(1, a.hosts().releaseAll());
        assertTrue(a.hosts().heldBy().isEmpty());
    }

    @Test
    void holderOfNamesTheServer() throws Exception {
        SqlStorage a = open("alpha");
        SqlStorage b = open("beta");
        UUID island = UUID.randomUUID();
        assertEquals(null, b.hosts().holderOf(island));
        a.hosts().tryAcquireOrRenew(island);
        assertEquals("alpha", b.hosts().holderOf(island));
        a.hosts().release(island);
        assertEquals(null, b.hosts().holderOf(island));
    }

    @Test
    void sqliteHandoffNeverWaits() throws Exception {
        SqlStorage a = open("a");
        UUID player = UUID.randomUUID();
        a.handoff().markActive(player);
        assertEquals(com.mystipixel.royalcommon.storage.PlayerHandoff.Status.SINGLE_SERVER,
                open("b").handoff().awaitSaved(player, java.time.Duration.ofSeconds(5)).status());
    }

    @Test
    void aForfeitGoesToOneClaimerOnly() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID coop = UUID.randomUUID();
        UUID gone = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertFalse(a.claimForfeit(coop, gone, first, null), "nothing recorded yet");
        assertTrue(a.addForfeit(new CoopForfeit(coop, gone, "Gone", 10, 500, null)));
        assertEquals(List.of(new CoopForfeit(coop, gone, "Gone", 10, 500, null)), b.getForfeits(coop));

        assertTrue(a.claimForfeit(coop, gone, first, null));
        assertFalse(b.claimForfeit(coop, gone, second, null), "someone else has it");
        assertTrue(b.claimForfeit(coop, gone, first, null), "the claimer may finish on another server");

        assertTrue(b.claimForfeit(coop, gone, second, first), "the first claimer left the coop");
        assertFalse(a.claimForfeit(coop, gone, first, null));

        assertTrue(a.getExpiredForfeits(499).isEmpty());
        assertEquals(1, a.getExpiredForfeits(500).size());
        assertTrue(a.removeForfeit(coop, gone));
        assertFalse(b.removeForfeit(coop, gone), "only one server removes it");
    }

    @Test
    void notesAreStoredWithTheInventoryAndSharedBetweenServers() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID profile = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        byte[] items = {1, 2};
        assertTrue(a.saveProfileData(profile, player, new ProfileData(items, items, 3, 0f, 20, 20, 5f,
                java.util.Map.of("test:one", "x y", "test:two", "2"))));
        assertEquals(java.util.Map.of("test:one", "x y", "test:two", "2"), b.getProfileData(profile, player).notes());

        assertTrue(b.saveProfileData(profile, player, new ProfileData(items, items, 3, 0f, 20, 20, 5f, null)));
        assertEquals(2, a.getProfileData(profile, player).notes().size(), "null leaves them as they are");

        assertTrue(b.saveProfileData(profile, player, new ProfileData(items, items, 3, 0f, 20, 20, 5f)));
        assertEquals(java.util.Map.of(), a.getProfileData(profile, player).notes());
    }

    @Test
    void rowsFromBeforeNotesKeepTheirInventory() throws Exception {
        UUID profile = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        open("a").saveProfileData(profile, player, new ProfileData(new byte[]{7}, null, 3, 0f, 20, 20, 5f));
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.executeUpdate("ALTER TABLE profile_data DROP COLUMN notes");
            st.executeUpdate("UPDATE rsb_schema_version SET version = 5 WHERE id = 1");
        }
        ProfileData row = open("b").getProfileData(profile, player);
        assertEquals(7, row.inventory()[0]);
        assertEquals(java.util.Map.of(), row.notes());
        assertEquals(SqlStorage.SCHEMA_VERSION, schemaVersion());
    }

    @Test
    void coopHistoryIsSharedNewestFirstAndGoesWithTheProfile() throws Exception {
        open("a");
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.executeUpdate("DROP TABLE coop_history");
            st.executeUpdate("UPDATE rsb_schema_version SET version = 6 WHERE id = 1");
        }
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        assertEquals(SqlStorage.SCHEMA_VERSION, schemaVersion());
        UUID coop = UUID.randomUUID();
        CoopEvent joined = new CoopEvent(CoopEvent.Type.JOIN, UUID.randomUUID(), "Alex", UUID.randomUUID(), "Steve", 900);
        CoopEvent left = new CoopEvent(CoopEvent.Type.LEAVE, joined.player(), "Alex", null, null, 100);
        a.addCoopEvent(coop, joined);
        b.addCoopEvent(coop, left);
        a.addCoopEvent(UUID.randomUUID(), joined);
        assertEquals(List.of(left, joined), a.getCoopHistory(coop, 10), "in the order it happened, whatever the clocks say");
        assertEquals(List.of(left), a.getCoopHistory(coop, 1));
        assertTrue(a.deleteProfile(coop));
        assertTrue(b.getCoopHistory(coop, 10).isEmpty());
    }

    @Test
    void kickVotesCountOncePerVoterAndLapse() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID coop = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        assertTrue(a.addKickVote(coop, target, one, 100));
        assertTrue(a.addKickVote(coop, target, one, 200));
        assertTrue(b.addKickVote(coop, target, two, 300));
        assertEquals(java.util.Set.of(one, two), a.getKickVotes(coop, target, 200));
        assertEquals(java.util.Set.of(two), a.getKickVotes(coop, target, 201));
        a.clearKickVotes(coop, two);
        assertEquals(java.util.Set.of(one), b.getKickVotes(coop, target, 0));
        a.clearKickVotes(coop, target);
        assertTrue(b.getKickVotes(coop, target, 0).isEmpty());
    }

    @Test
    void lastSeenComesFromAnyServer() throws Exception {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID player = UUID.randomUUID();
        assertEquals(0, a.lastSeen(player));
        long before = System.currentTimeMillis();
        b.handoff().markActive(player);
        assertTrue(Math.abs(a.lastSeen(player) - before) < 60_000);

        UUID coop = UUID.randomUUID();
        assertFalse(a.playingElsewhere(player, coop), "online there, on another profile");
        b.setActiveProfile(player, coop);
        assertTrue(a.playingElsewhere(player, coop));
        assertFalse(b.playingElsewhere(player, coop), "that is this server");
        b.handoff().markSaved(player);
        assertFalse(a.playingElsewhere(player, coop), "they quit");
    }

    // --- servers behind a proxy (PlayerSessions) ---

    private static final java.time.Duration MINUTE = java.time.Duration.ofMinutes(1);

    private static ProfileData level(int level) {
        return new ProfileData(null, null, level, 0f, 20, 20, 5f);
    }

    private void age(UUID player, long millis) throws SQLException {
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE rsb_player_session SET updated_at = updated_at - " + millis
                    + " WHERE uuid = '" + player + "'");
        }
    }

    @Test
    void aPlayerIsHandedOverWithTheirLastSave() throws SQLException {
        SqlStorage first = open("a");
        PlayerSessions a = first.sessions();
        PlayerSessions b = open("b").sessions();
        UUID player = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        long held = a.claim(player).epoch();
        assertEquals(new PlayerSessions.Claim(false, false, 0, "a"), b.claim(player));
        assertEquals(PlayerSessions.Grant.WITHDRAWN, a.grant(player, held, profile, level(3), "b"), "nobody asked");

        b.request(player, MINUTE);
        assertEquals(List.of(new PlayerSessions.Request(player, "b")), a.requests());
        assertEquals(List.of(), b.requests());
        assertEquals(PlayerSessions.Grant.DONE, a.grant(player, held, profile, level(4), "b"));
        assertEquals(4, first.getProfileData(profile, player).expLevel());

        PlayerSessions.Claim taken = b.claim(player);
        assertTrue(taken.granted());
        assertFalse(a.save(player, held, profile, level(9)), "a late save of the server they left");
        assertFalse(a.setActiveProfile(player, held, profile));
        assertFalse(a.end(player, held, profile, level(9)));
        assertEquals(java.util.Set.of(player), a.heartbeat(java.util.Map.of(player, held)));
        assertEquals(java.util.Set.of(), b.heartbeat(java.util.Map.of(player, taken.epoch())));
        assertEquals(4, first.getProfileData(profile, player).expLevel());
        assertTrue(b.save(player, taken.epoch(), profile, level(5)));
    }

    @Test
    void aSaveFromBeforeThePlayerWentAwayAndCameBackIsRefused() throws SQLException {
        PlayerSessions a = open("a").sessions();
        PlayerSessions b = open("b").sessions();
        UUID player = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        long old = a.claim(player).epoch();
        assertEquals(old, a.claim(player).epoch(), "a relog on the same server goes on with the session");
        assertTrue(a.end(player, old, profile, level(1)));
        assertFalse(a.end(player, old, profile, level(1)), "repeated after a lost answer");
        long there = b.claim(player).epoch();
        assertTrue(b.end(player, there, null, null));
        long now = a.claim(player).epoch();
        assertFalse(a.save(player, old, profile, level(2)));
        assertTrue(a.save(player, now, profile, level(3)));
        assertFalse(a.holds(player, old));
        assertTrue(a.holds(player, now));
    }

    @Test
    void aServerThatStoppedLosesItsPlayersAndMayNotSaveThemAfterwards() throws SQLException {
        PlayerSessions a = open("a").sessions();
        PlayerSessions b = open("b").sessions();
        UUID player = UUID.randomUUID();
        long held = a.claim(player).epoch();
        age(player, SqlStorage.HANDOFF_STALE.toMillis() - 5_000);
        assertFalse(b.claim(player).granted());
        age(player, 10_000);
        assertEquals(null, a.holder(player));
        assertTrue(b.claim(player).granted());
        assertFalse(a.save(player, held, UUID.randomUUID(), level(1)));
    }

    @Test
    void aRequestCanBeRefusedOrTakenBack() throws SQLException {
        PlayerSessions a = open("a").sessions();
        PlayerSessions b = open("b").sessions();
        PlayerSessions c = open("c").sessions();
        UUID player = UUID.randomUUID();
        long held = a.claim(player).epoch();
        b.request(player, MINUTE);
        c.request(player, MINUTE);
        a.refuse(new PlayerSessions.Request(player, "b"), "busy");
        assertEquals("busy", b.refusal(player));
        assertEquals(null, c.refusal(player));
        assertEquals(PlayerSessions.Grant.WITHDRAWN, a.grant(player, held, UUID.randomUUID(), level(1), "b"));
        c.withdraw(player);
        assertEquals(PlayerSessions.Grant.WITHDRAWN, a.grant(player, held, UUID.randomUUID(), level(1), "c"));
        b.request(player, java.time.Duration.ofMillis(-1));
        assertEquals(PlayerSessions.Grant.WITHDRAWN, a.grant(player, held, UUID.randomUUID(), level(1), "b"), "run out");
        assertTrue(a.holds(player, held));
    }

    @Test
    void onlyOneServerGetsAFreePlayer() throws Exception {
        List<PlayerSessions> servers = List.of(open("a").sessions(), open("b").sessions(), open("c").sessions());
        for (int round = 0; round < 15; round++) {
            UUID player = UUID.randomUUID();
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.CompletableFuture<PlayerSessions.Claim>> claims = new ArrayList<>();
            for (PlayerSessions server : servers) {
                claims.add(java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        go.await();
                        return server.claim(player);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }));
            }
            go.countDown();
            int granted = 0;
            for (var claim : claims) {
                granted += claim.get().granted() ? 1 : 0;
            }
            assertEquals(1, granted);
        }
    }

    // the server that gives and the one that gives up waiting at the same moment must agree on who has the player
    @Test
    void takingARequestBackWhileItIsGrantedLeavesThePlayerWithOneServer() throws Exception {
        PlayerSessions a = open("a").sessions();
        PlayerSessions b = open("b").sessions();
        for (int round = 0; round < 25; round++) {
            UUID player = UUID.randomUUID();
            long held = a.claim(player).epoch();
            b.request(player, MINUTE);
            var given = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return a.grant(player, held, UUID.randomUUID(), level(1), "b");
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            });
            b.withdraw(player);
            boolean got = b.claim(player).granted();
            boolean done = given.get() == PlayerSessions.Grant.DONE;
            assertEquals(done, got);
            assertEquals(!done, a.holds(player, held));
        }
    }

    @Test
    void anArrivalCountsOnceAndOnlyOnItsServer() throws SQLException {
        PlayerSessions a = open("a").sessions();
        PlayerSessions b = open("b").sessions();
        UUID player = UUID.randomUUID();
        PlayerSessions.Arrival visit = new PlayerSessions.Arrival(false, UUID.randomUUID(), "Host");
        a.sendTo(player, "b", visit, MINUTE);
        assertEquals(visit, b.arrival(player));
        assertEquals(null, b.arrival(player));
        a.sendTo(player, "b", new PlayerSessions.Arrival(true, null, ""), MINUTE);
        assertEquals(null, a.arrival(player), "they ended up somewhere else");
        assertEquals(null, b.arrival(player));
        a.sendTo(player, "b", visit, java.time.Duration.ofMillis(-1));
        assertEquals(null, b.arrival(player));
    }

    @Test
    void anInviteIsKnownOnEveryServerAndTakenOnce() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID player = UUID.randomUUID();
        CoopInvite first = new CoopInvite(player, UUID.randomUUID(), UUID.randomUUID(), "One", 0, false);
        CoopInvite second = new CoopInvite(player, UUID.randomUUID(), UUID.randomUUID(), "Two", 0, false);
        a.putInvite(first, MINUTE);
        a.putInvite(second, MINUTE);
        assertEquals(1, b.openInvites().size());
        CoopInvite taken = b.takeInvite(player);
        assertEquals(second, new CoopInvite(taken.player(), taken.profileId(), taken.inviter(), taken.inviterName(), 0,
                taken.expired()));
        assertEquals(null, a.takeInvite(player));
        a.putInvite(first, java.time.Duration.ofMillis(-1));
        assertEquals(List.of(), b.openInvites());
        assertTrue(b.takeInvite(player).expired());
    }

    @Test
    void aSecondServerWithTheSameIdDoesNotGetThePlayer() throws SQLException {
        PlayerSessions first = open("a").sessions();
        PlayerSessions second = open("a").sessions();
        UUID player = UUID.randomUUID();
        long held = first.claim(player).epoch();
        assertEquals(java.util.Map.of(player, held), first.held());
        assertEquals(java.util.Map.of(), second.held());
        assertFalse(second.claim(player).granted());
        // the same server after a crash: nobody refreshes the row any more
        age(player, SqlStorage.HANDOFF_STALE.toMillis() / 2 + 1_000);
        PlayerSessions.Claim again = second.claim(player);
        assertTrue(again.granted() && again.fresh());
        assertFalse(first.save(player, held, UUID.randomUUID(), level(1)));
    }

    @Test
    void ofTwoTakeOversOnlyTheFirstCounts() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID player = UUID.randomUUID();
        assertEquals(null, a.findTakeOver(player));
        TakeOver first = new TakeOver(player, UUID.randomUUID(), "a",
                java.util.Map.of("ecobits:coins", new TakeOver.Moved("n10.5", false)), java.util.Set.of("ecobits"),
                false);
        TakeOver second = new TakeOver(player, UUID.randomUUID(), "b", java.util.Map.of(), java.util.Set.of(), true);
        assertEquals(first, a.addTakeOver(first));
        assertEquals(first, b.addTakeOver(second));
        TakeOver done = new TakeOver(player, first.profile(), "a", java.util.Map.of("ecobits:coins",
                new TakeOver.Moved("n10.5", false, true)), java.util.Set.of("ecobits", "ecopets"), true);
        b.updateTakeOver(done);
        assertEquals(done, a.findTakeOver(player));
    }

    @Test
    void ecoDataOnItsWayIsReplacedAndDeleted() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        UUID player = UUID.randomUUID();
        assertEquals(null, a.findEcoMove(player));
        EcoMove wanted = new EcoMove(player, UUID.randomUUID(), "a", "a", java.util.Map.of("ecobits:coins",
                new EcoMove.Step(EcoMove.State.WANTED, EcoMove.Mode.ADD, "", "0", "", "")), 5);
        assertTrue(a.saveEcoMove(wanted, null));
        assertFalse(b.saveEcoMove(wanted, null));
        assertEquals(wanted, b.findEcoMove(player));
        EcoMove writing = new EcoMove(player, wanted.profile(), "a", "b", java.util.Map.of("ecobits:coins",
                new EcoMove.Step(EcoMove.State.WRITING, EcoMove.Mode.ADD, "n10.5", "0", "n1", "n11.5")), 6);
        assertTrue(b.saveEcoMove(writing, wanted));
        assertFalse(a.saveEcoMove(wanted, wanted));   // somebody was faster
        assertFalse(a.deleteEcoMove(wanted));
        assertEquals(writing, a.findEcoMove(player));
        assertTrue(a.deleteEcoMove(writing));
        assertEquals(null, b.findEcoMove(player));
    }

    @Test
    void moneyPaidInUnderAReferenceCountsOnce() {
        SqlStorage a = open("a");
        SqlStorage b = open("b");
        String account = "p:" + UUID.randomUUID();
        BankMutation upTo1000 = locked -> {
            double credit = Math.min(700, 1000 - locked.balance());
            return credit <= 0 ? BankOutcome.refuse(locked, null)
                    : BankOutcome.write(locked.withBalance(locked.balance() + credit), "PAID_IN", credit, "test");
        };
        assertEquals(700, a.bankTransactionOnce(account, 1, "other:1", upTo1000).amount());
        BankOutcome again = b.bankTransactionOnce(account, 1, "other:1", upTo1000);
        assertEquals(700, again.amount());
        assertFalse(again.written());
        assertEquals(700, a.getBankAccount(account).balance());
        assertEquals(300, b.bankTransactionOnce(account, 1, "other:2", upTo1000).amount());
        // refused: the reference is still free, and other accounts have their own
        assertEquals(0, a.bankTransactionOnce(account, 1, "other:3", upTo1000).amount());
        a.bankTransaction(account, 1, locked -> BankOutcome.write(locked.withBalance(900), "WITHDRAW", 100, "test"));
        assertEquals(100, a.bankTransactionOnce(account, 1, "other:3", upTo1000).amount());
        assertEquals(700, a.bankTransactionOnce("p:" + UUID.randomUUID(), 1, "other:1", upTo1000).amount());
        assertEquals(1000, b.getBankAccount(account).balance());
    }

    @Test
    void theSameReferenceOnTwoServersAtOnceCountsOnce() throws Exception {
        List<SqlStorage> servers = List.of(open("a"), open("b"));
        String account = "p:" + UUID.randomUUID();
        List<Thread> threads = new ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger written = new java.util.concurrent.atomic.AtomicInteger();
        for (SqlStorage server : servers) {
            Thread thread = new Thread(() -> {
                for (int i = 0; i < 50; i++) {
                    if (server.bankTransactionOnce(account, 1, "other:" + i, locked -> BankOutcome.write(
                            locked.withBalance(locked.balance() + 1), "PAID_IN", 1, "test")).written()) {
                        written.incrementAndGet();
                    }
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(50, written.get());
        assertEquals(50, servers.get(0).getBankAccount(account).balance());
    }
}
