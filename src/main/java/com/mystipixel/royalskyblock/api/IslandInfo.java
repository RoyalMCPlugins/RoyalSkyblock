package com.mystipixel.royalskyblock.api;

import java.util.Map;
import java.util.UUID;

/**
 * One island as {@link RoyalSkyblockApi} reports it: a copy, not a live view.
 *
 * @param profileId the profile the island belongs to
 * @param radius    blocks from the centre to the border
 * @param upgrades  tier by upgrade key; a missing key is tier 0
 */
public record IslandInfo(UUID id, UUID profileId, String worldName, int radius, double level,
                         Map<String, Integer> upgrades) {
}
