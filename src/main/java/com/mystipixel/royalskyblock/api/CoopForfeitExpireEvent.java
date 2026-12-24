package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread when the things a removed member left behind (see
 * {@link CoopMemberRemoveEvent.Settlement#FORFEIT}) can no longer be claimed, because the time ran out or
 * the coop was deleted. Plugins that keep data per (profile, player) delete the former member's data on
 * this profile. Not cancellable.
 */
public final class CoopForfeitExpireEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final UUID formerMember;

    public CoopForfeitExpireEvent(UUID profileId, UUID formerMember) {
        this.profileId = profileId;
        this.formerMember = formerMember;
    }

    /** The coop profile; it may be deleted already. */
    public UUID getProfileId() {
        return profileId;
    }

    /** The removed member whose things are gone. */
    public UUID getFormerMember() {
        return formerMember;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
