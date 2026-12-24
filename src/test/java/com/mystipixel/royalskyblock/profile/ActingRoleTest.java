package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.island.IslandRole;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Island rights follow the active profile: a coop member on another of their profiles is a visitor.
class ActingRoleTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();

    private static Profile coop() {
        Profile coop = new Profile(UUID.randomUUID(), OWNER, "Apple", Gamemode.COOP, 1L);
        coop.putMember(new ProfileMember(OWNER, "Owner", IslandRole.OWNER, 1L));
        coop.putMember(new ProfileMember(MEMBER, "Member", IslandRole.MEMBER, 2L));
        return coop;
    }

    @Test
    void aMemberOnTheCoopProfileKeepsTheirRole() {
        Profile coop = coop();
        assertEquals(IslandRole.MEMBER, ProfileManager.actingRole(coop, MEMBER, coop.id(), true));
        assertEquals(IslandRole.OWNER, ProfileManager.actingRole(coop, OWNER, coop.id(), true));
    }

    @Test
    void aMemberOnAnotherProfileIsAVisitor() {
        Profile coop = coop();
        UUID ironman = UUID.randomUUID();
        IslandRole role = ProfileManager.actingRole(coop, MEMBER, ironman, true);
        assertEquals(IslandRole.VISITOR, role);
        assertFalse(role.canBuild());
        assertEquals(IslandRole.VISITOR, ProfileManager.actingRole(coop, OWNER, ironman, true));
    }

    @Test
    void aMemberWhoseProfileIsNotLoadedYetIsAVisitor() {
        assertEquals(IslandRole.VISITOR, ProfileManager.actingRole(coop(), MEMBER, null, true));
    }

    @Test
    void theOldBehaviourCanBeSwitchedBackOn() {
        assertTrue(ProfileManager.actingRole(coop(), MEMBER, UUID.randomUUID(), false).canBuild());
    }

    @Test
    void someoneNotOnTheRosterIsAVisitorEitherWay() {
        Profile coop = coop();
        assertEquals(IslandRole.VISITOR, ProfileManager.actingRole(coop, STRANGER, coop.id(), true));
        assertEquals(IslandRole.VISITOR, ProfileManager.actingRole(coop, STRANGER, coop.id(), false));
    }

    @Test
    void aTrustedPlayerBuildsOnlyWhereNothingCanCrossIntoIronman() {
        Profile coop = coop();
        Profile solo = new Profile(UUID.randomUUID(), STRANGER, "Pear", Gamemode.SOLO, 1L);
        Profile ironman = new Profile(UUID.randomUUID(), STRANGER, "Plum", Gamemode.IRONMAN, 1L);
        assertTrue(ProfileManager.trustedBuilder(coop, solo, STRANGER, true, true));
        assertFalse(ProfileManager.trustedBuilder(coop, solo, STRANGER, false, true), "no member around");
        assertTrue(ProfileManager.trustedBuilder(coop, solo, STRANGER, false, false));
        assertFalse(ProfileManager.trustedBuilder(coop, ironman, STRANGER, true, true));
        assertFalse(ProfileManager.trustedBuilder(ironman, solo, MEMBER, true, true), "an Ironman island");
        assertFalse(ProfileManager.trustedBuilder(coop, null, STRANGER, true, true), "profile not loaded yet");
        assertFalse(ProfileManager.trustedBuilder(coop, solo, MEMBER, true, true), "a member on another profile");
    }

    @Test
    void visitorsTakeThingsOnlyWhereNothingCanCrossIntoIronman() {
        Profile coop = coop();
        Profile solo = new Profile(UUID.randomUUID(), STRANGER, "Pear", Gamemode.SOLO, 1L);
        Profile ironman = new Profile(UUID.randomUUID(), STRANGER, "Plum", Gamemode.IRONMAN, 1L);
        assertTrue(ProfileManager.guestMayTake(coop, solo, STRANGER));
        assertFalse(ProfileManager.guestMayTake(coop, ironman, STRANGER));
        assertFalse(ProfileManager.guestMayTake(ironman, solo, MEMBER), "an Ironman island");
        assertFalse(ProfileManager.guestMayTake(coop, solo, MEMBER), "a member on another profile");
    }
}
