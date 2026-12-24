package com.mystipixel.royalskyblock.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Fired on the main thread when a coop member has claimed everything a removed member left behind (see
 * {@link CoopMemberRemoveEvent.Settlement#FORFEIT}). Plugins that keep data per (profile, player) move the
 * former member's data on this profile to {@link #getPlayer()}, or hand it over. It can repeat after a
 * crash, so the move has to be safe to repeat. Not cancellable.
 */
public final class CoopForfeitClaimEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final UUID profileId;
    private final UUID formerMember;

    public CoopForfeitClaimEvent(Player player, UUID profileId, UUID formerMember) {
        this.player = player;
        this.profileId = profileId;
        this.formerMember = formerMember;
    }

    /** The member who claimed; the coop is their active profile. */
    public Player getPlayer() {
        return player;
    }

    /** The coop profile. */
    public UUID getProfileId() {
        return profileId;
    }

    /** The removed member whose things were claimed. */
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
