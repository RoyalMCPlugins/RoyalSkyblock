package com.mystipixel.royalskyblock.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// The shipped perks and upgrades on a server with and without EcoSkills.
class PluginEffectsTest {

    private static ConfigurationSection shipped(String path) {
        return YamlConfiguration.loadConfiguration(new File("src/main/resources/" + path));
    }

    @Test
    void perksMadeOnlyOfEcoSkillsEffectsAreUselessWithoutIt() {
        for (String perk : new String[]{"homefield", "scholar"}) {
            assertEquals("EcoSkills", PluginEffects.uselessWithout(shipped("perks/" + perk + ".yml"), p -> false), perk);
            assertNull(PluginEffects.uselessWithout(shipped("perks/" + perk + ".yml"), p -> true), perk);
        }
        for (String perk : new String[]{"haste", "regen", "prospector", "swift", "bountiful_veins"}) {
            assertNull(PluginEffects.uselessWithout(shipped("perks/" + perk + ".yml"), p -> false), perk);
        }
    }

    @Test
    void everySanctuaryTierStillGivesItsPotionEffects() {
        ConfigurationSection tiers = shipped("upgrades/sanctuary.yml").getConfigurationSection("tiers");
        for (String tier : tiers.getKeys(false)) {
            assertNull(PluginEffects.uselessWithout(tiers.getConfigurationSection(tier), p -> false), tier);
        }
    }

    @Test
    void aTierWithCommandsOrNoEffectsStaysForSale() {
        YamlConfiguration tier = new YamlConfiguration();
        assertNull(PluginEffects.uselessWithout(tier, p -> false));
        tier.set("effects", java.util.List.of(java.util.Map.of("id", "add_stat")));
        assertEquals("EcoSkills", PluginEffects.uselessWithout(tier, p -> false));
        tier.set("unlock-commands", java.util.List.of("say hi"));
        assertNull(PluginEffects.uselessWithout(tier, p -> false));
    }

    @Test
    void aTypoIsNotMistakenForAMissingPlugin() {
        assertNull(PluginEffects.missingPlugin("ad_stat", p -> false));
        assertNull(PluginEffects.missingPlugin(null, p -> false));
    }
}
