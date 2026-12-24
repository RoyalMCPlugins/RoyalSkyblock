package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread when a scan gave an island a different level, up or down. Not cancellable.
 */
public final class IslandLevelChangeEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final double oldLevel;
    private final double newLevel;

    public IslandLevelChangeEvent(UUID islandId, UUID profileId, double oldLevel, double newLevel) {
        this.islandId = islandId;
        this.profileId = profileId;
        this.oldLevel = oldLevel;
        this.newLevel = newLevel;
    }

    public UUID getIslandId() {
        return islandId;
    }

    public UUID getProfileId() {
        return profileId;
    }

    public double getOldLevel() {
        return oldLevel;
    }

    public double getNewLevel() {
        return newLevel;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
