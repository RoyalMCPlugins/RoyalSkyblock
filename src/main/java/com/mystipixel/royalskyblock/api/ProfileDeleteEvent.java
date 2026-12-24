package com.mystipixel.royalskyblock.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.UUID;

/**
 * Fired on the main thread after a profile and its island have been deleted. Plugins that keep data per
 * profile (leaderboard lines, per-profile records) can remove theirs. Not cancellable: the rows are gone.
 *
 * <p>{@link #getFormerMembers() Former coop members} are still owed what they had on the profile: keep their
 * data until their {@link CoopPayoutEvent}.
 */
public final class ProfileDeleteEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID profileId;
    private final UUID owner;
    private final Set<UUID> formerMembers;

    public ProfileDeleteEvent(UUID profileId, UUID owner, Set<UUID> formerMembers) {
        this.profileId = profileId;
        this.owner = owner;
        this.formerMembers = Set.copyOf(formerMembers);
    }

    /** The other coop members this delete removed, without the owner; empty for a profile with one player. */
    public Set<UUID> getFormerMembers() {
        return formerMembers;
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
