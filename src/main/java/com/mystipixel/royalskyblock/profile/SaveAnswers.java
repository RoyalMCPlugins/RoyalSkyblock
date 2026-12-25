package com.mystipixel.royalskyblock.profile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Callers of a tracked save, until the row write that covers what they asked for has ended. Main thread only. */
final class SaveAnswers {

    private final Map<UUID, List<CompletableFuture<Boolean>>> waiting = new HashMap<>();
    private final Executor mainThread;

    /** @param mainThread runs an answer on the main thread; at once when already there */
    SaveAnswers(Executor mainThread) {
        this.mainThread = mainThread;
    }

    void add(UUID player, CompletableFuture<Boolean> caller) {
        waiting.computeIfAbsent(player, k -> new ArrayList<>()).add(caller);
    }

    /** Everyone waiting on this player's save now gets the outcome of {@code write}; later callers don't. */
    void answerWith(UUID player, CompletableFuture<Boolean> write) {
        List<CompletableFuture<Boolean>> callers = waiting.remove(player);
        if (callers == null) {
            return;
        }
        write.whenComplete((ok, error) -> {
            boolean written = error == null && Boolean.TRUE.equals(ok);
            mainThread.execute(() -> callers.forEach(caller -> caller.complete(written)));
        });
    }
}
