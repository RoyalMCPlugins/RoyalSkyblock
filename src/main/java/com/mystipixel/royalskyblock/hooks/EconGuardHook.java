package com.mystipixel.royalskyblock.hooks;

import com.mystipixel.royalskyblock.bank.BankAuditSink;
import com.mystipixel.royalskyblock.currency.CoinReport;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

// Calls EconGuard.record(...) by reflection so there is no build-time dependency. Only resolved when
// EconGuard is enabled; returns null otherwise, so the bank keeps its no-op sink and upgrade costs
// are reported nowhere.
public final class EconGuardHook implements BankAuditSink, CoinReport {

    private static final String SOURCE_BANK = "bank";
    // coins spent on the island itself
    private static final String SOURCE_ISLAND = "skyblock";

    private final Method bridge;
    private final Logger logger;
    private final AtomicBoolean failureLogged = new AtomicBoolean();

    private EconGuardHook(Method bridge, Logger logger) {
        this.bridge = bridge;
        this.logger = logger;
    }

    public static @Nullable EconGuardHook resolve(Logger logger) {
        if (!Bukkit.getPluginManager().isPluginEnabled("EconGuard")) {
            return null;
        }
        try {
            Class<?> econGuard = Class.forName("com.mystipixel.econguard.api.EconGuard");
            Method record = econGuard.getMethod("record",
                    UUID.class, String.class, String.class, String.class,
                    double.class, boolean.class, double.class,
                    UUID.class, String.class, String.class, String.class);
            return new EconGuardHook(record, logger);
        } catch (ReflectiveOperationException | LinkageError e) {
            logger.warning("EconGuard is installed but has no record bridge this version can call; bank activity and upgrade costs are not reported to it.");
            return null;
        }
    }

    @Override
    public void record(UUID uuid, String username, String action, double amount, double balanceAfter,
                       boolean incoming, @Nullable UUID counterparty, @Nullable String counterpartyName) {
        send(uuid, username, SOURCE_BANK, action, amount, incoming, balanceAfter, counterparty, counterpartyName, null);
    }

    @Override
    public void record(UUID player, String name, String action, double amount, double balanceAfter,
                       boolean incoming, @Nullable String item) {
        send(player, name, SOURCE_ISLAND, action, amount, incoming, balanceAfter, null, null, item);
    }

    private void send(UUID uuid, String username, String source, String action, double amount, boolean incoming,
                      double balanceAfter, @Nullable UUID counterparty, @Nullable String counterpartyName,
                      @Nullable String item) {
        try {
            bridge.invoke(null, uuid, username, source, action, amount, incoming, balanceAfter,
                    counterparty, counterpartyName, item, null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // runs after the money has moved, so it must not reach the bank action or purchase; logged once so a
            // broken bridge doesn't go unnoticed or flood the console
            if (failureLogged.compareAndSet(false, true)) {
                logger.log(Level.WARNING, "Could not report a coin movement to EconGuard; further failures are not logged", e);
            }
        }
    }
}
