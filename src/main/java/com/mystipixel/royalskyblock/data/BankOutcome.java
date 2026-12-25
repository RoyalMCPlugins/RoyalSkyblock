package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.message.Reason;
import org.jetbrains.annotations.Nullable;

/**
 * What a {@link Storage#bankTransaction} decided. A written outcome carries the account after the change and
 * the ledger entry stored with it; a refused one the account as it was and why (null when there was simply
 * nothing to do); a failed one nothing, because the store could not answer. A failure is {@code uncertain} when
 * the store failed after the change was ready to commit (the connection dropped around the commit), so it may
 * have been written: money must not be refunded on that, or it exists twice.
 */
public record BankOutcome(@Nullable BankAccount account, @Nullable String type, double amount, @Nullable String note,
                          @Nullable Reason refusal, boolean failed, boolean uncertain) {

    /** Store updated and add a ledger row; the row's balance is updated's. */
    public static BankOutcome write(BankAccount updated, String type, double amount, String note) {
        return new BankOutcome(updated, type, amount, note, null, false, false);
    }

    public static BankOutcome refuse(BankAccount current, @Nullable Reason why) {
        return new BankOutcome(current, null, 0, null, why, false, false);
    }

    /** This was written before, with this amount; nothing was written now. */
    public static BankOutcome repeated(BankAccount current, double amount) {
        return new BankOutcome(current, null, amount, null, null, false, false);
    }

    /** Failed and rolled back: nothing was written. */
    public static BankOutcome failure() {
        return new BankOutcome(null, null, 0, null, null, true, false);
    }

    /** Failed at or after the commit: the change may or may not have been written. */
    public static BankOutcome unknown() {
        return new BankOutcome(null, null, 0, null, null, true, true);
    }

    public boolean written() {
        return type != null;
    }
}
