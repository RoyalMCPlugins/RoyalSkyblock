package com.mystipixel.royalskyblock.upgrade;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/** A single upgrade track (e.g. island size): its display, effect, and ordered tiers. */
public final class UpgradeDef {

    private final String key;
    private final String displayName;
    private final String icon;
    private final String description;
    private final UpgradeEffect effect;
    private final List<UpgradeTier> tiers; // index 0 = tier 1
    // tiers above this can't be bought (a config value didn't parse), but islands that own them keep them
    private final int purchasableTiers;
    private final boolean ownEffects;

    public UpgradeDef(String key, String displayName, String icon, String description,
                      UpgradeEffect effect, List<UpgradeTier> tiers) {
        this(key, displayName, icon, description, effect, tiers, tiers.size());
    }

    public UpgradeDef(String key, String displayName, String icon, String description,
                      UpgradeEffect effect, List<UpgradeTier> tiers, int purchasableTiers) {
        this(key, displayName, icon, description, effect, tiers, purchasableTiers, false);
    }

    public UpgradeDef(String key, String displayName, String icon, String description,
                      UpgradeEffect effect, List<UpgradeTier> tiers, int purchasableTiers, boolean ownEffects) {
        this.ownEffects = ownEffects;
        this.purchasableTiers = Math.max(0, Math.min(purchasableTiers, tiers.size()));
        this.key = key;
        this.displayName = displayName;
        this.icon = icon;
        this.description = description;
        this.effect = effect;
        this.tiers = tiers;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    public String icon() {
        return icon;
    }

    public String description() {
        return description;
    }

    public UpgradeEffect effect() {
        return effect;
    }

    /** Whether a tier does something besides {@link #effect()}: an effects chain or unlock-commands. */
    public boolean ownEffects() {
        return ownEffects;
    }

    public int maxTier() {
        return tiers.size();
    }

    /** The tier definition for a 1-based tier number, or {@code null} if out of range. */
    public @Nullable UpgradeTier tier(int tierNumber) {
        if (tierNumber < 1 || tierNumber > tiers.size()) {
            return null;
        }
        return tiers.get(tierNumber - 1);
    }

    /** Whether a tier may be bought or skipped: false past a tier whose config didn't parse. */
    public boolean canBuy(int tierNumber) {
        return tierNumber >= 1 && tierNumber <= purchasableTiers;
    }

    /** The next tier after {@code currentTier} (0 = none purchased), or {@code null} if maxed or not for sale. */
    public @Nullable UpgradeTier nextTier(int currentTier) {
        return canBuy(currentTier + 1) ? tier(currentTier + 1) : null;
    }

    /** The effect value at {@code currentTier}, or 0 if nothing purchased yet. */
    public double valueAt(int currentTier) {
        UpgradeTier t = tier(currentTier);
        return t != null ? t.value() : 0;
    }
}
