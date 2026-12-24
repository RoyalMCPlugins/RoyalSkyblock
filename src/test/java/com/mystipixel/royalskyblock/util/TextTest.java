package com.mystipixel.royalskyblock.util;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextTest {

    @Test
    @DisplayName("what a player typed stays as typed: no colour codes, no placeholders")
    void literalIsNotParsed() {
        String typed = "&chi $1 %message% \\ &k";
        String shown = PlainTextComponentSerializer.plainText()
                .serialize(Text.withLiteral("&b[Coop] &fSteve&7: &f%message%", "%message%", typed));
        assertEquals("[Coop] Steve: " + typed, shown);
    }
}
