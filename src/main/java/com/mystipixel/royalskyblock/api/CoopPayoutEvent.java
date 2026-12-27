package com.mystipixel.royalskyblock.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * Fired on the main thread when RoyalSkyblock delivers what a removed coop member is owed, right after
 * its own items and coins were handed over. Plugins that keep data per (profile, player) move the
 * player's data from {@link #getFromProfile()} to {@link #getToProfile()} here.
 *
 * <p>A payout waits while the player is on an Ironman profile, so this can fire long after
 * {@link CoopMemberRemoveEvent}, and the coop profile may be deleted by then. Not cancellable.
 */
public final class CoopPayoutEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final UUID fromProfile;
    private final UUID toProfile;
    private final @Nullable Map<String, String> notes;

    public CoopPayoutEvent(Player player, UUID fromProfile, UUID toProfile) {
        this(player, fromProfile, toProfile, null);
    }

    /** @param notes what was kept with the row that was handed over, null if that isn't known */
    public CoopPayoutEvent(Player player, UUID fromProfile, UUID toProfile, @Nullable Map<String, String> notes) {
        this.notes = notes == null ? null : Map.copyOf(notes);
        this.player = player;
        this.fromProfile = fromProfile;
        this.toProfile = toProfile;
    }

    public Player getPlayer() {
        return player;
    }

    /** The coop profile the player was removed from. */
    public UUID getFromProfile() {
        return fromProfile;
    }

    /** The player's active profile, which received the payout. Never an Ironman profile. */
    public UUID getToProfile() {
        return toProfile;
    }

    /**
     * A note ({@link RoyalSkyblockApi#setProfileNote}) as it was stored with what was handed over; the coop's own
     * row is gone by now. Blank if there was none, null if it isn't known, such as when no row was left.
     */
    public @Nullable String getNote(String key) {
        return notes == null || key == null ? null : notes.getOrDefault(key, "");
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
