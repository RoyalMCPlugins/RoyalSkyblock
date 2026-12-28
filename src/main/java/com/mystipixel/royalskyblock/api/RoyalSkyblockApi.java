package com.mystipixel.royalskyblock.api;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.listener.ForeignItemListener;
import com.mystipixel.royalskyblock.listener.ProtectionListener;
import com.mystipixel.royalskyblock.profile.Profile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Static entry points for other plugins. Parameters and return values are JDK types only, so a plugin
 * with no build dependency on RoyalSkyblock can call them by reflection (see the README).
 */
public final class RoyalSkyblockApi {

    private RoyalSkyblockApi() {
    }

    /**
     * Save the player's active profile state (inventory, ender chest, XP, health, hunger, eco progression)
     * now instead of waiting for the next autosave or quit, for example after a completed trade. The state
     * is captured on the main thread and written on the storage thread, and never lands over a later save
     * of the same profile. Several calls in one tick share a save on the next tick. After 40 saves in quick
     * succession a player gets one a second, holding the newest state, so a caller cannot flood the database.
     *
     * <p>Safe from any thread: off the main thread the save is handed to the main thread.
     *
     * @return true if a save was started or queued; false if RoyalSkyblock is not enabled, or (on the main
     *         thread) the player is offline or has no loaded profile
     */
    public static boolean savePlayerNow(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null) {
            return false;
        }
        if (!Bukkit.isPrimaryThread()) {
            plugin.profiles().onNextTick(() -> savePlayerNow(player));
            return true;
        }
        Player online = Bukkit.getPlayer(player);
        return online != null && plugin.profiles().requestSave(online);
    }

    /**
     * As {@link #savePlayerNow}, for callers that hold something back until the save is in the store (trade
     * escrow). Completes on the main thread with true once a row that includes the player's state as it was
     * at the call has been written, and with false when the write failed, the player is offline or has no
     * loaded profile, or RoyalSkyblock is not enabled. Calls close together share one write, and
     * a player who quits first is answered by their quit save. Never completes exceptionally.
     *
     * <p>Call on the main thread right after the change. Off the main thread the state is captured when the
     * call reaches the main thread.
     */
    public static CompletableFuture<Boolean> savePlayerNowAsync(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!Bukkit.isPrimaryThread()) {
            CompletableFuture<Boolean> result = new CompletableFuture<>();
            plugin.profiles().onNextTick(() -> savePlayerNowAsync(player)
                    .whenComplete((ok, error) -> result.complete(Boolean.TRUE.equals(ok))));
            return result;
        }
        Player online = Bukkit.getPlayer(player);
        if (online == null) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return plugin.profiles().requestSaveTracked(online);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Keep a small value with the player's active profile, in the same database row as its inventory. It is written
     * by the profile's next save, never apart from it, so after a crash the note always matches the items that
     * were stored with it. A plugin that hands out items can set a note in the same tick and later tell whether the
     * inventory it finds already holds them. Every profile has its own notes; they are gone when it is deleted.
     *
     * <p>Main thread, in the same tick as the inventory change it belongs to. Saves nothing by itself: ask for a
     * save with {@link #savePlayerNowAsync}.
     *
     * @param key   yours alone, for example {@code yourplugin:thing}: up to 64 of {@code a-z 0-9 _ . : -}
     * @param value one line, up to 8192 characters; null or blank removes the note
     * @return false if it was not kept: nothing is loaded for the player, or the key or value does not fit
     */
    public static boolean setProfileNote(UUID player, String key, String value) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        return plugin != null && player != null && plugin.profiles().setNote(player, key, value);
    }

    /**
     * A note of the player's active profile, as last set or as it was stored with the inventory they were given.
     * Blank if there is none; null when no profile is loaded for them here. From {@code ProfileSwitchEvent} on.
     */
    public static String profileNote(UUID player, String key) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        return plugin == null || player == null || key == null ? null : plugin.profiles().note(player, key);
    }

    /**
     * A note of any of the player's profiles, read from the database: for the active one that is the last saved
     * note, not one set since. Blank if there is none, null if nothing is saved for the player on that profile.
     *
     * <p>Completes on the storage thread, so go back to the main thread yourself. Completes exceptionally when it
     * can't be read, also when a newer save of that profile has not reached the database: ask again later. Only
     * ask for a player who is online on this server.
     */
    public static CompletableFuture<String> profileNoteOf(UUID player, UUID profile, String key) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null || profile == null || key == null) {
            return CompletableFuture.failedFuture(new IllegalStateException(plugin == null
                    ? "RoyalSkyblock is not enabled" : "A player, a profile and a key are needed"));
        }
        return plugin.profiles().storedNote(player, profile, key);
    }

    /**
     * Have RoyalSkyblock enforce a gamemode's {@code blocked-features} on another plugin's event. Fire the
     * event wherever the feature starts (command, menu button, API method, accepting a request), register
     * its class here once when your plugin enables, and do nothing when it comes back cancelled:
     * RoyalSkyblock tells the player why.
     *
     * <p>The class must implement {@code Cancellable} and have a public {@code Player getPlayer()} (the one
     * acting). Optional: {@code Player getOtherPlayer()} or {@code UUID getOtherPlayerId()} for a second
     * party, checked while online, and {@code String getFeature()} to name the feature per event
     * ({@code auctions.bid}). The event is cancelled at LOW priority when either player's active profile
     * blocks the feature.
     *
     * @param feature lower-case name, for example {@code trade}, {@code auctions}, {@code bazaar}
     * @return false if RoyalSkyblock is not enabled or the class does not fit
     */
    public static boolean gate(Class<? extends Event> eventType, String feature) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        return plugin != null && plugin.featureGate().register(eventType, feature);
    }

    /**
     * Whether the player's active profile blocks {@code feature} (see {@link #gate}): true for
     * {@code trade} on an Ironman profile with the shipped rules. Also true while the player's profile is
     * still loading, when the answer isn't known yet: check again on {@link ProfileSwitchEvent}. False when
     * RoyalSkyblock is not enabled, the player is offline, or they hold
     * {@code royalskyblock.gamemode.bypass}. Sends no message. Never blocks.
     */
    public static boolean featureBlocked(UUID player, String feature) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        Player online = plugin == null || player == null || feature == null ? null : Bukkit.getPlayer(player);
        return online != null && plugin.featureGate().blocked(online, feature);
    }

    /**
     * Whether the player may act as a member (build, open containers, pick up, use minions) in the named
     * world right now: true when it is not an island world, when the island belongs to the player's active
     * profile and their role there may build, and for holders of {@code royalskyblock.bypass}. A coop member
     * who is on another of their profiles is a visitor, and so is a player the island only trusts
     * ({@code /is trust}): they may build there, but nothing else treats them as a member. False for offline players on an island world.
     * Never blocks.
     */
    public static boolean hasIslandRights(UUID player, String worldName) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null || worldName == null) {
            return true;   // RoyalSkyblock governs nothing
        }
        World world = Bukkit.getWorld(worldName);
        Island island = plugin.islands().getIslandByWorld(world);
        if (island == null) {
            return true;
        }
        Player online = Bukkit.getPlayer(player);
        if (online == null) {
            return false;
        }
        return online.hasPermission("royalskyblock.bypass") || plugin.profiles().actingRole(player, island).canBuild();
    }

    /**
     * Every profile the player owns or is a member of, oldest first, whether they are online or not. A profile
     * that is being deleted is left out, and is back if the delete fails. Read on the storage thread; the result
     * completes on that thread, exceptionally if the store cannot be read.
     * For migrations and admin tools, not for frequent use.
     */
    public static CompletableFuture<List<ProfileInfo>> profilesOf(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        return plugin.profiles().listProfiles(player);
    }

    /**
     * The player's active profile id, the same as {@code %royalskyblock_profile_id%}. Only answers for a
     * player whose profile is loaded on this server, from memory: null while it is still loading, for
     * offline players, and when RoyalSkyblock is not enabled. Main thread or any thread; never blocks.
     */
    public static UUID activeProfileId(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null) {
            return null;
        }
        return plugin.profiles().loadedActiveProfileId(player);
    }

    /**
     * The game mode of the player's active profile in lower case ({@code solo}, {@code coop}, {@code ironman}),
     * or null whenever {@link #activeProfileId(UUID)} is null. Never blocks.
     */
    public static String profileGamemode(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        UUID active = activeProfileId(player);
        if (plugin == null || active == null) {
            return null;
        }
        Profile profile = plugin.profiles().cachedProfile(active);
        return profile != null ? profile.gamemode().key() : null;
    }

    /**
     * Whether the player may build at a place right now, by the rules the protection itself uses: true outside
     * island worlds, and inside an island's border for its members on that profile, players the island trusts and
     * holders of {@code royalskyblock.bypass}. False for offline players. For taking items or using minions ask
     * {@link #hasIslandRights}, which leaves trusted players out. Main thread.
     */
    public static boolean canBuild(UUID player, Location at) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null || player == null || at == null || at.getWorld() == null) {
            return true;   // RoyalSkyblock governs nothing
        }
        Player online = Bukkit.getPlayer(player);
        return online == null ? plugin.islands().getIslandByWorld(at.getWorld()) == null
                : ProtectionListener.canBuildAt(plugin, online, at);
    }

    /**
     * Whether something that works by itself on an island, such as a minion that collects items, may take this
     * item from the ground. False on an island whose gamemode has {@code pickup-from-others: false} when a player
     * dropped the item on another profile, as for a hopper there, and for the moment it takes to read whose
     * island it is: ask again. True everywhere else. For players RoyalSkyblock checks by itself. Main thread.
     */
    public static boolean islandMayTake(Item item) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        ForeignItemListener rules = plugin == null || item == null ? null : plugin.foreignItems();
        return rules == null || rules.islandMayTake(item);
    }

    /**
     * Pay money that another plugin holds for a player into their bank on one of their profiles, for example the
     * balances of a bank plugin that RoyalSkyblock replaces. The player may be offline.
     *
     * <p>The reference makes it safe to repeat: on one profile, one reference is credited once. Write down the
     * profile and the reference and take the money out on your side first, then call. Call again with the same
     * player, profile and reference until the answer is not -1, also after a crash. The answer is what has been credited in total under that reference:
     * <ul>
     *   <li>the amount, or less when the bank's cap was reached. What is left needs a new reference.</li>
     *   <li>0: nothing. The bank is full, the profile is gone or the player is not on it. The same reference can
     *       be used again later.</li>
     *   <li>-1: not known right now (database trouble, bank switched off, RoyalSkyblock not enabled).</li>
     * </ul>
     * Appears in the bank's history, but is not reported to EconGuard, since it is not new money. RoyalSkyblock does
     * not check the profile's gamemode: choose one that may have the money ({@link #profilesOf}).
     *
     * <p>Any thread; completes on the main thread, never exceptionally.
     *
     * @param reference yours alone, for example {@code yourplugin:payout:42}: 1 to 100 characters
     * @param source    a short name for the history, for example your plugin's
     */
    public static CompletableFuture<Double> payIntoBank(UUID player, UUID profile, double amount, String reference,
                                                        String source) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        if (plugin == null) {
            return CompletableFuture.completedFuture(-1.0);
        }
        if (player == null || profile == null || reference == null || reference.isBlank() || reference.length() > 100
                || !(amount > 0) || Double.isInfinite(amount)) {
            return CompletableFuture.completedFuture(0.0);
        }
        String from = source == null ? "" : source.substring(0, Math.min(64, source.length()));
        if (!Bukkit.isPrimaryThread()) {
            CompletableFuture<Double> result = new CompletableFuture<>();
            plugin.profiles().onNextTick(() -> payIntoBank(player, profile, amount, reference, from)
                    .whenComplete((credited, error) -> result.complete(error != null ? -1.0 : credited)));
            return result;
        }
        return plugin.bank().payIn(player, profile, amount, reference, from);
    }

    /** The island whose world this is, or null for any other world and until it is ready. Never blocks. */
    public static IslandInfo islandIn(String worldName) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        World world = plugin == null || worldName == null ? null : Bukkit.getWorld(worldName);
        return world == null ? null : info(plugin.islands().cachedIslandByWorld(world));
    }

    /**
     * The island of the player's active profile, loaded or not. Null while the profile or the island is still
     * being read (ask again a moment later), when the profile has none, and for offline players. Never blocks.
     */
    public static IslandInfo islandOf(UUID player) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        UUID active = activeProfileId(player);
        return plugin == null || active == null ? null : info(plugin.islands().peekIslandByProfile(active));
    }

    /**
     * Who is on a profile, with their role in lower case ({@code owner}, {@code co_owner}, {@code member}). Empty
     * when the profile is unknown or not read yet; asking starts the read. Never blocks.
     */
    public static Map<UUID, String> membersOf(UUID profileId) {
        RoyalSkyblockPlugin plugin = RoyalSkyblockPlugin.enabledOrNull();
        Profile profile = plugin == null || profileId == null ? null : plugin.profiles().peekProfileOffline(profileId);
        if (profile == null) {
            return Map.of();
        }
        Map<UUID, String> members = new LinkedHashMap<>();
        profile.members().forEach(member -> members.put(member.uuid(), member.role().name().toLowerCase(Locale.ROOT)));
        return members;
    }

    private static IslandInfo info(Island island) {
        return island == null ? null : new IslandInfo(island.id(), island.profileId(), island.worldName(),
                island.radius(), island.level(), Map.copyOf(island.upgrades()));
    }
}
