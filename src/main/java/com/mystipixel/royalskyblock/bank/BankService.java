package com.mystipixel.royalskyblock.bank;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.BankMutation;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.data.BankOutcome;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import com.mystipixel.royalskyblock.hooks.RoyalMayorsHook;
import com.mystipixel.royalskyblock.hooks.VaultHook;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalcommon.storage.DbExecutor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RoyalSkyblock's native bank. Accounts are keyed by an opaque id (personal per-profile or shared
 * coop), with a {@link Player} as the Vault/inventory counterparty. Every mutation is decided on the
 * locked account in one database transaction that also writes its ledger row, and refunds or claws back
 * if a paired step fails. Main thread only.
 *
 * <p>{@code deposit}/{@code withdraw}/{@code upgrade}/{@code claimInterest} run the transaction on the database
 * thread and complete on the main thread with {@code null} on success or the {@link Reason} it failed
 * ({@code bank.result.*} in lang.yml). Completed movements are
 * reported to the {@link BankAuditSink} (EconGuard when installed).
 */
public final class BankService {

    // short enough that an outside edit shows up quickly, long enough to absorb per-tick reads
    private static final long CACHE_TTL_MILLIS = 5_000L;
    // only sweep expired entries once the map is big enough to be worth walking
    private static final int CACHE_SWEEP_AT = 256;
    // a mayor perk may lower the interest rate, but never below half
    static final double MAYOR_INTEREST_MIN = 0.5;
    static final double DEFAULT_MAYOR_INTEREST_MAX = 2.0;
    private static final String MAYOR_INTEREST_KEY = "bank_interest";

    private record Cached(BankAccount account, long expiresAt) {
    }

    private final RoyalSkyblockPlugin plugin;
    private final BankLevelManager levels;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    // accounts whose last read failed, and when to try again: placeholders ask many times a second
    private final Map<String, Long> unreadable = new ConcurrentHashMap<>();
    // accounts a display asked for that are being read
    private final Set<String> peeking = ConcurrentHashMap.newKeySet();
    private final BankAuditReporter audit;
    private VaultHook vault;
    // movements whose transaction ran, waiting for the main thread to finish them (Vault, audit, reply)
    private final Queue<Runnable> finishing = new ConcurrentLinkedQueue<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    // players with a deposit, withdrawal or upgrade running, and how many
    private final Map<UUID, Integer> moving = new ConcurrentHashMap<>();

    public BankService(RoyalSkyblockPlugin plugin, BankLevelManager levels, VaultHook vault) {
        this.plugin = plugin;
        this.levels = levels;
        this.vault = vault;
        this.audit = new BankAuditReporter(plugin.getLogger());
    }

    public void setAuditSink(BankAuditSink sink) {
        audit.setSink(sink);
    }

    public boolean available() {
        return vault != null && vault.isReady() && !levels.isEmpty();
    }

    public BankLevelManager levels() {
        return levels;
    }

    public static String personalId(UUID profile, UUID player) {
        return "p:" + profile + ":" + player;
    }

    public static String coopId(UUID coopProfile) {
        return "c:" + coopProfile;
    }

    /** The profile an account belongs to. */
    static UUID profileOf(String accountId) {
        return UUID.fromString(accountId.split(":")[1]);
    }

    /**
     * The account, from cache when still warm. The balance placeholder is read on every scoreboard
     * refresh, so reads must not hit the database each time. Every write here refreshes the cache, so a
     * hit is current; the short expiry only catches edits made outside this class.
     *
     * @throws StorageException when it could not be read; never an empty account in its place
     */
    public BankAccount account(String id) {
        Cached hit = cache.get(id);
        long now = System.currentTimeMillis();
        if (hit != null && now < hit.expiresAt()) {
            return hit.account();
        }
        Long retryAt = unreadable.get(id);
        if (retryAt != null && now < retryAt) {
            throw new StorageException("Bank account " + id + " could not be read a moment ago", null);
        }
        BankAccount stored;
        try {
            stored = plugin.storage().getBankAccount(id);
        } catch (StorageException e) {
            unreadable.put(id, System.currentTimeMillis() + CACHE_TTL_MILLIS);
            throw e;
        }
        unreadable.remove(id);
        BankAccount result = stored != null ? stored : new BankAccount(id, 0.0, levels.getStartingLevel(), 0L);
        cache.put(id, new Cached(result, now + CACHE_TTL_MILLIS));
        if (cache.size() > CACHE_SWEEP_AT) {
            cache.values().removeIf(entry -> now >= entry.expiresAt());
        }
        return result;
    }

    /**
     * The account as last known here, for displays: never waits for the database. An expired copy is refreshed
     * on the database thread for the next call; null until the first read has come back.
     */
    public @Nullable BankAccount peekAccount(String id) {
        Cached hit = cache.get(id);
        long now = System.currentTimeMillis();
        Long retryAt = unreadable.get(id);
        DbExecutor db = plugin.db();
        if ((hit == null || now >= hit.expiresAt()) && (retryAt == null || now >= retryAt) && db != null
                && peeking.add(id)) {
            // in the queue behind earlier movements and ahead of later ones, so it can't undo what they cached
            db.submit("read bank " + id, () -> account(id)).whenComplete((account, error) -> peeking.remove(id));
        }
        return hit != null ? hit.account() : null;
    }

    /** Whether the account can be read right now. Check it before anything that shows or moves its money. */
    public boolean readable(String id) {
        try {
            account(id);
            return true;
        } catch (StorageException e) {
            return false;
        }
    }

    // One locked movement in the store; the cache is refreshed from what it found or wrote. Vault money moves
    // only after this returns, so a movement is never decided on a stale balance.
    private BankOutcome transactNow(String id, BankMutation work) {
        return settle(id, plugin.storage().bankTransaction(id, levels.getStartingLevel(), work));
    }

    // transactNow on the database thread (the row lock can wait seconds); completes on the main thread
    private CompletableFuture<BankOutcome> transact(String id, BankMutation work) {
        DbExecutor db = plugin.db();
        if (db == null) {
            return CompletableFuture.completedFuture(transactNow(id, work));
        }
        int startingLevel = levels.getStartingLevel();
        CompletableFuture<BankOutcome> done = new CompletableFuture<>();
        inFlight.incrementAndGet();
        db.submit("bank " + id, () -> plugin.storage().bankTransaction(id, startingLevel, work))
                .whenComplete((outcome, error) -> finishOnMain(() -> {
                    inFlight.decrementAndGet();
                    done.complete(settle(id, error != null ? BankOutcome.failure() : outcome));
                }));
        return done;
    }

    private void finishOnMain(Runnable task) {
        finishing.add(task);
        plugin.reloadSafe().next(this::runFinished);
    }

    private void runFinished() {
        Runnable task;
        while ((task = finishing.poll()) != null) {
            task.run();
        }
    }

    /**
     * Waits for movements still in the database queue and finishes them here, so no refund or payout is dropped
     * with the scheduler. Plugin disable, main thread, before players are saved.
     */
    public void finishPending() {
        DbExecutor db = plugin.db();
        if (db != null && inFlight.get() > 0) {
            try {
                db.submit("finish bank movements", () -> {
                }).get(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                plugin.getLogger().warning("Bank movements still running at shutdown: " + e);
            }
        }
        runFinished();
    }

    private BankOutcome settle(String id, BankOutcome outcome) {
        if (outcome.failed()) {
            cache.remove(id);   // unknown DB state, force the next read to go to source
        } else {
            cache.put(id, new Cached(outcome.account(), System.currentTimeMillis() + CACHE_TTL_MILLIS));
        }
        return outcome;
    }

    // the debit landed, the purse refused the money and putting it back failed: it is now in neither place
    private void lostInTransit(String id, Player purse, double amount, String type) {
        plugin.getLogger().severe("Bank " + type + " of " + money(amount) + " from account " + id + " for "
                + purse.getName() + " (" + purse.getUniqueId() + ") was debited, refused by the purse and could not"
                + " be put back: credit it by hand.");
    }

    // the database failed around the commit, so the movement may or may not be saved; nothing is refunded
    private void unconfirmed(String id, Player purse, double amount, String type, String action) {
        plugin.getLogger().severe("Bank " + type + " of " + money(amount) + " on account " + id + " for "
                + purse.getName() + " (" + purse.getUniqueId() + "): the database failed while committing, so it"
                + " is unknown whether it was saved. Nothing was refunded automatically. Check the account's ledger:"
                + " " + action + ".");
    }

    /** Whether a deposit, withdrawal or upgrade of this player's is still running (its money may yet move). */
    public boolean moving(UUID player) {
        return moving.containsKey(player);
    }

    // marks the player as having money in flight until the movement finishes, so their profile can't switch
    // under it (a refund or payout would land in the other profile's purse)
    private <T> CompletableFuture<T> moving(Player purse, CompletableFuture<T> movement) {
        UUID player = purse.getUniqueId();
        moving.merge(player, 1, Integer::sum);
        return movement.whenComplete((result, error) ->
                moving.computeIfPresent(player, (key, count) -> count > 1 ? count - 1 : null));
    }

    /** Drop a cached account, so an external change (an admin edit, a reload) is picked up at once. */
    public void invalidate(String id) {
        if (id == null) {
            cache.clear();
            unreadable.clear();
        } else {
            cache.remove(id);
            unreadable.remove(id);
        }
    }

    public double balance(String id) {
        return round(account(id).balance());
    }

    public List<BankTxn> transactions(String id, int limit) {
        return plugin.storage().getBankTransactions(id, limit);
    }

    public String currencySymbol() {
        return levels.config().getString("settings.currency-symbol", "$");
    }

    public String money(double amount) {
        return currencySymbol() + String.format(Locale.US, "%,.2f", amount);
    }

    /** A deposit's result: why it was refused, or null and how much the account took (it may have had room for less). */
    public record Deposit(Reason refusal, double credited) {
    }

    public CompletableFuture<Deposit> deposit(Player purse, String id, double amount) {
        double[] credited = {0};
        return deposit(purse, id, amount, credited).thenApply(refusal -> new Deposit(refusal, credited[0]));
    }

    private CompletableFuture<Reason> deposit(Player purse, String id, double amount, double[] credited) {
        if (!available()) {
            return refused("unavailable");
        }
        if (!readable(id)) {
            return refused("unreadable");
        }
        amount = round(amount);
        double min = levels.config().getDouble("settings.min-transaction", 0.01);
        if (amount < min) {
            return refused("amount.too-small", "amount", money(min));
        }
        // a first look from the cache, so a full bank never touches the purse; the transaction decides
        BankAccount seen = account(id);
        BankLevel seenLevel = levels.effectiveLevel(seen.level());
        double charge = round(Math.min(amount, seenLevel.maxBalance() - seen.balance()));
        if (charge <= 0.0) {
            return refused("account.deposit.bank-full");
        }
        if (!vault.has(purse, charge)) {
            return refused("account.deposit.not-enough-money");
        }
        if (!vault.withdraw(purse, charge)) {
            return refused("deposit-failed");
        }
        String note = note("account-deposit", "player", purse.getName());
        long now = Instant.now().getEpochSecond();
        return moving(purse, transact(id, locked -> {
            BankLevel level = levels.effectiveLevel(locked.level());
            double credit = round(Math.min(charge, level.maxBalance() - locked.balance()));
            if (credit <= 0.0) {
                return BankOutcome.refuse(locked, result("account.deposit.bank-full"));
            }
            double principal = round(locked.balance() + credit);
            BankAccount updated = locked.withBalance(principal);
            if (locked.lastInterest() <= 0) {
                // First money in starts the interest clock, so a new account (or new profile) can't deposit and
                // claim at once. The floor starts at this deposit so a normal first period still earns.
                updated = updated.withLastInterest(now).withInterestFloor(principal);
            }
            return BankOutcome.write(updated, "DEPOSIT", credit, note);
        }).thenApply(outcome -> {
            if (outcome.uncertain()) {
                // it may have been credited: a refund on top could make the money twice
                unconfirmed(id, purse, charge, "DEPOSIT", "the purse was charged; credit it back by hand only if"
                        + " the ledger has no matching DEPOSIT row");
                return result("account.deposit.unconfirmed");
            }
            if (outcome.failed()) {
                vault.deposit(purse, charge);
                return result("account.deposit.refunded");
            }
            if (!outcome.written()) {
                vault.deposit(purse, charge);
                return outcome.refusal();
            }
            double unused = round(charge - outcome.amount());
            if (unused > 0) {
                vault.deposit(purse, unused);   // the bank filled up elsewhere meanwhile
            }
            credited[0] = outcome.amount();
            audit.deposited(id, purse.getUniqueId(), purse.getName(), outcome.amount(), outcome.account().balance());
            return null;
        }));
    }

    /**
     * Empty an account into {@code purse}: the payout a member gets from their personal account on a
     * coop they left. Returns the amount paid (0 if empty), or -1 if the bank can't pay right now (no
     * economy, or the ledger write failed), in which case nothing moved.
     */
    public double payOutAll(Player purse, String id, String note) {
        return payOutAll(purse, id, note, purse.getUniqueId(), purse.getName());
    }

    /** As above, for an account that belonged to {@code owner}. */
    public double payOutAll(Player purse, String id, String note, UUID owner, @Nullable String ownerName) {
        invalidate(id);   // an old or failed read must not settle the payout as "nothing to pay"
        if (!readable(id)) {
            return -1;
        }
        if (account(id).balance() <= 0) {
            return 0;
        }
        if (!available()) {
            return -1;
        }
        // read before the write: after an unknown outcome the cached balance can't be trusted for the log line
        double before = account(id).balance();
        // Ledger first: if the deposit then fails the money is lost to the economy, but it can never be
        // paid twice, which is the failure that would matter on a retry.
        BankOutcome outcome = transactNow(id, locked -> {
            double amount = round(locked.balance());
            return amount <= 0 ? BankOutcome.refuse(locked, null)
                    : BankOutcome.write(locked.withBalance(0.0), "PAYOUT", amount, note);
        });
        if (outcome.failed()) {
            if (outcome.uncertain()) {
                unconfirmed(id, purse, before, "PAYOUT", "if the ledger has a matching PAYOUT row,"
                        + " pay it into their purse by hand");
            }
            return -1;
        }
        if (!outcome.written()) {
            return 0;
        }
        double amount = outcome.amount();
        if (!vault.deposit(purse, amount)) {
            // The purse refused it: put it back so the payout stays owed rather than vanishing.
            String reverted = note("purse-refused", "note", note);
            BankOutcome back = transactNow(id, locked -> BankOutcome.write(
                    locked.withBalance(round(locked.balance() + amount)), "PAYOUT_REVERTED", amount, reverted));
            if (back.failed()) {
                lostInTransit(id, purse, amount, "PAYOUT");
            }
            return -1;
        }
        reportPayout(purse, amount, owner, ownerName, profileOf(id));
        return amount;
    }

    /**
     * Move the purse {@code owner} had on {@code from}, a profile they are no longer on, to {@code to}. Only an economy with a
     * purse per profile has one; with any other the player still has all their money. Returns the amount
     * moved, or -1 if it couldn't be moved (it is still where it was).
     */
    public double payOutPurse(Player to, UUID from, UUID owner, @Nullable String ownerName) {
        if (pursesUnreachable()) {
            return -1;
        }
        if (vault == null || !vault.isReady() || !vault.perProfile()) {
            return 0;
        }
        UUID shadow = EcoProfileBridge.shadowUuid(owner, from);
        double[] moved = {-1};
        plugin.eco().transiently(shadow, () -> moved[0] = movePurse(to, Bukkit.getOfflinePlayer(shadow)));
        if (moved[0] > 0) {
            reportPayout(to, moved[0], owner, ownerName, from);
        }
        return moved[0];
    }

    // their own money back is not income; someone else's is
    private void reportPayout(Player to, double amount, UUID owner, @Nullable String ownerName, UUID from) {
        UUID now = plugin.profiles().loadedActiveProfileId(to.getUniqueId());
        if (owner.equals(to.getUniqueId())) {
            audit.paidOut(to.getUniqueId(), to.getName(), amount, now);
        } else {
            audit.claimed(to.getUniqueId(), to.getName(), amount, owner, ownerName, now, from);
        }
    }

    /** Whether the purses of former coop profiles can't be read now; settle nothing that includes one until then. */
    public boolean pursesUnreachable() {
        return vault != null && vault.pursesUnreachable();
    }

    private double movePurse(Player to, OfflinePlayer from) {
        double amount = takePurse(from);
        if (amount <= 0) {
            return amount;
        }
        if (!vault.deposit(to, amount)) {
            if (!vault.deposit(from, amount)) {
                plugin.getLogger().severe("The purse of " + money(amount) + " from a former coop profile was refused by "
                        + to.getName() + "'s purse (" + to.getUniqueId() + ") and could not be put back: credit it by hand.");
            }
            return -1;
        }
        return amount;
    }

    // Empties a purse and returns what was in it, or -1 if the economy refused. Whole cents only: a balance
    // kept with more digits than a double holds reads slightly high, and asking for that much is refused.
    private double takePurse(OfflinePlayer purse) {
        double balance = vault.balance(purse);
        if (!Double.isFinite(balance) || balance <= 0) {
            return 0;
        }
        double amount = BigDecimal.valueOf(balance).setScale(2, RoundingMode.DOWN).doubleValue();
        if (amount <= 0) {
            return 0;
        }
        if (vault.withdraw(purse, amount)) {
            return amount;
        }
        double less = Math.nextDown(amount);
        if (vault.withdraw(purse, less)) {
            return less;
        }
        plugin.getLogger().warning("The economy refused to empty the purse of former coop profile " + purse.getUniqueId()
                + " (" + money(amount) + "); it stays there and is tried again.");
        return -1;
    }

    /** Delete the savings and the purse a former coop member left behind and nobody claimed. */
    public void discard(String id, UUID shadow) {
        if (!readable(id) || account(id).balance() > 0) {
            String note = note("forfeit-expired");
            BankOutcome outcome = transactNow(id, locked -> locked.balance() <= 0 ? BankOutcome.refuse(locked, null)
                    : BankOutcome.write(locked.withBalance(0.0), "FORFEIT_EXPIRED", round(locked.balance()), note));
            if (outcome.failed()) {
                plugin.getLogger().warning("Could not empty the bank account " + id + " a former coop member left behind.");
            }
        }
        if (vault != null && vault.isReady() && vault.perProfile()) {
            plugin.eco().transiently(shadow, () -> takePurse(Bukkit.getOfflinePlayer(shadow)));
        }
    }

    /** What {@link #setBalance} did; {@code uncertain} when it is unknown whether it was written. */
    public record StaffChange(boolean written, boolean uncertain, double before, double after) {
    }

    /**
     * Staff: put an account at exactly {@code amount}, whatever its cap. Written to the ledger and the audit log.
     * Completes on the main thread.
     */
    public CompletableFuture<StaffChange> setBalance(String id, UUID holder, String holderName, double amount, String staff) {
        double wanted = round(amount);
        String note = note("admin-set", "player", staff);
        long now = Instant.now().getEpochSecond();
        double[] before = {0};
        return transact(id, locked -> {
            before[0] = round(locked.balance());
            BankAccount updated = locked.withBalance(wanted);
            if (locked.lastInterest() <= 0 && wanted > 0) {
                updated = updated.withLastInterest(now).withInterestFloor(wanted);   // as a first deposit does
            }
            return BankOutcome.write(updated, "ADMIN_SET", round(Math.abs(wanted - before[0])), note);
        }).thenApply(outcome -> {
            if (outcome.uncertain()) {
                plugin.getLogger().severe("Bank ADMIN_SET to " + wanted + " on account " + id + " by " + staff
                        + ": the database failed while committing, so it is unknown whether it was saved. Check the"
                        + " account's ledger before setting it again.");
            }
            if (!outcome.written()) {
                return new StaffChange(false, outcome.uncertain(), 0, 0);
            }
            audit.setByStaff(id, holder, holderName, round(wanted - before[0]), wanted);
            return new StaffChange(true, false, before[0], wanted);
        });
    }

    /**
     * Pays money another plugin holds into {@code player}'s own account on a profile, at most once per reference.
     * Completes on the main thread with what has been credited under the reference, now or earlier; 0 when nothing
     * fits or the player isn't on the profile; -1 when it can't be said right now.
     */
    public CompletableFuture<Double> payIn(UUID player, UUID profileId, double amount, String reference,
                                           String source) {
        CompletableFuture<Double> result = new CompletableFuture<>();
        DbExecutor db = plugin.db();
        if (db == null || !available()) {
            result.complete(-1.0);
            return result;
        }
        String id = personalId(profileId, player);
        double wanted = roundDown(amount);
        String note = note("paid-in", "source", source);
        long now = Instant.now().getEpochSecond();
        int startingLevel = levels.getStartingLevel();
        inFlight.incrementAndGet();
        db.submit("pay into bank " + id, () -> {
            if (plugin.profiles().isDeleting(profileId)) {
                return BankOutcome.failure();   // gone in a moment, or still there if that fails
            }
            Profile profile = plugin.storage().findProfile(profileId);
            boolean member = profile != null && profile.isMember(player);
            return plugin.storage().bankTransactionOnce(id, startingLevel, reference, locked -> {
                double room = levels.effectiveLevel(locked.level()).maxBalance() - locked.balance();
                double credit = member ? roundDown(Math.min(wanted, room)) : 0;
                if (credit <= 0) {
                    return BankOutcome.refuse(locked, result("account.deposit.bank-full"));
                }
                double after = round(locked.balance() + credit);
                BankAccount updated = locked.withBalance(after);
                if (locked.lastInterest() <= 0) {
                    updated = updated.withLastInterest(now).withInterestFloor(after);   // as a first deposit does
                }
                return BankOutcome.write(updated, "PAID_IN", credit, note);
            });
        }).whenComplete((outcome, error) -> finishOnMain(() -> {
            inFlight.decrementAndGet();
            BankOutcome settled = settle(id, error != null ? BankOutcome.failure() : outcome);
            result.complete(settled.failed() ? -1.0 : settled.amount());
        }));
        return result;
    }

    public CompletableFuture<Reason> withdraw(Player purse, String id, double amount) {
        if (!available()) {
            return refused("unavailable");
        }
        if (!readable(id)) {
            return refused("unreadable");
        }
        double wanted = round(amount);
        double min = levels.config().getDouble("settings.min-transaction", 0.01);
        if (wanted < min) {
            return refused("amount.too-small", "amount", money(min));
        }
        if (account(id).balance() < wanted) {
            return refused("account.withdraw.not-enough-money");
        }
        // Debit first, against the locked balance, then pay the purse: two servers withdrawing at once can't
        // both be paid from the same money. A purse that refuses gets the debit put back.
        String note = note("account-withdraw", "player", purse.getName());
        return moving(purse, transact(id, locked -> locked.balance() < wanted
                ? BankOutcome.refuse(locked, result("account.withdraw.not-enough-money"))
                : BankOutcome.write(locked.withBalance(round(locked.balance() - wanted)), "WITHDRAW", wanted, note))
                .<Reason>thenCompose(outcome -> {
                    if (outcome.uncertain()) {
                        unconfirmed(id, purse, wanted, "WITHDRAW", "if the ledger has a matching WITHDRAW row, pay"
                                + " it into their purse by hand");
                        return refused("withdraw.unconfirmed");
                    }
                    if (outcome.failed()) {
                        return refused("withdraw.reverted");
                    }
                    if (!outcome.written()) {
                        return CompletableFuture.completedFuture(outcome.refusal());
                    }
                    if (!vault.deposit(purse, wanted)) {
                        String reverted = note("withdraw-reverted", "player", purse.getName());
                        return transact(id, locked -> BankOutcome.write(locked.withBalance(
                                round(locked.balance() + wanted)), "WITHDRAW_REVERTED", wanted, reverted))
                                .thenApply(back -> {
                                    if (back.failed()) {
                                        lostInTransit(id, purse, wanted, "WITHDRAW");
                                    }
                                    return result("purse-full");
                                });
                    }
                    audit.withdrew(id, purse.getUniqueId(), purse.getName(), wanted,
                            round(outcome.account().balance() + wanted));
                    return CompletableFuture.<Reason>completedFuture(null);
                }));
    }

    public CompletableFuture<Reason> upgrade(Player purse, String id) {
        if (!available()) {
            return refused("unavailable");
        }
        if (!readable(id)) {
            return refused("unreadable");
        }
        BankAccount account = account(id);
        BankLevel next = levels.getNextLevel(account.level()).orElse(null);
        if (next == null) {
            return refused("account.upgrade.max-level");
        }
        if (!vault.has(purse, next.upgradeMoneyCost())) {
            return refused("account.upgrade.not-enough-money", "cost", money(next.upgradeMoneyCost()));
        }
        List<String> missing = missingItems(purse, next.itemRequirements());
        if (!missing.isEmpty()) {
            return refused("upgrade.missing-items", "items",
                    String.join(plugin.messages().raw("bank.result.format.item-separator"), missing));
        }
        if (!vault.withdraw(purse, next.upgradeMoneyCost())) {
            return refused("upgrade-payment-failed");
        }
        // items are taken now, not after: the player could log out (their inventory already saved) before it ends
        List<ItemStack> taken = removeItems(purse, next.itemRequirements());
        UUID profile = plugin.profiles().getActiveProfileId(purse.getUniqueId());
        String note = note("upgrade", "level", next.name());
        return moving(purse, transact(id, locked -> {
            BankLevel now = levels.getNextLevel(locked.level()).orElse(null);
            // upgraded elsewhere meanwhile: this purchase was for a level it no longer leads to
            if (now == null || now.level() != next.level()) {
                return BankOutcome.refuse(locked, result("upgrade.refunded"));
            }
            return BankOutcome.write(locked.withLevel(next.level()), "UPGRADE", next.upgradeMoneyCost(), note);
        }).thenApply(outcome -> {
            if (outcome.uncertain()) {
                // it may have been upgraded: a refund on top would make the upgrade free
                unconfirmed(id, purse, next.upgradeMoneyCost(), "UPGRADE", "the cost and items " + taken
                        + " were taken; give them back by hand only if the ledger has no matching UPGRADE row");
                return result("upgrade.unconfirmed");
            }
            if (!outcome.written()) {
                vault.deposit(purse, next.upgradeMoneyCost());
                giveBack(purse, profile, taken);
                return outcome.failed() ? result("upgrade.refunded") : outcome.refusal();
            }
            audit.upgraded(id, purse.getUniqueId(), purse.getName(), next.upgradeMoneyCost(),
                    outcome.account().balance());
            return null;
        }));
    }

    // the items of a refused upgrade; whatever no longer fits is dropped at the player's feet
    private void giveBack(Player player, @Nullable UUID profile, List<ItemStack> items) {
        if (items.isEmpty()) {
            return;
        }
        // a switched profile has its own inventory, so the items must not land in that one
        if (!player.isOnline() || !Objects.equals(profile, plugin.profiles().getActiveProfileId(player.getUniqueId()))) {
            plugin.getLogger().severe("A bank upgrade for " + player.getName() + " (" + player.getUniqueId()
                    + ") was refused after they logged out or switched profile; give back by hand: " + items);
            return;
        }
        for (ItemStack left : player.getInventory().addItem(items.toArray(new ItemStack[0])).values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
    }

    public long interestSecondsRemaining(String id) {
        return interestSecondsRemaining(account(id));
    }

    public long interestSecondsRemaining(BankAccount account) {
        long cooldown = levels.config().getLong("settings.interest-cooldown-hours", 24) * 3600L;
        long lastInterest = account.lastInterest();
        if (lastInterest <= 0) {
            // Clock not started: an account funded before first deposits started it. Let it claim once,
            // which then starts its clock.
            return 0;
        }
        long next = lastInterest + cooldown;
        long now = Instant.now().getEpochSecond();
        return now >= next ? 0 : next - now;
    }

    /** Pay accrued interest into the account (capped at the level max). Returns null on success/no-op. */
    public CompletableFuture<Reason> claimInterest(Player claimer, String id) {
        if (!available()) {
            return refused("interest-unavailable");
        }
        if (!readable(id)) {
            return refused("unreadable");
        }
        if (interestSecondsRemaining(id) > 0) {
            return refused("interest-not-ready");
        }
        long cooldown = levels.config().getLong("settings.interest-cooldown-hours", 24) * 3600L;
        long now = Instant.now().getEpochSecond();
        String note = note("interest");
        // read here on the main thread; the claim runs on the database thread
        double rateMultiplier = interestMultiplier();
        // the cooldown is checked again on the locked row, so two servers can't both pay one period
        return transact(id, locked -> {
            if (locked.lastInterest() > 0 && now < locked.lastInterest() + cooldown) {
                return BankOutcome.refuse(locked, result("interest-not-ready"));
            }
            BankLevel level = levels.effectiveLevel(locked.level());
            // On the lowest balance held since the last claim, not the balance now (see BankAccount).
            double interest = round(calculateInterest(locked.interestBase(), level, rateMultiplier));
            if (interest <= 0) {
                return BankOutcome.refuse(locked, result("no-interest"));
            }
            double newBalance = round(Math.min(locked.balance() + interest, level.maxBalance()));
            double paid = round(newBalance - locked.balance());
            if (paid <= 0) {
                return BankOutcome.refuse(locked, result("interest-full"));
            }
            BankAccount updated = locked.withBalance(newBalance).withLastInterest(now).withInterestFloor(newBalance);
            return BankOutcome.write(updated, "INTEREST", paid, note);
        }).thenApply(outcome -> {
            if (outcome.failed()) {
                return result("interest.not-saved");
            }
            if (!outcome.written()) {
                return outcome.refusal();
            }
            audit.interest(id, claimer.getUniqueId(), claimer.getName(), outcome.amount(), outcome.account().balance());
            return null;
        });
    }

    // uses the current mayor multiplier, so call it on the main thread
    public double calculateInterest(double balance, BankLevel level) {
        return calculateInterest(balance, level, interestMultiplier());
    }

    // rateMultiplier scales every tranche's rate; max-interest still caps the result
    static double calculateInterest(double balance, BankLevel level, double rateMultiplier) {
        double interest = 0.0;
        for (InterestTranche tranche : level.interestTranches()) {
            interest += tranche.calculate(balance);
        }
        interest *= rateMultiplier;
        double cap = level.maxInterest() < 0.0 ? Double.MAX_VALUE : level.maxInterest();
        return Math.min(interest, cap);
    }

    /** The sitting mayor's interest multiplier, 1.0 without RoyalMayors. Main thread. */
    public double interestMultiplier() {
        double max = levels.config().getDouble("interest.mayor-multiplier-max", DEFAULT_MAYOR_INTEREST_MAX);
        return clampInterestMultiplier(plugin.mayors().serverMultiplier(MAYOR_INTEREST_KEY), max);
    }

    static double clampInterestMultiplier(double raw, double configuredMax) {
        double max = Double.isFinite(configuredMax) ? Math.max(1.0, configuredMax) : DEFAULT_MAYOR_INTEREST_MAX;
        return RoyalMayorsHook.clamp(raw, MAYOR_INTEREST_MIN, max);
    }

    private List<String> missingItems(Player player, List<ItemRequirement> requirements) {
        List<String> missing = new ArrayList<>();
        for (ItemRequirement req : requirements) {
            int have = countItems(player, req);
            if (have < req.amount()) {
                missing.add(plugin.messages().raw("bank.result.format.item-have",
                        "have", String.valueOf(have), "item", req.displayName()));
            }
        }
        return missing;
    }

    private int countItems(Player player, ItemRequirement req) {
        int count = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (matches(item, req)) {
                count += item.getAmount();
            }
        }
        return count;
    }

    // what was taken, so it can be given back
    private List<ItemStack> removeItems(Player player, List<ItemRequirement> requirements) {
        List<ItemStack> taken = new ArrayList<>();
        for (ItemRequirement req : requirements) {
            int remaining = req.amount();
            ItemStack[] contents = player.getInventory().getContents();
            for (int i = 0; i < contents.length && remaining > 0; i++) {
                if (!matches(contents[i], req)) {
                    continue;
                }
                int take = Math.min(contents[i].getAmount(), remaining);
                ItemStack part = contents[i].clone();
                part.setAmount(take);
                taken.add(part);
                contents[i].setAmount(contents[i].getAmount() - take);
                remaining -= take;
                if (contents[i].getAmount() <= 0) {
                    contents[i] = null;
                }
            }
            player.getInventory().setContents(contents);
        }
        return taken;
    }

    private boolean matches(ItemStack item, ItemRequirement req) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        if (req.type() == RequirementType.VANILLA) {
            return item.getType() == req.material() && !hasEcoTag(item);
        }
        return matchesEcoItem(item, req.customItemId());
    }

    private boolean hasEcoTag(ItemStack item) {
        if (!item.hasItemMeta()) {
            return false;
        }
        PersistentDataContainer c = item.getItemMeta().getPersistentDataContainer();
        return c.has(new NamespacedKey("ecoitems", "item"), PersistentDataType.STRING)
                || c.has(new NamespacedKey("ecoweapons", "weapon"), PersistentDataType.STRING);
    }

    private boolean matchesEcoItem(ItemStack item, String customItemId) {
        if (!item.hasItemMeta() || customItemId == null) {
            return false;
        }
        String normalized = customItemId.toLowerCase(Locale.ROOT);
        String[] parts = normalized.split(":", 2);
        String namespace = parts.length == 2 ? parts[0] : "ecoitems";
        String wanted = parts.length == 2 ? parts[1] : normalized;
        PersistentDataContainer c = item.getItemMeta().getPersistentDataContainer();
        String value = c.get(new NamespacedKey(namespace, "item"), PersistentDataType.STRING);
        if (value == null && namespace.equals("ecoitems")) {
            value = c.get(new NamespacedKey("ecoweapons", "weapon"), PersistentDataType.STRING);
        }
        if (value == null) {
            return false;
        }
        String v = value.toLowerCase(Locale.ROOT);
        return v.equals(wanted) || v.equals(namespace + ":" + wanted);
    }

    private static Reason result(String key, String... placeholders) {
        return new Reason("bank.result." + key, placeholders);
    }

    private static CompletableFuture<Reason> refused(String key, String... placeholders) {
        return CompletableFuture.completedFuture(result(key, placeholders));
    }

    // the ledger note saved with an entry, from bank.notes.<key>
    private String note(String key, String... placeholders) {
        return plugin.messages().raw("bank.notes." + key, placeholders);
    }

    // for money that is given: never more than there was
    private double roundDown(double value) {
        double rounded = round(value);
        return rounded <= value ? rounded : round(rounded - Math.pow(10, -decimals()));
    }

    private double round(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return BigDecimal.valueOf(value).setScale(decimals(), RoundingMode.HALF_UP).doubleValue();
    }

    private int decimals() {
        return Math.max(0, Math.min(6, levels.config().getInt("settings.decimal-places", 2)));
    }
}
