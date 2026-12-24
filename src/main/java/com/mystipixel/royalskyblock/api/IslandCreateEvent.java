package com.mystipixel.royalskyblock.api;

import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread once a new island has been built and stored. Not cancellable.
 */
public final class IslandCreateEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final World world;

    public IslandCreateEvent(UUID islandId, UUID profileId, World world) {
        this.islandId = islandId;
        this.profileId = profileId;
        this.world = world;
    }

    public UUID getIslandId() {
        return islandId;
    }

    public UUID getProfileId() {
        return profileId;
    }

    public World getWorld() {
        return world;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
