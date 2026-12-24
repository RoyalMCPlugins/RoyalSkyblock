package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Fired on the main thread right after a member has been removed from a coop profile's roster, on the
 * server where it happened. The member may be offline, and an online one may still be standing on the
 * island: a forced {@link ProfilePreSwitchEvent} follows for them. Not cancellable.
 *
 * <p>With {@link Settlement#PAYOUT} the member is owed their things and {@link CoopPayoutEvent} fires when
 * they are delivered, so per-member data kept by other plugins should stay until then. With
 * {@link Settlement#FORFEIT} their things stay with the coop.
 */
public final class CoopMemberRemoveEvent extends Event {

    /** How the member came to be removed. */
    public enum Cause {
        LEAVE,
        KICK,
        VOTE_KICK,
        INACTIVE,
        PROFILE_DELETED
    }

    /** What happens to the things the member had on the coop. */
    public enum Settlement {
        /** Delivered to the member on one of their other profiles. */
        PAYOUT,
        /** Kept by the coop; the remaining members can claim them for a limited time. */
        FORFEIT
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final @Nullable UUID islandId;
    private final UUID member;
    private final String memberName;
    private final Cause cause;
    private final @Nullable UUID actor;
    private final Settlement settlement;

    public CoopMemberRemoveEvent(UUID profileId, @Nullable UUID islandId, UUID member, String memberName,
                                 Cause cause, @Nullable UUID actor, Settlement settlement) {
        this.profileId = profileId;
        this.islandId = islandId;
        this.member = member;
        this.memberName = memberName;
        this.cause = cause;
        this.actor = actor;
        this.settlement = settlement;
    }

    /** The coop profile. */
    public UUID getProfileId() {
        return profileId;
    }

    /** The coop's island, or null if it has none right now. */
    public @Nullable UUID getIslandId() {
        return islandId;
    }

    /** The removed member. */
    public UUID getMember() {
        return member;
    }

    /** The removed member's name as the roster had it. */
    public String getMemberName() {
        return memberName;
    }

    public Cause getCause() {
        return cause;
    }

    /** Who removed them; null for a vote, inactivity or the console. For {@link Cause#LEAVE} the member. */
    public @Nullable UUID getActor() {
        return actor;
    }

    public Settlement getSettlement() {
        return settlement;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
