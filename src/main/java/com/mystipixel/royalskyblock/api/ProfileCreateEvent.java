package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread after a profile has been created (a player's first profile on join included),
 * before its owner is switched to it. Profile ids are never reused and never change. Not cancellable.
 */
public final class ProfileCreateEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final UUID owner;
    private final String gamemode;

    public ProfileCreateEvent(UUID profileId, UUID owner, String gamemode) {
        this.profileId = profileId;
        this.owner = owner;
        this.gamemode = gamemode;
    }

    public UUID getProfileId() {
        return profileId;
    }

    public UUID getOwner() {
        return owner;
    }

    /** {@code solo}, {@code coop} or {@code ironman}. */
    public String getGamemode() {
        return gamemode;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
