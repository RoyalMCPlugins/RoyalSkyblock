package com.mystipixel.royalskyblock.profile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Rate limit for on-demand saves. Callers store money elsewhere at once, so a save that waits is a window in
// which a crash gives items back: the saves of one action go through, and only a flood waits for the cooldown.
// Whatever can't be saved at once folds into one trailing save, so the newest state is still written. Main
// thread only.
final class SaveRequests {

    enum Decision { NOW, DEFERRED, COALESCED }

    // saves a player may have in a row; one comes back per cooldown. A bazaar "sell all" is one trade, a tick
    // or so apart, per item type, and an inventory holds up to 36 types.
    static final int BURST = 40;
    // requests this close together are one action (a sale of several item types) and share a save
    static final long TICK_MILLIS = 50L;

    // the saves left right after the last one, and when that was
    private record Budget(double left, long lastSave) {
    }

    private final long cooldownMillis;
    private final Map<UUID, Budget> budgets = new HashMap<>();
    private final Map<UUID, Long> pendingDueAt = new HashMap<>();

    SaveRequests(long cooldownMillis) {
        this.cooldownMillis = cooldownMillis;
    }

    Decision request(UUID player, long now) {
        Long dueAt = pendingDueAt.get(player);
        // a deferred save long overdue never ran (a reload cancels scheduled tasks): don't wait on it forever
        if (dueAt != null && now < dueAt + cooldownMillis) {
            return Decision.COALESCED;
        }
        pendingDueAt.remove(player);
        long wait = waitMillis(player, now);
        if (wait > 0) {
            pendingDueAt.put(player, now + wait);
            return Decision.DEFERRED;
        }
        spend(player, now);
        return Decision.NOW;
    }

    private long waitMillis(UUID player, long now) {
        Budget budget = budgets.get(player);
        if (budget == null) {
            return 0L;
        }
        double missing = 1.0 - left(budget, now);
        long untilNextSave = missing <= 0 ? 0L : (long) Math.ceil(missing * cooldownMillis);
        long untilNextTick = budget.lastSave() + TICK_MILLIS - now;
        // never more than the cooldown, also when the clock was set back
        return Math.min(cooldownMillis, Math.max(untilNextSave, untilNextTick));
    }

    private double left(Budget budget, long now) {
        double back = Math.max(0L, now - budget.lastSave()) / (double) cooldownMillis;
        return Math.min(BURST, budget.left() + back);
    }

    private void spend(UUID player, long now) {
        Budget budget = budgets.get(player);
        double left = budget == null ? BURST : left(budget, now);
        budgets.put(player, new Budget(Math.max(0.0, left - 1.0), now));
    }

    // how long a DEFERRED save waits
    long remainingMillis(UUID player, long now) {
        Long dueAt = pendingDueAt.get(player);
        return dueAt == null ? 0L : Math.max(0L, dueAt - now);
    }

    // players whose folded save has not had its turn yet
    List<UUID> deferred() {
        return List.copyOf(pendingDueAt.keySet());
    }

    // The deferred save's turn. False if it was dropped meanwhile (the player quit).
    boolean due(UUID player, long now) {
        if (pendingDueAt.remove(player) == null) {
            return false;
        }
        spend(player, now);
        return true;
    }

    // on quit: the quit save covers anything pending
    void forget(UUID player) {
        pendingDueAt.remove(player);
        budgets.remove(player);
    }

    int tracked() {
        return budgets.size();
    }
}
