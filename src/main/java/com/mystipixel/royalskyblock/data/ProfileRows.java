package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.profile.ProfileData;

import java.util.UUID;

/** Where a player's saved state of a profile is written. */
@FunctionalInterface
public interface ProfileRows {

    /** False when it was not written (logged). */
    boolean write(UUID profile, UUID player, ProfileData data);
}
