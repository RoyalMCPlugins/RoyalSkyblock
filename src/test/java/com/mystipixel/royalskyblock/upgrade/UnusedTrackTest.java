package com.mystipixel.royalskyblock.upgrade;

import com.mystipixel.royalskyblock.currency.Cost;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// a tier that does nothing must not be sold
class UnusedTrackTest {

    private static UpgradeDef track(UpgradeEffect effect, boolean ownEffects) {
        Cost price = new Cost("coins", 5000);
        return new UpgradeDef("minions", "Minion Slots", "stone", "", effect,
                List.of(new UpgradeTier(1, 1, price, price, 0, List.of())), 1, ownEffects);
    }

    @Test
    void minionSlotsNeedSomethingThatGrantsThem() {
        assertTrue(UpgradeManager.grantsNothing(track(UpgradeEffect.MINIONS, false), false));
        assertFalse(UpgradeManager.grantsNothing(track(UpgradeEffect.MINIONS, false), true));
    }

    @Test
    void theExtensionSaysWhichTrackItReads() {
        YamlConfiguration config = new YamlConfiguration();
        assertEquals("minions", UpgradeManager.minionTrack(config));
        config.set("island-limit.upgrade", " Slots ");
        assertEquals("slots", UpgradeManager.minionTrack(config));
        config.set("island-limit.upgrade", "");
        assertEquals("", UpgradeManager.minionTrack(config));
        config.set("island-limit.upgrade", "minions");
        config.set("island-limit.enabled", false);
        assertEquals("", UpgradeManager.minionTrack(config));
    }

    @Test
    void aTrackThatDoesSomethingElseStaysForSale() {
        assertFalse(UpgradeManager.grantsNothing(track(UpgradeEffect.MINIONS, true), false));
        for (UpgradeEffect effect : UpgradeEffect.values()) {
            if (effect != UpgradeEffect.MINIONS) {
                assertFalse(UpgradeManager.grantsNothing(track(effect, false), false), effect.name());
            }
        }
    }
}
