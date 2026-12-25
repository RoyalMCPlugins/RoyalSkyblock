package com.mystipixel.royalskyblock.currency;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Where coins spent on this plugin's purchases, or paid by its rewards, are reported (EconGuard when installed).
 * Called after the economy moved them, so it must not throw. {@code incoming} is true for a refund or reward, and
 * {@code balanceAfter} is NaN when unknown.
 */
@FunctionalInterface
public interface CoinReport {

    void record(UUID player, String name, String action, double amount, double balanceAfter, boolean incoming,
                @Nullable String item);
}
