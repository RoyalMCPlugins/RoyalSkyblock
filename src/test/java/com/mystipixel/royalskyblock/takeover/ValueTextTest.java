package com.mystipixel.royalskyblock.takeover;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ValueTextTest {

    @Test
    void equalNumbersAreEqualHoweverTheyComeBack() {
        assertEquals(ValueText.of(1), ValueText.of(1.0));
        assertEquals(ValueText.of(new BigDecimal("100.5000")), ValueText.of(100.5));
        assertEquals(ValueText.of(0), ValueText.of(new BigDecimal("0.0000")));
        assertEquals("nNaN", ValueText.of(Double.NaN));
        assertNotEquals(ValueText.of(1), ValueText.of("1"));
    }

    @Test
    void theOrderOfAMapDoesNotMatterButThatOfAListDoes() {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("a", 1);
        one.put("b", List.of("x"));
        Map<String, Object> two = new LinkedHashMap<>();
        two.put("b", List.of("x"));
        two.put("a", 1.0);
        assertEquals(ValueText.of(one), ValueText.of(two));
        assertNotEquals(ValueText.of(List.of("x", "y")), ValueText.of(List.of("y", "x")));
    }

    @Test
    void contentIsNotMistakenForStructure() {
        assertNotEquals(ValueText.of(List.of("a", "b")), ValueText.of(List.of("a2:sb")));
        assertNotEquals(ValueText.of(List.of("")), ValueText.of(List.of()));
    }

    @Test
    void aRecordReadsBackAsItWas() {
        TakeOver record = new TakeOver(UUID.randomUUID(), UUID.randomUUID(), "a", Map.of(
                "ecobits:coins", new TakeOver.Moved("n10.5", false),
                "ecopets:note", new TakeOver.Moved("sline one\nline | two ü", true)), Set.of("ecobits", "ecopets"), false);
        assertEquals(record, TakeOver.read(record.player(), record.profile(), "a", record.movedText(),
                record.pluginsText(), false));
        TakeOver none = new TakeOver(record.player(), record.profile(), "", Map.of(), Set.of(), true);
        assertEquals(none, TakeOver.read(none.player(), none.profile(), "", none.movedText(), none.pluginsText(), true));
    }
}
