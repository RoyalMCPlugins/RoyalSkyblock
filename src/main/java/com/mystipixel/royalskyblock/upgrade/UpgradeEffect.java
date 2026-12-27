package com.mystipixel.royalskyblock.upgrade;

import java.util.Locale;

/**
 * What an upgrade changes. The tier {@code value} is interpreted per effect:
 * <ul>
 *   <li>{@link #RADIUS}: the island's protection radius / world-border half-size (absolute).</li>
 *   <li>{@link #GUEST_SLOTS}: extra concurrent visitors (added to the base guest limit).</li>
 *   <li>{@link #COOP_SLOTS}: extra coop members (added to the base member cap).</li>
 *   <li>{@link #GENERATOR}: the ore-generator tier the island produces (absolute tier number).</li>
 *   <li>{@link #MINIONS}: extra minion slots. RoyalSkyblock only stores the tier; the EcoMinions extension
 *       grants the slots, and without it the track isn't offered ({@link UpgradeManager#grantsNothing}).</li>
 *   <li>{@link #NONE}: nothing by itself; the tier's libreforge {@code effects:} chain is the upgrade.</li>
 * </ul>
 */
public enum UpgradeEffect {

    RADIUS,
    GUEST_SLOTS,
    COOP_SLOTS,
    GENERATOR,
    MINIONS,
    /** No built-in behaviour: the tier's {@code effects:} chain is the whole upgrade. */
    NONE;

    public static UpgradeEffect fromString(String raw, UpgradeEffect fallback) {
        if (raw == null) {
            return fallback;
        }
        switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "radius", "size" -> {
                return RADIUS;
            }
            case "guest_slots", "guest-slots", "guest_limit", "guest-limit" -> {
                return GUEST_SLOTS;
            }
            case "coop_slots", "coop-slots", "coop_members", "coop-members" -> {
                return COOP_SLOTS;
            }
            case "generator", "ore_generator", "ore-generator" -> {
                return GENERATOR;
            }
            case "minions", "minion_slots", "minion-slots" -> {
                return MINIONS;
            }
            case "none", "effects", "buff" -> {
                return NONE;
            }
            default -> {
                return fallback;
            }
        }
    }
}
