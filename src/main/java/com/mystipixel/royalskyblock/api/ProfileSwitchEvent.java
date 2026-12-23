package com.mystipixel.royalskyblock.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Fired on the main thread once a player's active profile has changed and the new profile's state
 * (inventory, XP, eco progression) is loaded: after {@code /is profile switch} and similar, and when a
 * player joins and their profile has loaded ({@link #isJoin()}, with {@link #getFrom()} null).
 *
 * <p>Anything a plugin keeps per profile in its own caches should be dropped and read again here. eco
 * player data already belongs to the new profile when this fires. Not cancellable: the switch is done.
 */
public final class ProfileSwitchEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final UUID from;
    private final UUID to;

    public ProfileSwitchEvent(Player player, @Nullable UUID from, UUID to) {
        this.player = player;
        this.from = from;
        this.to = to;
    }

    public Player getPlayer() {
        return player;
    }

    /** The profile the player was on, or null on join. */
    public @Nullable UUID getFrom() {
        return from;
    }

    /** The profile the player is on now. */
    public UUID getTo() {
        return to;
    }

    /** True when this is the profile loaded on join rather than a switch. */
    public boolean isJoin() {
        return from == null;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
