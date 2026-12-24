package com.mystipixel.royalskyblock.hooks;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.bank.BankService;
import com.mystipixel.royalskyblock.gui.GuiManager;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.upgrade.PendingUpgrade;
import com.mystipixel.royalskyblock.upgrade.UpgradeDef;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * Resolves RoyalSkyblock's placeholders for both front ends: {@link RoyalSkyblockExpansion} for
 * PlaceholderAPI, and eco's registry for effect chains, menus and item lore (which work without PAPI).
 * Island reads hit in-memory caches only; the leaderboard rank is precomputed on a background timer.
 *
 * <table>
 *   <tr><td>{@code has_island}</td><td>true/false: the player owns/belongs to an island</td></tr>
 *   <tr><td>{@code on_island}</td><td>true/false: standing on ANY island world</td></tr>
 *   <tr><td>{@code on_own_island}</td><td>true/false: standing on their OWN island</td></tr>
 *   <tr><td>{@code level}</td><td>the player's OWN island level, whole number with grouping</td></tr>
 *   <tr><td>{@code level_raw}</td><td>the player's OWN island level, raw</td></tr>
 *   <tr><td>{@code island_level}</td><td>level of the island the player is IN (0 off-island)</td></tr>
 *   <tr><td>{@code island_level_raw}</td><td>as {@code island_level}, raw</td></tr>
 *   <tr><td>{@code rank}</td><td>leaderboard position (1 = highest), or {@code -}</td></tr>
 *   <tr><td>{@code size}</td><td>buildable size as {@code NxN}</td></tr>
 *   <tr><td>{@code radius}</td><td>protection radius</td></tr>
 *   <tr><td>{@code members}</td><td>member count on the active profile</td></tr>
 *   <tr><td>{@code profile}</td><td>active profile name</td></tr>
 *   <tr><td>{@code profile_id}</td><td>active profile id (stable; used for per-profile scoping)</td></tr>
 *   <tr><td>{@code gamemode}</td><td>active gamemode (Solo / Coop / Ironman)</td></tr>
 *   <tr><td>{@code bank}</td><td>personal bank balance, formatted</td></tr>
 *   <tr><td>{@code bank_raw}</td><td>personal bank balance, raw</td></tr>
 *   <tr><td>{@code upgrade_<key>}</td><td>tier of an upgrade (e.g. {@code upgrade_size})</td></tr>
 *   <tr><td>{@code role}</td><td>role on the active profile (owner / co-owner / member)</td></tr>
 *   <tr><td>{@code visitors}</td><td>visitors on the player's island right now</td></tr>
 *   <tr><td>{@code bank_level}</td><td>level of the personal bank</td></tr>
 *   <tr><td>{@code bank_cap}</td><td>how much the personal bank can hold, formatted</td></tr>
 *   <tr><td>{@code bank_interest_in}</td><td>time until interest can be claimed, 0 when it can be now,
 *       empty before the first deposit</td></tr>
 *   <tr><td>{@code coop_bank}, {@code coop_bank_raw}</td><td>coop bank balance, 0 off a coop profile</td></tr>
 *   <tr><td>{@code upgrade_<key>_time}</td><td>time left on an upgrade in progress, empty when none is</td></tr>
 *   <tr><td>{@code top_<n>_name}, {@code top_<n>_level}</td><td>owner and level of the island at place n (1-10);
 *       needs no player, for holograms</td></tr>
 * </table>
 */
public final class IslandPlaceholders {

    /**
     * Every fixed placeholder id, for front ends that must enumerate (eco registers one object per id).
     * {@code upgrade_<key>} is a prefix, so eco callers use {@link #resolve} for those.
     */
    public static final List<String> IDS = withTop(List.of(
            "has_island", "on_island", "on_own_island",
            "level", "level_raw", "island_level", "island_level_raw",
            "rank", "size", "radius", "members",
            "profile", "profile_id", "gamemode",
            "bank", "bank_raw", "bank_level", "bank_cap", "bank_interest_in", "coop_bank", "coop_bank_raw",
            "role", "visitors"));

    // places served by top_<n>_name and top_<n>_level
    private static final int TOP_PLACES = 10;

    private static List<String> withTop(List<String> ids) {
        List<String> all = new ArrayList<>(ids);
        for (int place = 1; place <= TOP_PLACES; place++) {
            all.add("top_" + place + "_name");
            all.add("top_" + place + "_level");
        }
        return List.copyOf(all);
    }

    /** One line of the leaderboard as shown by the top placeholders. */
    record TopEntry(String owner, double level) {
    }

    private volatile List<TopEntry> top = List.of();

    private final RoyalSkyblockPlugin plugin;

    // islandId to 1-based rank by level; replaced wholesale by refreshLeaderboard()
    private volatile Map<UUID, Integer> rankCache = Map.of();
    // every island, highest level first, as of the last refresh; the visit and top menus browse it
    private volatile List<Island> ranked = List.of();

    public IslandPlaceholders(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
    }

    /** Recompute the level leaderboard. Runs off the main thread on a timer (DB read + sort). */
    public void refreshLeaderboard() {
        List<Island> all = new ArrayList<>(plugin.storage().getAllIslands());
        all.sort((a, b) -> Double.compare(b.level(), a.level()));
        Map<UUID, Integer> ranks = new HashMap<>(all.size() * 2);
        int rank = 1;
        for (Island island : all) {
            ranks.put(island.id(), rank++);
        }
        this.rankCache = ranks;
        this.ranked = List.copyOf(all);
        List<TopEntry> entries = new ArrayList<>();
        for (Island island : all.subList(0, Math.min(TOP_PLACES, all.size()))) {
            Profile profile = plugin.profiles().peekProfile(island.profileId());
            entries.add(new TopEntry(profile == null ? "-" : ownerName(profile), island.level()));
        }
        this.top = List.copyOf(entries);
    }

    /** Every island by level, highest first, as of the last refresh (at most a minute old); empty before the first. */
    public List<Island> ranked() {
        return ranked;
    }

    /** Resolve one placeholder, or null when the id is neither one of ours nor an extension's. */
    public @Nullable String resolve(OfflinePlayer player, String params) {
        String own = resolveOwn(player, params);
        return own != null ? own : resolveExtension(player, params);
    }

    // extension placeholders that threw, already logged: a scoreboard asks many times a second
    private final Set<String> failed = ConcurrentHashMap.newKeySet();

    private @Nullable String resolveExtension(OfflinePlayer player, String id) {
        Function<OfflinePlayer, String> resolver = plugin.integrations().placeholder(id);
        if (resolver == null) {
            return null;
        }
        try {
            String value = resolver.apply(player);
            return value != null ? value : "";
        } catch (RuntimeException e) {
            if (failed.add(id)) {
                plugin.getLogger().log(Level.WARNING, "The extension placeholder '" + id + "' failed", e);
            }
            return "";
        }
    }

    private @Nullable String resolveOwn(OfflinePlayer player, String params) {
        if (params == null) {
            return "";
        }
        String place = topPlace(params, top);
        if (place != null) {
            return place;
        }
        if (player == null) {
            return "";
        }
        UUID uuid = player.getUniqueId();
        Profile profile = player.isOnline()
                ? plugin.profiles().getActiveProfile(player.getPlayer())
                : null;
        UUID profileId = profile != null ? profile.id() : plugin.profiles().peekActiveProfileId(uuid);
        if (profile == null && profileId != null) {
            profile = plugin.profiles().peekProfileOffline(profileId);
        }
        Island island = profileId != null ? plugin.islands().peekIslandByProfile(profileId) : null;

        switch (params.toLowerCase(Locale.ROOT)) {
            case "has_island":
                return String.valueOf(island != null);
            case "on_island": {
                if (!player.isOnline()) {
                    return "false";
                }
                return String.valueOf(plugin.islands().getIslandByWorld(player.getPlayer().getWorld()) != null);
            }
            case "on_own_island": {
                if (!player.isOnline()) {
                    return "false";
                }
                Island here = plugin.islands().getIslandByWorld(player.getPlayer().getWorld());
                return String.valueOf(here != null && profileId != null && here.profileId().equals(profileId));
            }
            case "profile":
                return profile != null ? profile.name() : "";
            case "profile_id":
                // stable per-profile id (RoyalWardrobe scopes wardrobes by it)
                return profileId != null ? profileId.toString() : "";
            case "gamemode":
                return profile != null ? title(profile.gamemode().key()) : "";
            case "members":
                return profile != null ? String.valueOf(profile.memberCount()) : "0";
            case "level":
                return island != null ? formatWhole(island.level()) : "0";
            case "level_raw":
                return island != null ? String.valueOf(island.level()) : "0";
            case "island_level":
            case "island_level_raw": {
                // Level of the island the player is standing in, not their own: what mob-spawn and effect scaling
                // want. 0 off any island.
                if (!player.isOnline()) {
                    return "0";
                }
                Island world = plugin.islands().getIslandByWorld(player.getPlayer().getWorld());
                if (world == null) {
                    return "0";
                }
                return params.endsWith("_raw") ? String.valueOf(world.level()) : formatWhole(world.level());
            }
            case "rank": {
                if (island == null) {
                    return "-";
                }
                Integer r = rankCache.get(island.id());
                return r != null ? String.valueOf(r) : "-";
            }
            case "size": {
                if (island == null) {
                    return "-";
                }
                int n = island.radius() * 2 + 1;
                return n + "x" + n;
            }
            case "radius":
                return island != null ? String.valueOf(island.radius()) : "0";
            case "bank":
                return plugin.bank().money(bankBalance(profileId, uuid));
            case "bank_raw":
                return String.valueOf(bankBalance(profileId, uuid));
            case "bank_level": {
                BankAccount account = account(personal(profileId, uuid));
                return account != null
                        ? String.valueOf(plugin.bank().levels().effectiveLevel(account.level()).level()) : "0";
            }
            case "bank_cap": {
                BankAccount account = account(personal(profileId, uuid));
                return plugin.bank().money(account != null
                        ? plugin.bank().levels().effectiveLevel(account.level()).maxBalance() : 0);
            }
            case "bank_interest_in": {
                BankAccount account = account(personal(profileId, uuid));
                // nothing in it yet: the first deposit starts the interest clock
                return account == null || account.lastInterest() <= 0 && account.balance() <= 0 ? ""
                        : duration(plugin.bank().interestSecondsRemaining(account));
            }
            case "coop_bank":
                return plugin.bank().money(coopBalance(profile));
            case "coop_bank_raw":
                return String.valueOf(coopBalance(profile));
            case "role":
                return profile != null && profile.isMember(uuid)
                        ? plugin.messages().raw("format.role."
                                + profile.roleOf(uuid).name().toLowerCase(Locale.ROOT).replace('_', '-'))
                        : "";
            case "visitors":
                return String.valueOf(island != null && profile != null ? visitors(island, profile) : 0);
            default:
                if (params.regionMatches(true, 0, "upgrade_", 0, 8) && island != null) {
                    // an upgrade whose own key ends in _time keeps its tier
                    if (params.toLowerCase(Locale.ROOT).endsWith("_time")
                            && plugin.upgrades().get(params.substring(8)) == null) {
                        return upgradeTime(island, params.substring(8, params.length() - 5));
                    }
                    return String.valueOf(island.upgradeTier(params.substring(8)));
                }
                return null;
        }
    }

    // "top_<n>_name" and "top_<n>_level", "-" for a place nobody holds; null for anything else
    static @Nullable String topPlace(String params, List<TopEntry> top) {
        String[] parts = params.toLowerCase(Locale.ROOT).split("_");
        if (parts.length != 3 || !parts[0].equals("top") || !parts[2].equals("name") && !parts[2].equals("level")) {
            return null;
        }
        int place;
        try {
            place = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (place < 1 || place > TOP_PLACES) {
            return null;
        }
        if (place > top.size()) {
            return "-";
        }
        TopEntry entry = top.get(place - 1);
        return parts[2].equals("name") ? entry.owner() : formatWhole(entry.level());
    }

    private static @Nullable String personal(@Nullable UUID profileId, UUID player) {
        return profileId == null ? null : BankService.personalId(profileId, player);
    }

    // null when there is none or it hasn't been read yet
    private @Nullable BankAccount account(@Nullable String id) {
        return id != null && plugin.bank().available() ? plugin.bank().peekAccount(id) : null;
    }

    private String upgradeTime(Island island, String key) {
        UpgradeDef def = plugin.upgrades().get(key);
        if (def == null) {
            return "";
        }
        // the island may not have loaded on this server yet, so its timers may not be known here
        if (plugin.getServer().isPrimaryThread()) {
            plugin.upgrades().refreshPendingIfStale(island.id());
        } else if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> plugin.upgrades().refreshPendingIfStale(island.id()));
        }
        PendingUpgrade pending = plugin.upgrades().pendingFor(island, def);
        return pending == null ? "" : duration(pending.secondsLeft(System.currentTimeMillis()));
    }

    // the roster keeps the name of an owner who has never joined this server
    private String ownerName(Profile profile) {
        String name = plugin.getServer().getOfflinePlayer(profile.owner()).getName();
        ProfileMember owner = name == null ? profile.member(profile.owner()) : null;
        return name != null ? name : owner != null && owner.name() != null ? owner.name() : profile.name();
    }

    private double coopBalance(@Nullable Profile profile) {
        BankAccount account = profile == null || profile.gamemode() != Gamemode.COOP ? null
                : account(BankService.coopId(profile.id()));
        return account != null ? account.balance() : 0.0;
    }

    private int visitors(Island island, Profile profile) {
        // not World#getPlayers: scoreboard plugins may ask off the server thread
        int count = 0;
        for (Player online : plugin.getServer().getOnlinePlayers()) {
            if (online.getWorld().getName().equals(island.worldName()) && !profile.isMember(online.getUniqueId())) {
                count++;
            }
        }
        return count;
    }

    private String duration(long seconds) {
        if (seconds <= 0) {
            return plugin.messages().raw("format.duration.seconds", "value", "0");
        }
        return GuiManager.formatDuration(seconds,
                (unit, value) -> plugin.messages().raw("format.duration." + unit, "value", String.valueOf(value)));
    }

    private double bankBalance(UUID profileId, UUID uuid) {
        if (profileId == null || !plugin.bank().available()) {
            return 0.0;
        }
        try {
            return plugin.bank().balance(BankService.personalId(profileId, uuid));
        } catch (com.mystipixel.royalskyblock.data.StorageException e) {
            return 0.0;   // display only
        }
    }

    private static String formatWhole(double value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.floor(value));
    }

    private static String title(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        return key.substring(0, 1).toUpperCase(Locale.ROOT) + key.substring(1).toLowerCase(Locale.ROOT);
    }
}
