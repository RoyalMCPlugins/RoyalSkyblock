package com.mystipixel.royalskyblock.island;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.gui.GuiManager;
import com.mystipixel.royalskyblock.message.Reason;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * {@code island.reset-cooldown-seconds}: how long after throwing an island away a player waits before the
 * next one, so the starter chest can't be farmed. Deleting an island and deleting a profile that has one
 * count the same. Stored per player, so it survives restarts and holds on every server sharing the
 * database. Main thread.
 */
public final class ResetCooldown {

    private final RoyalSkyblockPlugin plugin;

    public ResetCooldown(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
    }

    /** Why the player can't delete an island right now, or null if they can. */
    public @Nullable Reason refusal(Player player) {
        long seconds = plugin.conf().getLong("island.reset-cooldown-seconds", 300);
        if (seconds <= 0 || player.hasPermission("royalskyblock.bypass")) {
            return null;
        }
        long left = secondsLeft(plugin.storage().getLastIslandReset(player.getUniqueId()),
                System.currentTimeMillis(), seconds);
        return left <= 0 ? null : new Reason("delete.errors.cooldown", "time", GuiManager.formatDuration(left,
                (unit, value) -> plugin.messages().raw("format.duration." + unit, "value", String.valueOf(value))));
    }

    /** An island was deleted by this player. */
    public void start(UUID player) {
        plugin.writeAsync(() -> plugin.storage().setLastIslandReset(player, System.currentTimeMillis()));
    }

    // rounded up; a time in the future (another server's clock) never locks longer than one whole cooldown
    static long secondsLeft(long lastMillis, long nowMillis, long cooldownSeconds) {
        if (lastMillis <= 0) {
            return 0;
        }
        long passed = Math.max(0, nowMillis - lastMillis);
        long left = cooldownSeconds * 1000 - passed;
        return left <= 0 ? 0 : (left + 999) / 1000;
    }
}
