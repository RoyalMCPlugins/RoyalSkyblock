package com.mystipixel.royalskyblock.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Fired on the main thread before a player's active profile changes, while the old profile is still active
 * and before RoyalSkyblock closes the open inventory and saves it.
 *
 * <p>A switch runs in this order: this event, {@code player.closeInventory()} (so {@code InventoryCloseEvent}
 * handlers run inside it), the cursor item goes back into the inventory, the old profile is saved, the new
 * one is loaded, then {@link ProfileSwitchEvent}. Items a plugin puts into the player's inventory during
 * this event or during the close are saved with the old profile; items handed back a tick later land in
 * the new one.
 *
 * <p>A plugin with an unfinished write for the player (escrow, a database call that will give or take
 * items) cancels the event. A {@link #isForced() forced} switch cannot be stopped: flush synchronously, or
 * key the late result by {@link #getFrom()}. Not fired on join or quit, except for
 * {@link Cause#SERVER_CHANGE}.
 */
public final class ProfilePreSwitchEvent extends Event implements Cancellable {

    /** Why the profile is changing. */
    public enum Cause {
        /** The player asked for it: {@code /is profile switch}, the profiles menu, a new profile. */
        COMMAND,
        /** The player was kicked from, left, or lost the coop profile they were on. */
        COOP_REMOVED,
        /** Staff or another plugin moved them. */
        ADMIN,
        /**
         * The player is moving to another server of the network ({@code network.enabled}). The profile stays the same
         * ({@link #getTo()} equals {@link #getFrom()}); this server saves it for the last time once the event has
         * passed, and no {@link ProfileSwitchEvent} follows. Cancelling keeps the player here.
         */
        SERVER_CHANGE;

        /** Whether a switch for this reason happens even when the event is cancelled. */
        public boolean forced() {
            return this != COMMAND && this != SERVER_CHANGE;
        }
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final UUID from;
    private final UUID to;
    private final Cause cause;
    private boolean cancelled;
    private @Nullable String denyMessage;

    public ProfilePreSwitchEvent(Player player, UUID from, UUID to, Cause cause) {
        this.player = player;
        this.from = from;
        this.to = to;
        this.cause = cause;
    }

    public Player getPlayer() {
        return player;
    }

    /** The profile being left; still the active one. */
    public UUID getFrom() {
        return from;
    }

    /** The profile being entered. */
    public UUID getTo() {
        return to;
    }

    public Cause getCause() {
        return cause;
    }

    /** True when the switch happens regardless of {@link #setCancelled}. */
    public boolean isForced() {
        return cause.forced();
    }

    /** Always false for a forced switch. */
    @Override
    public boolean isCancelled() {
        return cancelled && !isForced();
    }

    /** Has no effect on a forced switch. */
    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    /** The text set by the plugin that cancelled, or null for RoyalSkyblock's default. */
    public @Nullable String getDenyMessage() {
        return denyMessage;
    }

    /** Text ({@code &} colour codes) shown to the player when the switch is refused; null for the default. */
    public void setDenyMessage(@Nullable String legacyText) {
        this.denyMessage = legacyText;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
