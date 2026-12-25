package com.mystipixel.royalskyblock.listener;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Loads a player's active-profile state when they join and saves it when they leave, so inventory,
 * ender chest, XP and eco progression stay per-profile. First-time players get a default Solo profile.
 */
public final class ProfileListener implements Listener {

    private final RoyalSkyblockPlugin plugin;

    public ProfileListener(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
    }

    // Runs off the server thread while the player connects, so the database read costs the server nothing.
    // HIGHEST, not MONITOR: it may refuse the login while another server is still saving the player.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        String refused = plugin.profiles().claimForLogin(event.getUniqueId());
        if (refused != null) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Text.color(refused));
            return;
        }
        if (!plugin.profiles().preload(event.getUniqueId())) {
            // the database didn't answer: letting them in would load an empty slate over their real data. Paper has
            // no close event for a login refused here, so what was claimed above is let go here too.
            plugin.profiles().discardPreload(event.getUniqueId());
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Text.color(plugin.messages().raw("profile.load-failed")));
        }
    }

    // The connection closed before the join (login denied, client dropped), so the preload was never
    // used. Not PlayerLoginEvent: listening to it makes Paper disable the re-configuration API.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onConnectionClose(PlayerConnectionCloseEvent event) {
        plugin.profiles().discardPreload(event.getPlayerUniqueId());
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.profiles().handleJoin(player);
        if (plugin.profiles().refused(player.getUniqueId())) {
            return;
        }
        plugin.profiles().announceInvites(player);
        if (plugin.travel() != null) {
            plugin.travel().joined(player);
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            // banned while offline; whoever routes the spawns
            Island here = player.isOnline() ? plugin.islands().getIslandByWorld(player.getWorld()) : null;
            if (here != null) {
                plugin.islands().evacuateBanned(here);
            }
        });

        // Send players to spawn on join, except anyone who logged out on their own island. Deferred a tick so
        // it runs after the join teleport settles.
        if (plugin.conf().getBoolean("spawn.teleport-on-join", true)
                && !onOwnIsland(player)) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && !onOwnIsland(player)) {
                    plugin.islands().sendToSpawn(player);
                }
            });
        }
    }

    // a visitor who logged out on someone's island goes to spawn: it may be private by now
    private boolean onOwnIsland(Player player) {
        Island island = plugin.islands().getIslandByWorld(player.getWorld());
        return island != null && (player.hasPermission("royalskyblock.bypass")
                || plugin.profiles().actingRole(player.getUniqueId(), island) != IslandRole.VISITOR);
    }

    // however they travel: /is visit, another plugin's /tpa, a portal
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getTo().getWorld() == event.getFrom().getWorld()) {
            return;
        }
        Island island = plugin.islands().getIslandByWorld(event.getTo().getWorld());
        if (island != null && plugin.islands().isBanned(event.getPlayer(), island)) {
            event.setCancelled(true);
            plugin.messages().send(event.getPlayer(), "island.guests.banned-you");
        }
    }

    // bedless/anchorless deaths respawn at the configured spawn; a bed or anchor is respected
    @EventHandler(priority = EventPriority.HIGH)
    public void onRespawn(PlayerRespawnEvent event) {
        Island bedIsland = plugin.islands().getIslandByWorld(event.getRespawnLocation().getWorld());
        boolean banned = bedIsland != null && plugin.islands().isBanned(event.getPlayer(), bedIsland);
        if (!banned && !plugin.conf().getBoolean("spawn.teleport-on-join", true)) {
            return; // spawn routing is handed off to another plugin
        }
        boolean foreign = bedIsland != null && plugin.profiles().actingRole(event.getPlayer().getUniqueId(), bedIsland)
                == IslandRole.VISITOR;   // the bed belongs to another of their profiles, or a coop they left
        if ((event.isBedSpawn() || event.isAnchorSpawn()) && !foreign) {
            return; // respect the player's own bed / anchor
        }
        Location spawn = plugin.islands().resolveSpawnLocation();
        if (spawn != null) {
            event.setRespawnLocation(spawn);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        plugin.profiles().handleQuit(event.getPlayer());
        if (plugin.travel() != null) {
            plugin.travel().quit(event.getPlayer());
        }
    }
}
