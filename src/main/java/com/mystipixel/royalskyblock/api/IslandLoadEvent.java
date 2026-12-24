package com.mystipixel.royalskyblock.api;

import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread once an island's world is loaded on this server and ready: game rules set, offline
 * catch-up done, claimed for this server. Also fired for a new island, after {@link IslandCreateEvent}. Bukkit's
 * {@code WorldUnloadEvent} tells when it goes again. Not cancellable.
 */
public final class IslandLoadEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final World world;

    public IslandLoadEvent(UUID islandId, UUID profileId, World world) {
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
