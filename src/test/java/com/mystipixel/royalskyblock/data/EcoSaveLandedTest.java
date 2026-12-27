package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.hooks.EcoPlayerValues;
import com.willfp.eco.core.config.interfaces.Config;
import com.willfp.eco.core.data.keys.PersistentDataKey;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// With eco storage a save counts once the database holds the row.
class EcoSaveLandedTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Logger LOGGER = Logger.getLogger("EcoSaveLandedTest");

    private final EcoPlayerValues values = mock(EcoPlayerValues.class);
    @SuppressWarnings("unchecked")
    private final PersistentDataKey<Config> key = mock(PersistentDataKey.class);

    private static Config row(String saved) {
        Config row = mock(Config.class);
        when(row.getStringOrNull("saved")).thenReturn(saved);
        return row;
    }

    private boolean landed() {
        return EcoStorage.landed(values, ID, key, 100, Duration.ofSeconds(1), LOGGER);
    }

    @Test
    void theRowOrANewerOneHasToBeThere() throws Exception {
        when(values.settle(eq(ID), any())).thenReturn(true);
        for (String saved : new String[]{"100", "101"}) {
            Config stored = row(saved);
            when(values.read(eq(ID), any())).thenReturn(Map.of(key, stored));
            assertTrue(landed(), saved);
        }
        for (String saved : new String[]{"99", null}) {
            Config stored = row(saved);
            when(values.read(eq(ID), any())).thenReturn(Map.of(key, stored));
            assertFalse(landed(), "" + saved);
        }
        when(values.read(eq(ID), any())).thenReturn(Map.of());
        assertFalse(landed());
    }

    @Test
    void aRowStillOnItsWayDoesNotCount() throws Exception {
        when(values.settle(eq(ID), any())).thenReturn(false);
        assertFalse(landed());
        verify(values, never()).read(any(), any());
    }

    @Test
    void aFailedReadDoesNotCount() throws Exception {
        when(values.settle(eq(ID), any())).thenReturn(true);
        when(values.read(eq(ID), any())).thenThrow(new ReflectiveOperationException("down"));
        assertFalse(landed());
    }
}
