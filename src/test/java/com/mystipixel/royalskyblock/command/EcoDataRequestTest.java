package com.mystipixel.royalskyblock.command;

import com.mystipixel.royalskyblock.takeover.EcoMove.Mode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EcoDataRequestTest {

    private static EcoDataTool.Request parse(String text) {
        return EcoDataTool.Request.parse(text.isEmpty() ? new String[0] : text.split(" "));
    }

    @Test
    void readsWhatStaffType() {
        assertEquals(new EcoDataTool.Request("ecobits:coins", null, false), parse("EcoBits:coins"));
        assertEquals(new EcoDataTool.Request("ecobits:coins", Mode.ADD, true), parse("ecobits:coins add confirm"));
        assertEquals(new EcoDataTool.Request("all", null, true), parse("all confirm"));
        for (String bad : new String[]{"", "all add", "all replace confirm", "a:b confirm add", "a:b addd", "a:b add x"}) {
            assertNull(parse(bad).key(), bad);
        }
    }
}
