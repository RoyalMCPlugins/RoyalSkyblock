package com.mystipixel.royalskyblock.profile;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// blocked-features, and what a gamemode file written before that key existed means for features.
class FeatureRulesTest {

    private static GamemodeManager.Ruleset rules(String yaml) throws Exception {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.loadFromString(yaml);
        return GamemodeManager.parse(Gamemode.IRONMAN, cfg);
    }

    @Test
    void listedFeaturesAreBlockedAndOthersAreNot() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-features: [trade, Auctions]\nblocked-commands: []\n");
        assertTrue(GamemodeManager.featureBlocked(rules, "trade"));
        assertTrue(GamemodeManager.featureBlocked(rules, "auctions"));
        assertTrue(GamemodeManager.featureBlocked(rules, " TRADE "));
        assertFalse(GamemodeManager.featureBlocked(rules, "bazaar"));
        assertFalse(GamemodeManager.featureBlocked(rules, ""));
    }

    @Test
    void blockingAFeatureBlocksItsParts() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-features: [bazaar, auctions.sell]\n");
        assertTrue(GamemodeManager.featureBlocked(rules, "bazaar.buy"));
        assertTrue(GamemodeManager.featureBlocked(rules, "bazaar.orders.cancel"));
        assertTrue(GamemodeManager.featureBlocked(rules, "auctions.sell"));
        assertFalse(GamemodeManager.featureBlocked(rules, "auctions.bid"));
        assertFalse(GamemodeManager.featureBlocked(rules, "auctions"));
        assertFalse(GamemodeManager.featureBlocked(rules, "bazaarx"));
    }

    @Test
    void anEmptyListBlocksNothingEvenWithBlockedCommands() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-features: []\nblocked-commands: [trade, ah]\n");
        assertFalse(GamemodeManager.featureBlocked(rules, "trade"));
        assertFalse(GamemodeManager.featureBlocked(rules, "auctions"));
    }

    @Test
    void aFileWithoutTheKeyFollowsItsBlockedCommands() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-commands: [ah, bz, pay]\n");
        assertNull(rules.blockedFeatures());
        assertTrue(GamemodeManager.featureBlocked(rules, "auctions"));
        assertTrue(GamemodeManager.featureBlocked(rules, "auctions.bid"));
        assertTrue(GamemodeManager.featureBlocked(rules, "bazaar"));
        assertTrue(GamemodeManager.featureBlocked(rules, "pay"));
        assertFalse(GamemodeManager.featureBlocked(rules, "trade"));
    }

    @Test
    void anAdminWhoAllowedTradingOnIronmanKeepsIt() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-commands: [ah, auction, bazaar]\n");
        assertFalse(GamemodeManager.featureBlocked(rules, "trade"));
    }

    @Test
    void theShippedIronmanFileBlocksAllThree() throws Exception {
        YamlConfiguration cfg = new YamlConfiguration();
        try (var in = FeatureRulesTest.class.getResourceAsStream("/gamemodes/ironman.yml")) {
            cfg.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        GamemodeManager.Ruleset rules = GamemodeManager.parse(Gamemode.IRONMAN, cfg);
        for (String feature : new String[]{"trade", "auctions", "bazaar", "bazaar.buy"}) {
            assertTrue(GamemodeManager.featureBlocked(rules, feature), feature);
        }
    }

    @Test
    void aSingleNameWithoutAListStillBlocks() throws Exception {
        GamemodeManager.Ruleset rules = rules("blocked-features: trade\nblocked-commands: []\n");
        assertTrue(GamemodeManager.featureBlocked(rules, "trade"));
        assertFalse(GamemodeManager.featureBlocked(rules, "bazaar"));
    }
}
