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
    void profileEventsKeepTheirGetters() throws Exception {
        assertEquals(org.bukkit.entity.Player.class, ProfileSwitchEvent.class.getMethod("getPlayer").getReturnType());
        assertEquals(UUID.class, ProfileSwitchEvent.class.getMethod("getTo").getReturnType());
        assertEquals(UUID.class, ProfileDeleteEvent.class.getMethod("getProfileId").getReturnType());

        UUID profile = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        ProfileDeleteEvent deleted = new ProfileDeleteEvent(profile, owner);
        assertEquals(profile, deleted.getProfileId());
        assertEquals(owner, deleted.getOwner());

        ProfileSwitchEvent joined = new ProfileSwitchEvent(null, null, profile);
        assertTrue(joined.isJoin());
        assertEquals(profile, joined.getTo());
        assertFalse(new ProfileSwitchEvent(null, owner, profile).isJoin());
    }
}
