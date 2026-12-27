package com.mystipixel.royalskyblock.api;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Other plugins look this method up by name and signature, so changing either breaks them silently.
class RoyalSkyblockApiTest {

    @Test
    void savePlayerNowKeepsItsReflectionSignature() throws Exception {
        Method method = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi")
                .getMethod("savePlayerNow", UUID.class);

        assertTrue(Modifier.isStatic(method.getModifiers()));
        assertTrue(Modifier.isPublic(method.getModifiers()));
        assertEquals(boolean.class, method.getReturnType());
    }

    @Test
    void profileLookupsKeepTheirReflectionSignatures() throws Exception {
        Class<?> api = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi");
        Method active = api.getMethod("activeProfileId", UUID.class);
        Method gamemode = api.getMethod("profileGamemode", UUID.class);
        assertTrue(Modifier.isStatic(active.getModifiers()));
        assertTrue(Modifier.isStatic(gamemode.getModifiers()));
        assertEquals(UUID.class, active.getReturnType());
        assertEquals(String.class, gamemode.getReturnType());
    }

    @Test
    void bankAndItemCallsKeepTheirReflectionSignatures() throws Exception {
        Class<?> api = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi");
        assertEquals(java.util.concurrent.CompletableFuture.class, api.getMethod("payIntoBank", UUID.class, UUID.class,
                double.class, String.class, String.class).getReturnType());
        assertEquals(boolean.class,
                api.getMethod("islandMayTake", org.bukkit.entity.Item.class).getReturnType());
    }

    @Test
    void profileNotesKeepTheirReflectionSignatures() throws Exception {
        Class<?> api = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi");
        assertEquals(boolean.class,
                api.getMethod("setProfileNote", UUID.class, String.class, String.class).getReturnType());
        assertEquals(String.class, api.getMethod("profileNote", UUID.class, String.class).getReturnType());
        assertEquals(java.util.concurrent.CompletableFuture.class,
                api.getMethod("profileNoteOf", UUID.class, UUID.class, String.class).getReturnType());
    }

    @Test
    void aPayoutTellsNoNoteFromAnUnknownOne() {
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        CoopPayoutEvent known = new CoopPayoutEvent(null, from, to, java.util.Map.of("garden:seq", "7"));
        assertEquals("7", known.getNote("garden:seq"));
        assertEquals("", known.getNote("garden:other"));
        org.junit.jupiter.api.Assertions.assertNull(new CoopPayoutEvent(null, from, to).getNote("garden:seq"));
    }

    @Test
    void profileEventsKeepTheirGetters() throws Exception {
        assertEquals(org.bukkit.entity.Player.class, ProfileSwitchEvent.class.getMethod("getPlayer").getReturnType());
        assertEquals(UUID.class, ProfileSwitchEvent.class.getMethod("getTo").getReturnType());
        assertEquals(UUID.class, ProfileDeleteEvent.class.getMethod("getProfileId").getReturnType());

        UUID profile = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        ProfileDeleteEvent deleted = new ProfileDeleteEvent(profile, owner, java.util.Set.of());
        assertEquals(profile, deleted.getProfileId());
        assertEquals(owner, deleted.getOwner());

        ProfileSwitchEvent joined = new ProfileSwitchEvent(null, null, profile);
        assertTrue(joined.isJoin());
        assertEquals(profile, joined.getTo());
        assertFalse(new ProfileSwitchEvent(null, owner, profile).isJoin());
    }

    @Test
    void newEntryPointsKeepTheirReflectionSignatures() throws Exception {
        Class<?> api = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi");
        Method gate = api.getMethod("gate", Class.class, String.class);
        Method blocked = api.getMethod("featureBlocked", UUID.class, String.class);
        Method rights = api.getMethod("hasIslandRights", UUID.class, String.class);
        Method save = api.getMethod("savePlayerNowAsync", UUID.class);
        Method profiles = api.getMethod("profilesOf", UUID.class);
        for (Method method : new Method[]{gate, blocked, rights, save, profiles}) {
            assertTrue(Modifier.isStatic(method.getModifiers()), method.getName());
            assertTrue(Modifier.isPublic(method.getModifiers()), method.getName());
        }
        assertEquals(boolean.class, gate.getReturnType());
        assertEquals(boolean.class, blocked.getReturnType());
        assertEquals(boolean.class, rights.getReturnType());
        assertEquals(java.util.concurrent.CompletableFuture.class, save.getReturnType());
        assertEquals(java.util.concurrent.CompletableFuture.class, profiles.getReturnType());
    }

    @Test
    void withoutThePluginTheEntryPointsAnswerSafely() throws Exception {
        UUID someone = UUID.randomUUID();
        assertFalse(RoyalSkyblockApi.gate(ProfilePreSwitchEvent.class, "trade"));
        assertFalse(RoyalSkyblockApi.featureBlocked(someone, "trade"));
        assertTrue(RoyalSkyblockApi.hasIslandRights(someone, "world"));
        assertEquals(Boolean.FALSE, RoyalSkyblockApi.savePlayerNowAsync(someone).get());
        assertTrue(RoyalSkyblockApi.profilesOf(someone).get().isEmpty());
    }

    @Test
    void aForcedSwitchCannotBeCancelled() {
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        ProfilePreSwitchEvent asked = new ProfilePreSwitchEvent(null, from, to, ProfilePreSwitchEvent.Cause.COMMAND);
        asked.setCancelled(true);
        assertTrue(asked.isCancelled());
        assertFalse(asked.isForced());

        for (ProfilePreSwitchEvent.Cause cause : new ProfilePreSwitchEvent.Cause[]{
                ProfilePreSwitchEvent.Cause.COOP_REMOVED, ProfilePreSwitchEvent.Cause.ADMIN}) {
            ProfilePreSwitchEvent forced = new ProfilePreSwitchEvent(null, from, to, cause);
            forced.setCancelled(true);
            assertTrue(forced.isForced());
            assertFalse(forced.isCancelled(), cause.name());
        }
    }
}
