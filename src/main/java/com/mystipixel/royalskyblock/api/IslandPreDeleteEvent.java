package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Fired on the main thread before an island and its world are deleted, once the delete is confirmed and
 * this server holds the island, with the world still present (loaded or not). A plugin with a write in
 * flight for the island cancels, which stops the delete. The delete can still fail after this event, so
 * per-island data is removed in {@link IslandDeleteEvent}.
 *
 * <p>A profile delete fires this when the profile has an island, then {@link IslandDeleteEvent}, then
 * {@link ProfileDeleteEvent}. {@code /is delete} fires the first two: the profile stays, and its next
 * island has a new id.
 */
public final class IslandPreDeleteEvent extends Event implements Cancellable {

    /** What asked for the delete. */
    public enum Cause {
        ISLAND_DELETE,
        PROFILE_DELETE,
        ADMIN
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final String worldName;
    private final Cause cause;
    private final @Nullable UUID actor;
    private boolean cancelled;
    private @Nullable String denyMessage;

    public IslandPreDeleteEvent(UUID islandId, UUID profileId, String worldName, Cause cause, @Nullable UUID actor) {
        this.islandId = islandId;
        this.profileId = profileId;
        this.worldName = worldName;
        this.cause = cause;
        this.actor = actor;
    }

    public UUID getIslandId() {
        return islandId;
    }

    public UUID getProfileId() {
        return profileId;
    }

    public String getWorldName() {
        return worldName;
    }

    public Cause getCause() {
        return cause;
    }

    /** The player who asked, or null. */
    public @Nullable UUID getActor() {
        return actor;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    /** The text set by the plugin that cancelled, or null for RoyalSkyblock's default. */
    public @Nullable String getDenyMessage() {
        return denyMessage;
    }

    /** Text ({@code &} colour codes) shown to the actor when the delete is refused; null for the default. */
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
