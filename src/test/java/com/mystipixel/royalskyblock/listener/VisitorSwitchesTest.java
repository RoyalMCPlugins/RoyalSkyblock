package com.mystipixel.royalskyblock.listener;

import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.island.IslandSetting;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// What a visitor may do on an island whose owner switched visitor-pickup or visitor-animals on.
class VisitorSwitchesTest {

    @Test
    void islandsFromBeforeTheSwitchesKeepTheirRules() {
        assertFalse(IslandSetting.VISITOR_PICKUP.defaultEnabled());
        assertFalse(IslandSetting.VISITOR_ANIMALS.defaultEnabled());
        assertEquals("visitors-allowed=0,visitor-pickup=1", sorted(Island.withSetting("visitors-allowed=0",
                IslandSetting.VISITOR_PICKUP.key(), true)));
    }

    private static String sorted(String settings) {
        return java.util.Arrays.stream(settings.split(",")).sorted(java.util.Comparator.reverseOrder())
                .collect(java.util.stream.Collectors.joining(","));
    }

    @Test
    void milkingShearingAndFeedingAreAllowed() {
        assertTrue(ProtectionListener.usesAnimal(EntityType.COW, Material.BUCKET, false));
        assertTrue(ProtectionListener.usesAnimal(EntityType.GOAT, Material.BUCKET, false));
        assertTrue(ProtectionListener.usesAnimal(EntityType.MOOSHROOM, Material.BOWL, false));
        assertTrue(ProtectionListener.usesAnimal(EntityType.SHEEP, Material.SHEARS, false));
        assertTrue(ProtectionListener.usesAnimal(EntityType.PIG, Material.CARROT, true));
    }

    @Test
    void takingOrChangingAnAnimalIsNot() {
        assertFalse(ProtectionListener.usesAnimal(EntityType.AXOLOTL, Material.WATER_BUCKET, false));
        assertFalse(ProtectionListener.usesAnimal(EntityType.MOOSHROOM, Material.SHEARS, false));
        assertFalse(ProtectionListener.usesAnimal(EntityType.PIG, Material.SHEARS, false));
        assertFalse(ProtectionListener.usesAnimal(EntityType.COW, Material.NAME_TAG, false));
        assertFalse(ProtectionListener.usesAnimal(EntityType.COW, Material.LEAD, false));
        assertFalse(ProtectionListener.usesAnimal(EntityType.HORSE, Material.GOLDEN_CARROT, true));
        assertFalse(ProtectionListener.usesAnimal(EntityType.CAT, Material.COD, true));
        assertFalse(ProtectionListener.usesAnimal(EntityType.FOX, Material.SWEET_BERRIES, true));
        assertFalse(ProtectionListener.usesAnimal(EntityType.HAPPY_GHAST, Material.SNOWBALL, true));
        assertFalse(ProtectionListener.usesAnimal(EntityType.SHEEP, Material.RED_DYE, false));
    }
}
