package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread once an island has been deleted, by {@code /is delete} or with its profile.
 * Remove data kept per island here rather than in {@link IslandPreDeleteEvent}, after which a delete can
 * still be refused or fail. Not cancellable.
 */
public final class IslandDeleteEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final String worldName;

    public IslandDeleteEvent(UUID islandId, UUID profileId, String worldName) {
        this.islandId = islandId;
        this.profileId = profileId;
        this.worldName = worldName;
    }

    public UUID getIslandId() {
        return islandId;
    }

    public UUID getProfileId() {
        return profileId;
    }

    /** The name the island's world had. */
    public String getWorldName() {
        return worldName;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
