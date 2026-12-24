package com.mystipixel.royalskyblock.level;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AutoRecalcOrderTest {

    @Test
    void everyIslandGetsATurnBeforeAnyGetsASecond() {
        List<UUID> islands = Stream.generate(UUID::randomUUID).limit(8).toList();
        Map<UUID, Long> turns = new HashMap<>();
        Set<UUID> scanned = new HashSet<>();
        long now = 1;
        for (int cycle = 0; cycle < 3; cycle++) {
            for (UUID id : LevelService.longestWaiting(islands, turns, 3)) {
                turns.put(id, now++);
                scanned.add(id);
            }
        }
        assertEquals(new HashSet<>(islands), scanned);
    }
}
