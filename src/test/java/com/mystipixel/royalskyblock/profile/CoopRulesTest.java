package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.island.IslandRole;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopRulesTest {

    private static CoopRules rules(int percent, long inactiveMillis) {
        return new CoopRules(true, 1, true, percent, 1, 100, inactiveMillis);
    }

    @Test
    void shippedConfigAndAnOldOneWithoutTheKeysBehaveAsBefore() {
        CoopRules shipped = CoopRules.of(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")));
        assertFalse(shipped.forfeit());
        assertFalse(shipped.vote());
        assertEquals(TimeUnit.HOURS.toMillis(36), shipped.claimMillis());
        assertEquals(35, shipped.inactiveDays());
        assertEquals(shipped, CoopRules.of(new YamlConfiguration()));
    }

    @Test
    void aClaimWindowNeverClosesBeforeItOpens() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("coop.leaving.claim-hours", 0);
        assertTrue(CoopRules.of(config).claimMillis() > CoopRules.SETTLE_MILLIS);
    }

    @Test
    void everyoneElseHasToAgreeUnlessTheShareIsLowered() {
        assertEquals(2, rules(100, 0).votesNeeded(2));
        assertEquals(4, rules(100, 0).votesNeeded(4));
        assertEquals(3, rules(60, 0).votesNeeded(4));
        assertEquals(2, rules(1, 0).votesNeeded(4), "never one player alone");
    }

    @Test
    void twoPlayerCoopsOnlyDropAnInactiveMember() {
        assertEquals(CoopRules.Step.TWO_PLAYERS_ACTIVE, rules(100, 10).step(1, false, false));
        assertEquals(CoopRules.Step.REMOVE_INACTIVE, rules(100, 10).step(1, false, true));
        assertEquals(CoopRules.Step.REMOVE_INACTIVE, rules(100, 10).step(1, true, true));
    }

    @Test
    void aCoOwnerCanOnlyTakeOverWithoutVotes() {
        YamlConfiguration config = new YamlConfiguration();
        assertTrue(CoopRules.of(config).takeOver());
        config.set("coop.kick.inactive-days", 0);
        assertFalse(CoopRules.of(config).takeOver());
        config.set("coop.kick.inactive-days", 35);
        config.set("coop.kick.mode", "vote");
        assertFalse(CoopRules.of(config).takeOver());
    }

    @Test
    void beingAwayCountsFromTheLastTimeAnyoneSawThem() {
        CoopRules rules = CoopRules.of(new YamlConfiguration());
        long day = TimeUnit.DAYS.toMillis(1);
        long now = 1000 * day;
        assertTrue(rules.inactive(CoopRules.lastSeen(1, 0, now - 35 * day, now), now));
        assertFalse(rules.inactive(CoopRules.lastSeen(1, 0, now - 35 * day + 1, now), now));
        assertFalse(rules.inactive(CoopRules.lastSeen(1, now - day, now - 90 * day, now), now), "on another server");
        assertFalse(rules.inactive(CoopRules.lastSeen(now - day, 0, now - 90 * day, now), now), "joined since");
        assertFalse(rules.inactive(CoopRules.lastSeen(1, 0, 0, now), now), "nobody knows");
    }

    @Test
    void anOwnerWhoPlaysCannotBeVotedOut() {
        assertEquals(CoopRules.Step.OWNER_ACTIVE, rules(100, 10).step(3, true, false));
        assertEquals(CoopRules.Step.VOTE, rules(100, 10).step(3, true, true));
        assertEquals(CoopRules.Step.VOTE, rules(100, 10).step(3, false, false));
    }

    @Test
    void aNewcomerHasNoSayAboutSomeoneWhoWasThereFirst() {
        ProfileMember target = new ProfileMember(UUID.randomUUID(), "Target", IslandRole.MEMBER, 1_000);
        ProfileMember older = new ProfileMember(UUID.randomUUID(), "Older", IslandRole.OWNER, 500);
        ProfileMember alt = new ProfileMember(UUID.randomUUID(), "Alt", IslandRole.MEMBER, 2_000);
        assertTrue(rules(100, 0).mayVote(older, target, 2_001));
        assertFalse(rules(100, 0).mayVote(alt, target, 2_099));
        assertTrue(rules(100, 0).mayVote(alt, target, 2_100));
        assertFalse(rules(100, 0).mayVote(target, target, 9_999));
    }

    @Test
    void inactivityCanBeTurnedOff() {
        assertTrue(rules(100, 10).inactive(0, 10));
        assertFalse(rules(100, 10).inactive(1, 10));
        assertFalse(rules(100, 0).inactive(0, Long.MAX_VALUE));
    }

    @Test
    void theLongestServingCoOwnerInheritsBeforeAnyMember() {
        ProfileMember owner = new ProfileMember(UUID.randomUUID(), "Owner", IslandRole.OWNER, 1);
        ProfileMember member = new ProfileMember(UUID.randomUUID(), "Member", IslandRole.MEMBER, 2);
        ProfileMember late = new ProfileMember(UUID.randomUUID(), "Late", IslandRole.CO_OWNER, 9);
        ProfileMember early = new ProfileMember(UUID.randomUUID(), "Early", IslandRole.CO_OWNER, 5);
        assertEquals(early, ProfileManager.successor(List.of(owner, member, late, early), owner.uuid()));
        assertEquals(member, ProfileManager.successor(List.of(owner, member), owner.uuid()));
        assertNull(ProfileManager.successor(List.of(owner), owner.uuid()));
    }
}
