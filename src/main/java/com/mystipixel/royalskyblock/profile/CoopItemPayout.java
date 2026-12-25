package com.mystipixel.royalskyblock.profile;

import java.util.List;
import java.util.function.Predicate;

/**
 * Hands a former coop member their carried items. What doesn't fit is written back as the new coop row; if
 * that write fails the items handed over are taken back, so the payout (which stays owed, on the original
 * row) can never be paid twice. Main thread. Generic over the item type so it can be tested without a server.
 */
final class CoopItemPayout {

    enum Result {
        /** everything fit: the coop row is deleted and the payout is settled */
        ALL_GIVEN,
        /** some fit; the rest is now the coop row and stays owed */
        PARTIAL,
        /** the rest couldn't be stored: nothing was given, the original row stays owed */
        ROLLED_BACK
    }

    /** The player's inventory and ender chest. */
    interface Pockets<T> {
        /** a copy of both, to put back with {@link #restore} */
        Object snapshot();

        void restore(Object snapshot);

        /** add to the inventory, then the ender chest; returns what fit in neither */
        List<T> add(List<T> items);
    }

    private CoopItemPayout() {
    }

    /**
     * @param saveCurrent   saves the profile the player is on (with whatever their pockets hold now); false if that
     *                      failed, which hands nothing over
     * @param storeLeftover writes what didn't fit as the coop row; false if it couldn't be serialized or saved
     * @param deleteRow     deletes the coop row once everything was handed over
     */
    static <T> Result deliver(List<T> items, Pockets<T> pockets, java.util.function.BooleanSupplier saveCurrent,
                              Predicate<List<T>> storeLeftover, Runnable deleteRow) {
        return deliver(items, pockets, saveCurrent, storeLeftover, () -> {
            deleteRow.run();
            return true;
        });
    }

    /** As above, but when {@code emptyRow} says that the row still holds the items, they are taken back too. */
    static <T> Result deliver(List<T> items, Pockets<T> pockets, java.util.function.BooleanSupplier saveCurrent,
                              Predicate<List<T>> storeLeftover, java.util.function.BooleanSupplier emptyRow) {
        Object before = pockets.snapshot();
        List<T> left = pockets.add(items);
        // save the current profile before touching the coop row, so a crash can at worst duplicate the items,
        // never lose them
        boolean saved = saveCurrent.getAsBoolean();
        if (saved && left.isEmpty() && emptyRow.getAsBoolean()) {
            return Result.ALL_GIVEN;
        }
        if (saved && !left.isEmpty() && storeLeftover.test(left)) {
            return Result.PARTIAL;
        }
        // the original full row is kept and stays owed: take back what was handed over, and save that
        pockets.restore(before);
        saveCurrent.getAsBoolean();
        return Result.ROLLED_BACK;
    }
}
