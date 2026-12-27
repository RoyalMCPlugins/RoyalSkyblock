package com.mystipixel.royalskyblock.bank;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Turns completed bank movements into audit events, with the same semantics as RoyalBank: moving your
 * own money is not incoming; a coop withdrawal of money another member deposited is incoming with that
 * member as counterparty; interest is incoming with no counterparty. Called only after the money has
 * moved, and a failing sink never reaches the bank action. Main thread only.
 */
final class BankAuditReporter {

    private final Logger logger;
    private final CoopContributions coopContributions = new CoopContributions();
    private BankAuditSink sink = BankAuditSink.NONE;

    BankAuditReporter(Logger logger) {
        this.logger = logger;
    }

    void setSink(@Nullable BankAuditSink sink) {
        this.sink = sink != null ? sink : BankAuditSink.NONE;
    }

    void deposited(String accountId, UUID player, String name, double amount, double balanceAfter) {
        if (isCoop(accountId)) {
            coopContributions.deposited(accountId, player, name, amount);
            report(player, name, "coop-deposited", amount, balanceAfter, false, profileOf(accountId));
        } else {
            report(player, name, "deposited", amount, balanceAfter, false, profileOf(accountId));
        }
    }

    void withdrew(String accountId, UUID player, String name, double amount, double balanceBefore) {
        if (!isCoop(accountId)) {
            report(player, name, "withdrew", amount, balanceBefore - amount, false, profileOf(accountId));
            return;
        }
        UUID profile = profileOf(accountId);
        double balance = balanceBefore;
        for (CoopContributions.Share share : coopContributions.withdrawn(accountId, player, amount)) {
            double after = balance - share.amount();
            if (player.equals(share.depositor())) {
                report(player, name, "coop-withdrew", share.amount(), after, false, profile);
            } else if (share.depositor() != null) {
                report(player, name, "coop-received", share.amount(), after, true, share.depositor(), share.depositorName(),
                        profile, profile);
            } else {
                report(player, name, "coop-withdrew-untracked", share.amount(), after, true, profile);
            }
            balance = after;
        }
    }

    // A level upgrade: its cost leaves the purse for good (to no one), so it is spending, not incoming. The
    // bank balance is unchanged.
    void upgraded(String accountId, UUID player, String name, double cost, double balanceAfter) {
        if (cost > 0) {
            report(player, name, isCoop(accountId) ? "coop-upgraded" : "upgraded", cost, balanceAfter, false,
                    profileOf(accountId));
        }
    }

    // a member's own personal balance paid back to them after leaving a coop, on the profile they are on now
    void paidOut(UUID player, String name, double amount, @Nullable UUID to) {
        report(player, name, "payout", amount, 0.0, false, to);
    }

    // what a former coop member left behind, now claimed by someone else
    void claimed(UUID player, String name, double amount, UUID former, @Nullable String formerName,
                 @Nullable UUID to, UUID coop) {
        report(player, name, "coop-claimed", amount, 0.0, true, former, formerName, to, coop);
    }

    // staff put the account at another balance; money that appears is incoming from no one
    void setByStaff(String accountId, UUID player, String name, double change, double balanceAfter) {
        if (isCoop(accountId)) {
            // no member's income: what is added is reported when someone withdraws it, like interest
            if (change < 0) {
                coopContributions.withdrawn(accountId, null, -change);
            }
        } else if (change != 0) {
            report(player, name, "admin-set", Math.abs(change), balanceAfter, change > 0,
                    profileOf(accountId));
        }
    }

    // Coop interest belongs to no member yet; it is reported (incoming, no counterparty) when withdrawn.
    void interest(String accountId, UUID player, String name, double amount, double balanceAfter) {
        if (!isCoop(accountId)) {
            report(player, name, "interest", amount, balanceAfter, true, profileOf(accountId));
        }
    }

    private void report(UUID player, String name, String action, double amount, double balanceAfter, boolean incoming,
                        @Nullable UUID profile) {
        report(player, name, action, amount, balanceAfter, incoming, null, null, profile, null);
    }

    private void report(UUID player, String name, String action, double amount, double balanceAfter, boolean incoming,
                        @Nullable UUID counterparty, @Nullable String counterpartyName, @Nullable UUID profile,
                        @Nullable UUID counterpartyProfile) {
        try {
            sink.record(player, name, action, amount, balanceAfter, incoming, counterparty, counterpartyName,
                    profile, counterpartyProfile);
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Could not report bank action '" + action + "' for " + name, e);
        }
    }

    private static UUID profileOf(String accountId) {
        return BankService.profileOf(accountId);
    }

    private static boolean isCoop(String accountId) {
        return accountId.startsWith("c:");
    }
}
