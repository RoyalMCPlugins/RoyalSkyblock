package com.mystipixel.royalskyblock.profile;

import java.util.UUID;

/**
 * An open invitation to a coop. A player has one at a time; a later one replaces it.
 *
 * @param expiresAt in epoch milliseconds, by the clock of whoever keeps it
 */
public record CoopInvite(UUID player, UUID profileId, UUID inviter, String inviterName, long expiresAt,
                         boolean expired) {
}
