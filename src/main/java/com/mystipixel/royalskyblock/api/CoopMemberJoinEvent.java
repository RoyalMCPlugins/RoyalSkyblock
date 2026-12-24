package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread once a player has accepted an invite and is on a coop profile's roster, before they
 * switch to it. {@link CoopMemberRemoveEvent} is its counterpart. Not cancellable.
 */
public final class CoopMemberJoinEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final UUID member;
    private final UUID inviter;

    public CoopMemberJoinEvent(UUID profileId, UUID member, UUID inviter) {
        this.profileId = profileId;
        this.member = member;
        this.inviter = inviter;
    }

    /** The coop profile. */
    public UUID getProfileId() {
        return profileId;
    }

    public UUID getMember() {
        return member;
    }

    public UUID getInviter() {
        return inviter;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
