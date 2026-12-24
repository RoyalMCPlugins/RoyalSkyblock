package com.mystipixel.royalskyblock.hooks;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopPlaceholderTest {

    private static final List<IslandPlaceholders.TopEntry> TOP = List.of(
            new IslandPlaceholders.TopEntry("Apple", 1234.9), new IslandPlaceholders.TopEntry("Pear", 7));

    @Test
    void namesAndLevelsByPlace() {
        assertEquals("Apple", IslandPlaceholders.topPlace("top_1_name", TOP));
        assertEquals("1,234", IslandPlaceholders.topPlace("TOP_1_Level", TOP));
        assertEquals("7", IslandPlaceholders.topPlace("top_2_level", TOP));
    }

    @Test
    void anEmptyPlaceIsADash() {
        assertEquals("-", IslandPlaceholders.topPlace("top_3_name", TOP));
    }

    @Test
    void anythingElseIsLeftToTheOtherPlaceholders() {
        assertNull(IslandPlaceholders.topPlace("top_0_name", TOP));
        assertNull(IslandPlaceholders.topPlace("top_11_name", TOP));
        assertNull(IslandPlaceholders.topPlace("top_x_name", TOP));
        assertNull(IslandPlaceholders.topPlace("level", TOP));
        assertTrue(IslandPlaceholders.IDS.contains("top_10_level"));
    }
}
