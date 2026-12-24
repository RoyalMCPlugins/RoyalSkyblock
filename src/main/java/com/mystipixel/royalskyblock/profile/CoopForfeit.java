package com.mystipixel.royalskyblock.profile;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * What a removed member left behind on a coop with {@code coop.leaving.settlement: forfeit}. The things
 * themselves stay where they were (their profile row, personal bank and purse on the coop).
 *
 * @param claimedBy the member who started claiming; only they can finish, so two servers never both hand it out
 */
public record CoopForfeit(UUID profileId, UUID member, String name, long removedAt, long expiresAt,
                          @Nullable UUID claimedBy) {
}
