package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SaveRequestsTest {

    private static final UUID STEVE = UUID.randomUUID();
    private static final UUID ALEX = UUID.randomUUID();

    private final SaveRequests requests = new SaveRequests(1_000L);

    @Test
    void firstRequestSavesNow() {
        assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, 10_000L));
    }

    // uses up the saves a player may have in a row; the last one is at the returned time
    private long spendBurst() {
        long now = 10_000L;
        for (int i = 0; i < SaveRequests.BURST; i++) {
            now = 10_000L + i * SaveRequests.TICK_MILLIS;
            assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, now));
        }
        return now;
    }

    @Test
    void aFewSavesInARowAllGoThrough() {
        spendBurst();
    }

    @Test
    void requestsInOneTickShareASaveOnTheNext() {
        assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, 10_000L));
        assertEquals(SaveRequests.Decision.DEFERRED, requests.request(STEVE, 10_001L));
        assertEquals(49L, requests.remainingMillis(STEVE, 10_001L));
        assertEquals(SaveRequests.Decision.COALESCED, requests.request(STEVE, 10_002L));
        assertTrue(requests.due(STEVE, 10_050L));
        assertFalse(requests.due(STEVE, 10_050L));
    }

    @Test
    void aFloodIsHeldToOneSavePerCooldown() {
        int saves = 0;
        for (long now = 10_000L; now < 20_000L; now += 10L) {
            if (requests.request(STEVE, now) == SaveRequests.Decision.NOW
                    || !requests.deferred().isEmpty() && requests.remainingMillis(STEVE, now) == 0
                    && requests.due(STEVE, now)) {
                saves++;
            }
        }
        assertTrue(saves >= 10 && saves <= SaveRequests.BURST + 10, "saves in ten seconds: " + saves);
    }

    @Test
    void aClockSetBackDoesNotHoldSavesUp() {
        requests.request(STEVE, 10_000_000L);
        requests.request(STEVE, 10_000L);
        assertTrue(requests.remainingMillis(STEVE, 10_000L) <= 1_000L);
    }

    @Test
    void requestAfterTheCooldownSavesNow() {
        requests.request(STEVE, 10_000L);

        assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, 11_000L));
    }

    @Test
    void playersAreLimitedSeparately() {
        requests.request(STEVE, 10_000L);

        assertEquals(SaveRequests.Decision.NOW, requests.request(ALEX, 10_001L));
    }

    @Test
    void quitDropsThePendingSaveAndTheEntry() {
        requests.request(STEVE, 10_000L);
        requests.request(STEVE, 10_010L);

        requests.forget(STEVE);

        assertFalse(requests.due(STEVE, 11_000L));
        assertEquals(0, requests.tracked());
        assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, 11_100L));
    }

    @Test
    void aDeferredSaveThatNeverRanStopsBlockingNewOnes() {
        requests.request(STEVE, 10_000L);
        requests.request(STEVE, 10_010L);   // due at 10_050; its task was cancelled by a reload

        assertEquals(SaveRequests.Decision.COALESCED, requests.request(STEVE, 11_000L));
        assertEquals(SaveRequests.Decision.NOW, requests.request(STEVE, 11_050L));
    }
}
