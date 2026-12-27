package com.mystipixel.royalskyblock.profile;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;

/** Callers of a tracked save, until the row write that covers what they asked for has ended. Main thread only. */
final class SaveAnswers {

    private final Map<UUID, List<CompletableFuture<Boolean>>> waiting = new HashMap<>();
    private final Executor mainThread;
    private final BiFunction<UUID, UUID, CompletableFuture<Boolean>> landed;
    // answers on their way, by the future that decides them
    private final Map<CompletableFuture<Boolean>, CompletableFuture<Boolean>> asking = new ConcurrentHashMap<>();

    /**
     * @param mainThread runs an answer on the main thread; at once when already there
     * @param landed     whether the last row written for a profile and player is in the database
     */
    SaveAnswers(Executor mainThread, BiFunction<UUID, UUID, CompletableFuture<Boolean>> landed) {
        this.mainThread = mainThread;
        this.landed = landed;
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
        tell(callers, write);
    }

    /** As above, for a write to {@code profile}'s row: true is told only once that is in the database. */
    void answerWith(UUID player, UUID profile, CompletableFuture<Boolean> write) {
        List<CompletableFuture<Boolean>> callers = waiting.remove(player);
        if (callers == null) {
            return;
        }
        CompletableFuture<Boolean> stored = write.thenCompose(ok -> Boolean.TRUE.equals(ok)
                ? landed.apply(profile, player) : CompletableFuture.completedFuture(false));
        CompletableFuture<Boolean> told = tell(callers, stored);
        asking.put(stored, told);
        told.whenComplete((ok, error) -> asking.remove(stored));
    }

    /** Gives the answers still on their way until {@code max}, then tells false. At disable, once nothing is written. */
    void finish(Duration max) {
        try {
            CompletableFuture.allOf(asking.values().toArray(new CompletableFuture[0]))
                    .get(max.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            // told below
        }
        List.copyOf(asking.keySet()).forEach(stored -> stored.complete(false));
    }

    private CompletableFuture<Boolean> tell(List<CompletableFuture<Boolean>> callers,
                                            CompletableFuture<Boolean> write) {
        return write.whenComplete((ok, error) -> {
            boolean written = error == null && Boolean.TRUE.equals(ok);
            mainThread.execute(() -> callers.forEach(caller -> caller.complete(written)));
        });
    }
}
