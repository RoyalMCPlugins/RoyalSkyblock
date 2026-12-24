package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread when an island reached a higher tier of an upgrade: bought, waited for or set by an
 * admin. On a shared database it fires on the server that finished the upgrade. Not cancellable.
 */
public final class IslandUpgradeEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID islandId;
    private final UUID profileId;
    private final String upgrade;
    private final int oldTier;
    private final int newTier;

    public IslandUpgradeEvent(UUID islandId, UUID profileId, String upgrade, int oldTier, int newTier) {
        this.islandId = islandId;
        this.profileId = profileId;
        this.upgrade = upgrade;
        this.oldTier = oldTier;
        this.newTier = newTier;
    }

    public UUID getIslandId() {
        return islandId;
    }

    public UUID getProfileId() {
        return profileId;
    }

    /** The upgrade's key, such as {@code size}. */
    public String getUpgrade() {
        return upgrade;
    }

    public int getOldTier() {
        return oldTier;
    }

    public int getNewTier() {
        return newTier;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
