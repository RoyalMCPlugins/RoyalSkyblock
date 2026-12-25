package com.mystipixel.royalskyblock.network;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.command.IslandCommand;
import com.mystipixel.royalskyblock.data.PlayerSessions;
import com.mystipixel.royalskyblock.island.IslandHostedElsewhereException;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Sends players to the server that has the island open they want to go to. Where they are going waits in the
 * database; the other server takes them there once they are in, with all its usual checks. Main thread.
 */
public final class IslandTravel {

    // Velocity answers to this name as well
    private static final String CHANNEL = "BungeeCord";
    private static final Duration VALID = Duration.ofSeconds(30);
    private static final long GIVE_UP_TICKS = 15 * 20;
    // after the teleport to the spawn, which comes a tick after the join
    private static final long ARRIVE_TICKS = 5;

    private final RoyalSkyblockPlugin plugin;
    private final PlayerSwitches switches;
    private final IslandCommand commands;
    private final Set<UUID> sending = new HashSet<>();
    // just brought here by this: if the island has moved on meanwhile, they are told and not sent after it
    private final Set<UUID> arriving = new HashSet<>();

    public IslandTravel(RoyalSkyblockPlugin plugin, PlayerSwitches switches) {
        this.plugin = plugin;
        this.switches = switches;
        this.commands = new IslandCommand(plugin);
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
    }

    /** Sends the player after their own island when that is why {@code failure} happened. False if it isn't. */
    public boolean followHome(Player player, @Nullable Throwable failure) {
        return follow(player, failure, new PlayerSessions.Arrival(true, null, ""));
    }

    /** As {@link #followHome}, to visit the island of {@code profile}, which belongs to {@code name}. */
    public boolean followToVisit(Player player, @Nullable Throwable failure, UUID profile, String name) {
        return follow(player, failure, new PlayerSessions.Arrival(false, profile, name));
    }

    private boolean follow(Player player, @Nullable Throwable failure, PlayerSessions.Arrival arrival) {
        IslandHostedElsewhereException hosted = IslandHostedElsewhereException.find(failure);
        UUID uuid = player.getUniqueId();
        if (hosted == null || arriving.contains(uuid) || !player.isOnline()) {
            return false;
        }
        if (!sending.add(uuid)) {
            return true;
        }
        String server = hosted.holder();
        plugin.messages().send(player, "network.sending", "server", server);
        switches.work(() -> {
            switches.sessions().sendTo(uuid, server, arrival, VALID);
            plugin.reloadSafe().next(() -> connect(player, server));
        });
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (sending.remove(uuid) && player.isOnline()) {
                switches.work(() -> switches.sessions().forgetArrival(uuid));
                plugin.messages().send(player, "network.send-failed", "server", server);
            }
        }, GIVE_UP_TICKS);
        return true;
    }

    private void connect(Player player, String server) {
        if (!player.isOnline() || !sending.contains(player.getUniqueId())) {
            return;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("Connect");
            out.writeUTF(server);
        } catch (IOException e) {
            throw new IllegalStateException(e);   // not from memory
        }
        player.sendPluginMessage(plugin, CHANNEL, bytes.toByteArray());
    }

    /** The player is in: takes them where they were going, if anywhere. */
    public void joined(Player player) {
        UUID uuid = player.getUniqueId();
        switches.work(() -> {
            PlayerSessions.Arrival arrival = switches.sessions().arrival(uuid);
            if (arrival != null) {
                plugin.reloadSafe().next(() ->
                        Bukkit.getScheduler().runTaskLater(plugin, () -> arrive(player, arrival), ARRIVE_TICKS));
            }
        });
    }

    private void arrive(Player player, PlayerSessions.Arrival arrival) {
        UUID uuid = player.getUniqueId();
        if (!player.isOnline() || switches.leaving(uuid) || plugin.profiles().refused(uuid)) {
            return;
        }
        arriving.add(uuid);
        Bukkit.getScheduler().runTaskLater(plugin, () -> arriving.remove(uuid), GIVE_UP_TICKS);
        if (arrival.home() || arrival.profile() == null) {
            commands.handleHome(player);
        } else {
            commands.visitProfile(player, arrival.name(), arrival.profile());
        }
    }

    public void quit(Player player) {
        sending.remove(player.getUniqueId());
        arriving.remove(player.getUniqueId());
    }

    /** After a reload, which cancels the tasks that would do it. */
    public void reset() {
        sending.clear();
        arriving.clear();
    }
}
