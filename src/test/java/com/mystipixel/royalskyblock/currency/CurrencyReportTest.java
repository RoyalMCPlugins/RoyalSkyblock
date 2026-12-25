package com.mystipixel.royalskyblock.currency;

import com.mystipixel.royalskyblock.hooks.VaultHook;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What reaches EconGuard when a purchase is charged or refunded. */
class CurrencyReportTest {

    private static final Cost COINS = new Cost("coins", 5000);

    private final VaultHook vault = mock(VaultHook.class);
    private final Player player = mock(Player.class);
    private final List<String> reports = new ArrayList<>();
    private CurrencyService currency;

    @BeforeEach
    void setUp() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("currencies.coins.type", "vault");
        config.set("currencies.gems.type", "command");
        config.set("currencies.gems.take-command", "gems take %player% %amount%");
        config.set("currencies.gems.give-command", "gems give %player% %amount%");
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Alex");
        when(vault.isReady()).thenReturn(true);
        when(vault.balance(player)).thenReturn(1200.0);
        currency = new CurrencyService(() -> config, vault, Logger.getLogger("CurrencyReportTest"));
        currency.setReport((id, name, action, amount, after, incoming, item) ->
                reports.add(name + " " + action + " " + amount + " " + after + " " + incoming + " " + item));
    }

    @Test
    void reportsCoinsTakenAndGivenBack() {
        when(vault.withdraw(player, 5000)).thenReturn(true);
        when(vault.deposit(player, 5000)).thenReturn(true);
        assertTrue(currency.charge(player, COINS, "upgrade", "size tier 2"));
        currency.refund(player, COINS, "upgrade", "size tier 2");
        assertEquals(List.of("Alex upgrade 5000.0 1200.0 false size tier 2",
                "Alex upgrade-refund 5000.0 1200.0 true size tier 2"), reports);
    }

    @Test
    void reportsNothingTheEconomyRefused() {
        when(vault.withdraw(any(), anyDouble())).thenReturn(false);
        when(vault.deposit(any(), anyDouble())).thenReturn(false);
        assertFalse(currency.charge(player, COINS, "upgrade", "size tier 2"));
        currency.refund(player, COINS, "upgrade", "size tier 2");
        assertEquals(List.of(), reports);
    }

    @Test
    void leavesOutFreePurchasesAndOtherCurrencies() {
        assertTrue(currency.charge(player, new Cost("coins", 0), "upgrade-skip", "size tier 2"));
        currency.refund(player, new Cost("coins", 0), "upgrade-skip", "size tier 2");
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            assertTrue(currency.charge(player, new Cost("gems", 5), "upgrade", "size tier 2"));
            currency.refund(player, new Cost("gems", 5), "upgrade", "size tier 2");
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), eq("gems take Alex 5")));
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), eq("gems give Alex 5")));
        }
        assertEquals(List.of(), reports);
    }

    @Test
    void anUnreadableBalanceNeverStopsThePurchase() {
        when(vault.withdraw(player, 5000)).thenReturn(true);
        when(vault.deposit(player, 5000)).thenReturn(true);
        when(vault.balance(player)).thenThrow(new IllegalStateException("economy database is down"));
        assertTrue(currency.charge(player, COINS, "upgrade", "size tier 2"));
        currency.refund(player, COINS, "upgrade", "size tier 2");
        assertEquals(List.of("Alex upgrade 5000.0 NaN false size tier 2",
                "Alex upgrade-refund 5000.0 NaN true size tier 2"), reports);
    }

    @Test
    void chargesTheSameWithoutEconGuard() {
        currency.setReport(null);
        when(vault.withdraw(player, 5000)).thenReturn(true);
        assertTrue(currency.charge(player, COINS, "upgrade", "size tier 2"));
        currency.refund(player, COINS, "upgrade", "size tier 2");
        verify(vault).withdraw(player, 5000);
        verify(vault).deposit(player, 5000);
    }

    private void reward(Runnable reward) {
        UUID id = player.getUniqueId();
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getOfflinePlayer(id)).thenReturn(player);
            currency.reward(id, "Alex", "level-reward", "level 5", reward);
        }
    }

    @Test
    void reportsWhatARewardPaid() {
        when(vault.balance(player)).thenReturn(100.1, 100.3);
        reward(() -> { });
        assertEquals(List.of("Alex level-reward 0.2 100.3 true level 5"), reports);
    }

    @Test
    void aRewardWithoutCoinsIsNotReported() {
        reward(() -> { });
        when(vault.balance(player)).thenReturn(100.0, 40.0);
        reward(() -> { });
        assertEquals(List.of(), reports);
    }

    @Test
    void aRewardRunsWhateverTheEconomyDoes() {
        int[] ran = {0};
        when(vault.balance(player)).thenThrow(new IllegalStateException("economy database is down"));
        reward(() -> ran[0]++);
        when(vault.isReady()).thenReturn(false);
        reward(() -> ran[0]++);
        currency.setReport(null);
        reward(() -> ran[0]++);
        assertEquals(3, ran[0]);
        assertEquals(List.of(), reports);
    }
}
