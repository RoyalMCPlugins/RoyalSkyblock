package com.mystipixel.royalskyblock.island;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResetCooldownTest {

    @Test
    void neverResetMeansNoWait() {
        assertEquals(0, ResetCooldown.secondsLeft(0, 1_000_000, 300));
    }

    @Test
    void theWaitCountsDownAndEnds() {
        assertEquals(300, ResetCooldown.secondsLeft(1_000_000, 1_000_000, 300));
        assertEquals(1, ResetCooldown.secondsLeft(1_000_000, 1_299_500, 300));
        assertEquals(0, ResetCooldown.secondsLeft(1_000_000, 1_300_000, 300));
    }

    @Test
    void anotherServersFasterClockNeverLocksLongerThanTheCooldown() {
        assertEquals(300, ResetCooldown.secondsLeft(9_000_000, 1_000_000, 300));
    }
}
