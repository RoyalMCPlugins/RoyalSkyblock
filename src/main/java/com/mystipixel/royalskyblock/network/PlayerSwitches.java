package com.mystipixel.royalskyblock.network;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.PlayerSessions;
import com.mystipixel.royalskyblock.data.ProfileRows;
import com.mystipixel.royalskyblock.data.SqlSettings;
import com.mystipixel.royalskyblock.data.SqlStorage;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.ProfileData;
import com.mystipixel.royalskyblock.profile.ProfileManager;
import com.mystipixel.royalskyblock.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Moves players between servers behind a proxy without losing or copying what they carry ({@code network.enabled}).
 * {@link PlayerSessions} decides which server has a player; this class is what a server does about it.
 *
 * <p>The proxy connects a player to the new server while they are still on the old one, so:
 * <ol>
 * <li>the new server, at login, asks for the player and waits ({@link #login});
 * <li>the old one freezes them, waits until eco has written everything, takes their things off them and saves and lets
 *     go in one transaction ({@link #tick});
 * <li>the new one gets the player, and the proxy ends the old connection, which saves nothing more ({@link #quit}).
 * </ol>
 * If the new server doesn't let them in after all, the old one takes them back.
 */
public final class PlayerSwitches {

    /** How long a login waits for the server the player comes from. Proxies and Paper allow 30 seconds. */
    private static final Duration LOGIN_WAIT = Duration.ofSeconds(10);
    private static final long LOGIN_POLL_MILLIS = 100;
    private static final long REQUEST_POLL_MILLIS = 250;
    private static final Duration HEARTBEAT = Duration.ofSeconds(10);
    // without the database for this long, other servers may soon take this one's players (HANDOFF_STALE)
    private static final Duration CUT_OFF = Duration.ofSeconds(40);
    // two ticks, for what other plugins still do in answer to the last thing the player did
    private static final Duration SETTLE = Duration.ofMillis(100);
    private static final Duration ECO_WAIT = Duration.ofSeconds(3);
    // a login that got the player but never brought them in may be passed on after this
    private static final Duration LOGIN_IDLE = Duration.ofSeconds(15);
    // eco's own database may be down: after this the player is let go without it
    private static final Duration QUIT_ECO_WAIT = Duration.ofMinutes(2);
    // likewise for a save the database refuses although it answers
    private static final Duration SAVE_RETRIES = Duration.ofMinutes(10);
    private static final Duration UNCLAIMED = Duration.ofSeconds(3);
    private static final Duration STILL_HERE = Duration.ofSeconds(30);

    private enum Stage {
        /** Can't do anything any more; still carries everything. */
        FROZEN,
        /** Carries nothing; whether the other server gets them is being decided in the database. */
        LETTING_GO,
        /** The database has everything; nothing is saved from here. */
        GONE
    }

    private static final class Handover {
        final String server;
        final UUID profile;
        final long epoch;
        final long since = System.nanoTime();
        volatile Stage stage = Stage.FROZEN;
        ProfileData data;
        // for whoever waits for a save of what was taken
        final CompletableFuture<Boolean> written = new CompletableFuture<>();
        long goneSince;
        long nextLook;
        volatile boolean looking;
        volatile boolean taken;

        Handover(String server, UUID profile, long epoch) {
            this.server = server;
            this.profile = profile;
            this.epoch = epoch;
        }
    }

    /** @param quits see {@link #quits} */
    private record Login(long epoch, long since, long quits) {
    }

    // an ended session whose last save (null: none) has not reached the database yet
    private static final class Unsaved {
        final long epoch;
        final @Nullable UUID profile;
        final @Nullable ProfileData data;
        final long since = System.nanoTime();
        final CompletableFuture<Boolean> written = new CompletableFuture<>();
        // it may be in the database already, so finding the session ended is no loss
        volatile boolean maybeWritten;

        Unsaved(long epoch, @Nullable UUID profile, @Nullable ProfileData data) {
            this.epoch = epoch;
            this.profile = profile;
            this.data = data;
        }
    }

    private final SwitchHost host;
    private final PlayerSessions sessions;
    private final EcoStore eco;
    private final ScheduledExecutorService worker;
    private final Object[] locks = new Object[64];

    // counts who quit, per lock: a login that began before the player's old connection ended read too early
    private final java.util.concurrent.atomic.AtomicLongArray quits =
            new java.util.concurrent.atomic.AtomicLongArray(locks.length);
    // sessions the database says are here and nobody knows of: the answer to their claim got lost
    private Set<UUID> strays = Set.of();
    private final Map<UUID, Login> logins = new ConcurrentHashMap<>();
    private final Map<UUID, Long> online = new ConcurrentHashMap<>();
    private final Map<UUID, Unsaved> unsaved = new ConcurrentHashMap<>();
    // whose session here is new, so what eco still has of them from before must go
    private final Set<UUID> outdated = ConcurrentHashMap.newKeySet();
    // changed on the main thread only
    private final Map<UUID, Handover> leaving = new ConcurrentHashMap<>();
    private volatile long lastBeat = System.nanoTime();
    private volatile boolean closing;
    private volatile boolean stopped;

    // for tests; use create()
    PlayerSwitches(SwitchHost host, PlayerSessions sessions, EcoStore eco) {
        this.host = host;
        this.sessions = sessions;
        this.eco = eco;
        java.util.Arrays.setAll(locks, i -> new Object());
        this.worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "RoyalSkyblock-Network");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Null, after saying what is missing, when this server isn't set up for it. */
    public static @Nullable PlayerSwitches create(RoyalSkyblockPlugin plugin) {
        List<String> missing = new java.util.ArrayList<>();
        if (!(plugin.storage() instanceof SqlStorage sql) || !sql.shared()) {
            missing.add("storage.type has to be mysql");
        }
        if (!SqlSettings.isMysql(plugin.conf().getString("world.slime-data-source", "file"))) {
            missing.add("world.slime-data-source has to be mysql");
        }
        if (plugin.conf().getString("storage.server-id", "").isBlank()) {
            missing.add("storage.server-id has to be this server's name in the proxy's config");
        }
        EcoStore eco = plugin.eco().isResolverActive()
                ? EcoStore.of(Bukkit.getPluginManager().getPlugin("eco")) : null;
        if (eco == null) {
            missing.add("eco has to be 2026.48 or newer, with profiles.eco-resolver on");
        } else if (!eco.shared()) {
            missing.add("eco's data-handler has to be a database all servers share, not sqlite");
        }
        if (plugin.hasExtension("RoyalGarden") && !plugin.gardensAreShared()) {
            missing.add("RoyalGarden's own config.yml has to have storage.type: mysql (older versions don't have that"
                    + " setting and can't be used here)");
        }
        if (!missing.isEmpty()) {
            plugin.getLogger().severe("network.enabled is on, but players can't change server safely with this setup,"
                    + " so it stays off here: " + String.join("; ", missing) + ".");
            return null;
        }
        return new PlayerSwitches(SwitchHost.of(plugin), ((SqlStorage) plugin.storage()).sessions(), eco);
    }

    public void start() {
        lastBeat = System.nanoTime();
        // after a plugin reload: their sessions ended with it, and what they do since can't be saved
        for (Player player : List.copyOf(Bukkit.getOnlinePlayers())) {
            kick(player.getUniqueId(), "network.session-lost");
        }
        worker.scheduleWithFixedDelay(this::pollRequests, REQUEST_POLL_MILLIS, REQUEST_POLL_MILLIS, TimeUnit.MILLISECONDS);
        worker.scheduleWithFixedDelay(this::beat, 0, HEARTBEAT.toMillis(), TimeUnit.MILLISECONDS);
    }

    public PlayerSessions sessions() {
        return sessions;
    }

    private int stripe(UUID player) {
        return Math.floorMod(player.hashCode(), locks.length);
    }

    private Object lock(UUID player) {
        return locks[stripe(player)];
    }

    private static boolean passed(long since, Duration time) {
        return System.nanoTime() - since > time.toNanos();
    }

    private void onMain(Runnable task) {
        host.onMain(task);
    }

    // --- coming here ---

    /**
     * Gets a player who is logging in, from the server they are on if need be. Null when this server has them now,
     * otherwise why they can't come in. Blocks; off the main thread.
     */
    public @Nullable String login(UUID player) {
        long start = System.nanoTime();
        if (closing || passed(lastBeat, CUT_OFF)) {
            return host.text(new Reason("profile.load-failed"));   // see kickWhenCutOff
        }
        boolean asked = false;
        try {
            while (true) {
                Handover here = leaving.get(player);
                String holder = sessions.serverId();
                if (here == null || here.stage != Stage.LETTING_GO) {   // else it is being decided right now
                    PlayerSessions.Claim claim = claim(player);
                    if (claim.granted()) {
                        return null;
                    }
                    holder = claim.holder();
                    if (!asked) {
                        sessions.request(player, LOGIN_WAIT.plusSeconds(5));
                        asked = true;
                    }
                    String refused = sessions.refusal(player);
                    if (refused != null) {
                        sessions.withdraw(player);
                        return host.text(new Reason("network.refused", "server", holder, "reason", refused));
                    }
                }
                if (passed(start, LOGIN_WAIT)) {
                    if (asked) {
                        sessions.withdraw(player);
                        if (claim(player).granted()) {   // it was granted just before
                            return null;
                        }
                    }
                    host.logger().info("Refused " + player + ": server " + holder + " did not hand them over in time.");
                    return host.text(new Reason("profile.still-saving", "server", holder));
                }
                Thread.sleep(LOGIN_POLL_MILLIS);
            }
        } catch (SQLException e) {
            host.logger().warning("Refused " + player + ": could not check which server has them: " + e.getMessage());
            return host.text(new Reason("profile.load-failed"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return host.text(new Reason("profile.load-failed"));
        }
    }

    private PlayerSessions.Claim claim(UUID player) throws SQLException {
        synchronized (lock(player)) {
            long quitsBefore = quits.get(stripe(player));
            Unsaved last = unsaved.get(player);
            boolean known = last != null || online.containsKey(player);
            if (last != null) {
                // straight back here: written now, and the session goes on instead of ending
                boolean saved = last.data == null || sessions.save(player, last.epoch, last.profile, last.data);
                settled(player, last, saved);
            }
            PlayerSessions.Claim claim = sessions.claim(player);
            if (claim.granted()) {
                if (claim.fresh() || !known) {
                    outdated.add(player);
                }
                logins.put(player, new Login(claim.epoch(), System.nanoTime(), quitsBefore));
            }
            return claim;
        }
    }

    /**
     * Has eco read these profiles of the player again when their session here is new: another server may have
     * changed them. Between the claim and anything that reads them. False when that isn't possible.
     */
    public boolean refresh(UUID player, Iterable<UUID> profiles) {
        if (!outdated.contains(player)) {
            return true;
        }
        host.profiles().forgetFailedSaves(player);
        try {
            for (UUID profile : profiles) {
                // something paid to them here while they were away is written first
                if (!eco.awaitSaved(player, profile, ECO_WAIT)) {
                    host.logger().warning("eco did not finish saving " + player + " in time.");
                    return false;
                }
                eco.forget(player, profile);
            }
            outdated.remove(player);
            return true;
        } catch (ReflectiveOperationException e) {
            host.logger().log(Level.SEVERE, "Could not have eco read a player again", e);
            return false;
        }
    }

    public enum Joined {
        /** This server has the player. */
        YES,
        /** It has them, but what was read at login may be out of date. */
        READ_AGAIN,
        /** Another server has them, or nobody can tell. */
        NO
    }

    /** The player who logged in is in the world. Main thread. */
    public Joined joined(UUID player) {
        Login login = logins.remove(player);
        if (login != null && login.quits() == quits.get(stripe(player))) {
            online.put(player, login.epoch());
            return Joined.YES;
        }
        // an earlier connection of theirs ended after this login, or the login took very long
        try {
            PlayerSessions.Claim claim = claim(player);
            logins.remove(player);
            if (claim.granted()) {
                online.put(player, claim.epoch());
                return Joined.READ_AGAIN;
            }
        } catch (SQLException e) {
            host.logger().warning("Could not check which server has " + player + ": " + e.getMessage());
        }
        return Joined.NO;
    }

    /** The login didn't lead to a join. Any thread. */
    public void loginEnded(UUID player) {
        Login login = logins.remove(player);
        if (login != null && !online.containsKey(player)) {
            end(player, new Unsaved(login.epoch(), null, null));
        }
    }

    // --- being here ---

    /** Whether the player is on their way to another server: they can't do anything here any more. */
    public boolean leaving(UUID player) {
        return leaving.containsKey(player);
    }

    /** Whether the player's things have been taken off them for the hand-over. */
    public boolean handedOver(UUID player) {
        Handover handover = leaving.get(player);
        return handover != null && handover.stage != Stage.FROZEN;
    }

    /** Writes this player's rows for as long as the session they are in now lasts. Main thread. */
    public ProfileRows rows(UUID player) {
        Long epoch = online.get(player);
        return (profile, owner, data) -> {
            try {
                if (epoch != null && sessions.save(player, epoch, profile, data)) {
                    return true;
                }
                host.logger().warning("A save of " + player + " was dropped: this server no longer has them.");
            } catch (SQLException e) {
                host.logger().severe("Could not save profile data " + profile + "/" + owner + ": " + e.getMessage());
            }
            return false;
        };
    }

    /** As {@link #rows}, for the active profile. */
    public Runnable activeProfile(UUID player, UUID profile) {
        Long epoch = online.get(player);
        return () -> {
            try {
                if (epoch == null || !sessions.setActiveProfile(player, epoch, profile)) {
                    host.logger().warning("The profile switch of " + player + " was not stored: this server no"
                            + " longer has them.");
                }
            } catch (SQLException e) {
                host.logger().severe("Could not set active profile for " + player + ": " + e.getMessage());
            }
        };
    }

    private void beat() {
        try {
            long at = System.nanoTime();
            Map<UUID, Long> held = new HashMap<>();
            logins.forEach((player, login) -> held.put(player, login.epoch()));
            unsaved.forEach((player, last) -> held.put(player, last.epoch));
            held.putAll(online);
            Set<UUID> lost = sessions.heartbeat(held);
            lastBeat = at;
            releaseStrays();
            unsaved.forEach(this::finishLater);
            for (UUID player : lost) {
                Long epoch = held.get(player);
                // a player who left meanwhile isn't lost
                if (epoch.equals(online.get(player)) && !sessions.holds(player, epoch)) {
                    onMain(() -> {
                        if (epoch.equals(online.get(player)) && !handedOver(player)) {
                            host.logger().severe("Another server took over " + player + " while this one had no"
                                    + " database; they were kicked, and nothing they did here since is saved.");
                            kick(player, "network.session-lost");
                        }
                    });
                }
            }
        } catch (SQLException e) {
            host.logger().warning("Could not tell the other servers which players are here: " + e.getMessage());
        } catch (RuntimeException e) {
            host.logger().log(Level.SEVERE, "The network heartbeat failed", e);
        }
    }

    private void releaseStrays() throws SQLException {
        Map<UUID, Long> held = sessions.held();
        held.keySet().removeIf(this::known);
        for (UUID player : strays) {
            Long epoch = held.get(player);
            if (epoch == null) {
                continue;
            }
            // seen twice, so not one that is just being claimed or saved
            synchronized (lock(player)) {
                if (!known(player)) {
                    sessions.end(player, epoch, null, null);
                }
            }
        }
        strays = Set.copyOf(held.keySet());
    }

    private boolean known(UUID player) {
        return online.containsKey(player) || logins.containsKey(player) || unsaved.containsKey(player);
    }

    /**
     * Start of a tick: without the database for too long, other servers will count this one as stopped and take its
     * players from their last save. Nobody may go on playing here then. Main thread.
     */
    void kickWhenCutOff() {
        if (online.isEmpty() || !passed(lastBeat, CUT_OFF)) {
            return;
        }
        host.logger().severe("No database for " + CUT_OFF.toSeconds() + " seconds: kicking everyone, so no other"
                + " server lets them in while they play on here. Their last save is kept and written once it is back.");
        for (UUID player : List.copyOf(online.keySet())) {
            kick(player, "network.session-lost");
        }
    }

    private void kick(UUID player, String key) {
        Player here = Bukkit.getPlayer(player);
        if (here != null) {
            here.kick(Text.color(host.text(new Reason(key))));
        }
    }

    // --- going away ---

    private void pollRequests() {
        try {
            // refused after the login was let through (whitelist, server full), which nobody tells: the server they
            // are still on can have them back
            logins.forEach((player, login) -> {
                if (passed(login.since(), LOGIN_IDLE)) {
                    loginEnded(player);
                }
            });
            for (PlayerSessions.Request request : sessions.requests()) {
                if (!leaving.containsKey(request.player())) {
                    onMain(() -> begin(request));
                }
            }
        } catch (SQLException e) {
            // the heartbeat reports a database that stays away
        } catch (RuntimeException e) {
            host.logger().log(Level.SEVERE, "Could not look for players who are changing server", e);
        }
    }

    private void begin(PlayerSessions.Request request) {
        UUID uuid = request.player();
        if (leaving.containsKey(uuid)) {
            return;
        }
        Player player = Bukkit.getPlayer(uuid);
        Long epoch = online.get(uuid);
        if (player == null || epoch == null || logins.containsKey(uuid)) {
            return;                 // quitting, or just coming in
        }
        ProfileManager profiles = host.profiles();
        UUID profile = profiles.loadedActiveProfileId(uuid);
        Reason busy = profile == null ? new Reason("profile.errors.plugin-busy") : profiles.holdBack(player);
        if (busy != null) {
            refuse(request, busy);
            return;
        }
        if (!profiles.tuckAway(player)) {
            refuse(request, new Reason("profile.errors.plugin-busy"));
            return;
        }
        leaving.put(uuid, new Handover(request.server(), profile, epoch));
        host.tell(player, new Reason("network.moving", "server", request.server()));
    }

    private void refuse(PlayerSessions.Request request, Reason why) {
        String text = host.text(why);
        work(() -> sessions.refuse(request, text));
    }

    interface Work {
        void run() throws SQLException;
    }

    void work(Work work) {
        try {
            worker.execute(() -> {
                try {
                    work.run();
                } catch (SQLException e) {
                    host.logger().warning("A step of a server change failed: " + e.getMessage());
                }
            });
        } catch (RejectedExecutionException stopping) {
            // the other server's wait runs out
        }
    }

    /** Main thread, every tick. */
    public void tick() {
        for (Map.Entry<UUID, Handover> entry : leaving.entrySet()) {
            UUID uuid = entry.getKey();
            Handover handover = entry.getValue();
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) {
                continue;           // quit() takes care of it
            }
            switch (handover.stage) {
                case FROZEN -> letGo(player, handover);
                case LETTING_GO -> {
                }
                case GONE -> look(uuid, handover);
            }
        }
    }

    private void letGo(Player player, Handover handover) {
        UUID uuid = player.getUniqueId();
        boolean saved;
        try {
            eco.flush();
            saved = eco.saved(uuid, handover.profile);
        } catch (ReflectiveOperationException e) {
            host.logger().log(Level.SEVERE, "Could not ask eco whether a player is saved", e);
            stay(player, handover);
            return;
        }
        if (!saved || !passed(handover.since, SETTLE) || host.paying(uuid)) {
            if (passed(handover.since, ECO_WAIT)) {
                host.logger().warning(player.getName() + " stays here: eco or a payment did not finish in time.");
                stay(player, handover);
            }
            return;
        }
        ProfileData data = host.profiles().takeAll(player, handover.profile, handover.written);
        if (data == null) {
            stay(player, handover);
            return;
        }
        handover.data = data;
        handover.stage = Stage.LETTING_GO;
        // behind the player's earlier saves, on the same thread
        host.write(() -> {
            PlayerSessions.Grant grant;
            try {
                // a value another thread was just setting
                if (!eco.awaitSaved(uuid, handover.profile, ECO_WAIT)) {
                    onMain(() -> settle(uuid, handover, PlayerSessions.Grant.WITHDRAWN));
                    return;
                }
                if (!host.profiles().writeFailedSaves(uuid)) {
                    onMain(() -> settle(uuid, handover, PlayerSessions.Grant.WITHDRAWN));
                    return;
                }
                synchronized (lock(uuid)) {
                    if (leaving.get(uuid) != handover) {
                        return;     // they quit meanwhile, which saves the same data
                    }
                    grant = sessions.grant(uuid, handover.epoch, handover.profile, data, handover.server);
                }
            } catch (ReflectiveOperationException | SQLException | RuntimeException e) {
                host.logger().warning("Could not tell whether " + uuid + " was handed over; asking again: "
                        + e.getMessage());
                askAgain(uuid, handover);
                return;
            }
            onMain(() -> settle(uuid, handover, grant));
        });
    }

    // the commit's answer got lost: either everything of it happened or nothing
    private void askAgain(UUID uuid, Handover handover) {
        try {
            worker.schedule(() -> {
                if (leaving.get(uuid) != handover) {
                    return;
                }
                try {
                    boolean stillOurs = sessions.holds(uuid, handover.epoch);
                    onMain(() -> settle(uuid, handover, stillOurs ? PlayerSessions.Grant.WITHDRAWN : PlayerSessions.Grant.DONE));
                } catch (SQLException e) {
                    askAgain(uuid, handover);
                }
            }, 1, TimeUnit.SECONDS);
        } catch (RejectedExecutionException stopping) {
            // quit() at shutdown saves them if they are still ours
        }
    }

    private void stay(Player player, Handover handover) {
        leaving.remove(player.getUniqueId());
        refuse(new PlayerSessions.Request(player.getUniqueId(), handover.server), new Reason("profile.errors.plugin-busy"));
        host.tell(player, new Reason("network.stayed"));
    }

    private void settle(UUID uuid, Handover handover, PlayerSessions.Grant grant) {
        Player player = Bukkit.getPlayer(uuid);
        if (leaving.get(uuid) != handover || player == null) {
            return;                 // they quit, which finished it
        }
        handover.written.complete(grant == PlayerSessions.Grant.DONE);
        switch (grant) {
            case DONE -> {
                online.remove(uuid);
                handover.stage = Stage.GONE;
                handover.goneSince = System.nanoTime();
            }
            case WITHDRAWN -> {
                if (player.isDead()) {      // nothing can be given to them; quit() saves what was taken
                    kick(uuid, "network.session-lost");
                    return;
                }
                leaving.remove(uuid);
                host.profiles().giveBack(player, handover.profile, handover.data);
                host.tell(player, new Reason("network.stayed"));
            }
            case NOT_HELD -> {
                online.remove(uuid);
                handover.stage = Stage.GONE;
                handover.goneSince = System.nanoTime();
                kick(uuid, "network.session-lost");
            }
        }
    }

    // The proxy ends this connection as soon as the other server lets the player in. If it doesn't, they are free
    // again and play on here.
    private void look(UUID uuid, Handover handover) {
        if (handover.looking || System.nanoTime() - handover.nextLook < 0) {
            return;
        }
        if (passed(handover.goneSince, STILL_HERE)) {
            kick(uuid, "network.session-lost");
            return;
        }
        handover.looking = true;
        handover.nextLook = System.nanoTime() + Duration.ofMillis(500).toNanos();
        work(() -> {
            try {
                String holder = sessions.holder(uuid);
                // our own: an earlier try to take them back whose answer got lost
                if (holder != null && !holder.equals(sessions.serverId())) {
                    handover.taken = true;
                } else if (handover.taken || passed(handover.goneSince, UNCLAIMED)) {
                    takeBack(uuid, handover);
                }
            } finally {
                handover.looking = false;
            }
        });
    }

    // From the database, as at a login: the other server may have changed something.
    private void takeBack(UUID uuid, Handover handover) throws SQLException {
        if (leaving.get(uuid) != handover || !claim(uuid).granted()) {
            return;
        }
        boolean read = host.profiles().preload(uuid);
        onMain(() -> {
            Player player = Bukkit.getPlayer(uuid);
            if (leaving.get(uuid) != handover || player == null) {
                host.profiles().discardPreload(uuid);
                return;
            }
            if (!read || player.isDead()) {
                host.profiles().discardPreload(uuid);
                kick(uuid, "profile.load-failed");
                return;
            }
            leaving.remove(uuid);
            host.profiles().handleJoin(player);
            host.tell(player, new Reason("network.stayed"));
        });
    }

    /**
     * The player's connection ended: saves them and lets them go, or neither if that has happened. The result is
     * true once their last state is in the database. Main thread.
     *
     * @param capture what they carry now, or null when it may not be saved; asked only when they still have it
     */
    public CompletableFuture<Boolean> quit(UUID player, @Nullable UUID profile,
                                           java.util.function.Supplier<@Nullable ProfileData> capture) {
        quits.incrementAndGet(stripe(player));
        Handover handover = leaving.remove(player);
        Long epoch = online.remove(player);
        // a newer login of theirs has read what is out of date in a moment; joined() starts over
        Login login = logins.remove(player);
        if (epoch == null) {
            if (login != null) {
                end(player, new Unsaved(login.epoch(), null, null));
            }
            return CompletableFuture.completedFuture(handover != null && handover.stage == Stage.GONE);
        }
        Unsaved last;
        if (handover != null && handover.stage == Stage.LETTING_GO) {
            last = new Unsaved(epoch, handover.profile, handover.data);
            last.maybeWritten = true;
            last.written.thenAccept(handover.written::complete);
        } else {
            last = new Unsaved(epoch, profile, profile == null ? null : capture.get());
        }
        end(player, last);
        return last.written;
    }

    private void end(UUID player, Unsaved last) {
        // a login that came to nothing must not replace a save that still waits; that one ends the session too
        if (unsaved.merge(player, last, (old, now) -> old.data != null && now.data == null ? old : now) != last) {
            last.written.complete(false);
            return;
        }
        finishLater(player, last);
    }

    // on the database thread, behind the saves of the same session that still wait there
    private void finishLater(UUID player, Unsaved last) {
        if (!closing) {
            host.write(() -> tryFinish(player, last));
        }
    }

    private void tryFinish(UUID player, Unsaved last) {
        if (closing && !stopped) {
            return;                 // close() does it
        }
        if (unsaved.get(player) != last) {
            return;
        }
        try {
            // the next server reads eco's values as soon as the session ends
            if (last.profile != null && !eco.saved(player, last.profile) && !passed(last.since, QUIT_ECO_WAIT)) {
                if (!stopped) {
                    worker.schedule(() -> finishLater(player, last), 50, TimeUnit.MILLISECONDS);
                    return;
                }
                eco.awaitSaved(player, last.profile, ECO_WAIT);
            }
        } catch (ReflectiveOperationException e) {
            host.logger().log(Level.SEVERE, "Could not ask eco whether a player is saved", e);
        } catch (RejectedExecutionException stopping) {
            return;
        }
        try {
            synchronized (lock(player)) {
                finish(player, last);
            }
        } catch (SQLException e) {
            if (!last.written.isDone()) {
                host.logger().severe("Could not save " + player + " when they left; trying again until it works: "
                        + e.getMessage());
            }
            last.maybeWritten = true;
            last.written.complete(false);
        }
    }

    // with the player's lock
    private void finish(UUID player, Unsaved last) throws SQLException {
        if (unsaved.get(player) != last) {
            return;                 // done already
        }
        if (!host.profiles().writeFailedSaves(player) && !passed(last.since, SAVE_RETRIES)
                && sessions.holds(player, last.epoch)) {
            throw new SQLException("a save of another of their profiles is still missing");
        }
        try {
            settled(player, last, sessions.end(player, last.epoch, last.profile, last.data));
        } catch (SQLException e) {
            if (last.data == null || !passed(last.since, SAVE_RETRIES)) {
                throw e;
            }
            sessions.end(player, last.epoch, null, null);
            unsaved.remove(player, last);
            last.written.complete(false);
            host.logger().log(Level.SEVERE, "Gave up saving " + player + ": the database answers but refuses it. They"
                    + " go on from their save before.", e);
        }
    }

    private void settled(UUID player, Unsaved last, boolean written) {
        unsaved.remove(player, last);
        if (!written && !last.maybeWritten && last.data != null) {
            host.logger().severe("The last save of " + player + " was dropped: another server has them.");
        }
        last.written.complete(last.data != null && (written || last.maybeWritten));
    }

    /** Plugin disable, first of all: from here on sessions end in {@link #close}. */
    public void closing() {
        closing = true;
    }

    /** Plugin disable, once the database thread has finished and everyone online has been through {@link #quit}. */
    public void close() {
        stopped = true;
        worker.shutdownNow();
        logins.keySet().forEach(player -> {
            Login login = logins.remove(player);
            if (login != null) {
                unsaved.putIfAbsent(player, new Unsaved(login.epoch(), null, null));
            }
        });
        unsaved.forEach(this::tryFinish);
        if (!unsaved.isEmpty()) {
            host.logger().severe("These players could not be saved before the server stopped: " + unsaved.keySet());
        }
    }
}
