package com.mystipixel.royalskyblock.api;

import java.util.UUID;

/**
 * One profile a player owns or is a member of, as {@link RoyalSkyblockApi#profilesOf} lists it.
 *
 * @param gamemode  {@code solo}, {@code coop} or {@code ironman}
 * @param createdAt epoch milliseconds
 * @param active    whether it is the player's active profile
 */
public record ProfileInfo(UUID id, String name, String gamemode, UUID owner, long createdAt, boolean active) {
}
