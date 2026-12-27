package com.mystipixel.royalskyblock.hooks;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Which of EconGuard's record methods is called, and with what. */
class EconGuardHookTest {

    private static final UUID ALEX = UUID.randomUUID();
    private static final UUID STEVE = UUID.randomUUID();
    private static final UUID SOLO = UUID.randomUUID();
    private static final UUID COOP = UUID.randomUUID();
    private static final List<List<Object>> CALLS = new ArrayList<>();

    /** As up to 2026.52.1. */
    public static class Older {
        public static void record(UUID player, String name, String source, String action, double amount, boolean incoming,
                                  double balanceAfter, UUID counterparty, String counterpartyName, String item, String note) {
            CALLS.add(Arrays.asList(player, source, action, amount, counterparty, item));
        }
    }

    public static class Newer extends Older {
        public static void record(UUID player, String name, String source, String action, double amount, boolean incoming,
                                  double balanceAfter, UUID counterparty, String counterpartyName, String item, String note,
                                  String profile, String counterpartyProfile) {
            CALLS.add(Arrays.asList(player, source, action, amount, counterparty, item, profile, counterpartyProfile));
        }
    }

    @BeforeEach
    void setUp() {
        CALLS.clear();
    }

    private static EconGuardHook hook(Class<?> econGuard) throws NoSuchMethodException {
        return EconGuardHook.of(econGuard, player -> player.equals(ALEX) ? SOLO : null, Logger.getLogger("rsb-test"));
    }

    @Test
    void tellsTheProfiles() throws Exception {
        EconGuardHook hook = hook(Newer.class);
        hook.record(ALEX, "Alex", "coop-received", 5.0, 0.0, true, STEVE, "Steve", COOP, COOP);
        hook.record(ALEX, "Alex", "upgrade", 7.0, 0.0, false, "size tier 2");
        hook.record(STEVE, "Steve", "level-reward", 9.0, 0.0, true, "level 3");   // offline

        assertEquals(List.of(
                Arrays.asList(ALEX, "bank", "coop-received", 5.0, STEVE, null, COOP.toString(), COOP.toString()),
                Arrays.asList(ALEX, "skyblock", "upgrade", 7.0, null, "size tier 2", SOLO.toString(), null),
                Arrays.asList(STEVE, "skyblock", "level-reward", 9.0, null, "level 3", null, null)), CALLS);
    }

    @Test
    void anOlderEconGuardGetsTheRowsWithoutThem() throws Exception {
        EconGuardHook hook = hook(Older.class);
        hook.record(ALEX, "Alex", "deposited", 5.0, 5.0, false, null, null, SOLO, null);
        hook.record(ALEX, "Alex", "upgrade", 7.0, 0.0, false, "size tier 2");

        assertEquals(List.of(Arrays.asList(ALEX, "bank", "deposited", 5.0, null, null),
                Arrays.asList(ALEX, "skyblock", "upgrade", 7.0, null, "size tier 2")), CALLS);
        assertThrows(NoSuchMethodException.class, () -> hook(Object.class));
    }
}
