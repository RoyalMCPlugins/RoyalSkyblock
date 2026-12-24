package com.mystipixel.royalskyblock.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminAmountTest {

    @Test
    void readsPlainAmounts() {
        assertEquals(0, IslandAdminTools.parseAmount("0"));
        assertEquals(5000.5, IslandAdminTools.parseAmount("5000.5"));
        assertEquals(1234567, IslandAdminTools.parseAmount("1,234,567"));
    }

    @Test
    void refusesEverythingElse() {
        for (String bad : new String[]{"-1", "1e9", "NaN", "Infinity", "5k", "1,00", "", "10 coins", "9999999999999999999"}) {
            assertEquals(-1, IslandAdminTools.parseAmount(bad), bad);
        }
    }
}
