package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread after a profile and its island have been deleted. Plugins that keep data per
 * profile (leaderboard lines, per-profile records) can remove theirs. Not cancellable: the rows are gone.
 */
public final class ProfileDeleteEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final UUID owner;

    public ProfileDeleteEvent(UUID profileId, UUID owner) {
        this.profileId = profileId;
        this.owner = owner;
    }

    /** The deleted profile's id, as {@code %royalskyblock_profile_id%} showed it. */
    public UUID getProfileId() {
        return profileId;
    }

    /** The player who owned and deleted it. */
    public UUID getOwner() {
        return owner;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
