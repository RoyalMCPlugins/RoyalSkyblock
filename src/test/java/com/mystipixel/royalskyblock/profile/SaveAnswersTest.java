package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SaveAnswersTest {

    private final CompletableFuture<Boolean> landed = new CompletableFuture<>();
    private final UUID player = UUID.randomUUID();
    private final SaveAnswers answers = new SaveAnswers(Runnable::run, (profile, owner) -> landed);

    @Test
    void eachCallerGetsTheOutcomeOfTheWriteTheyWereHandedTo() {
        CompletableFuture<Boolean> before = new CompletableFuture<>();
        CompletableFuture<Boolean> after = new CompletableFuture<>();
        CompletableFuture<Boolean> first = new CompletableFuture<>();
        CompletableFuture<Boolean> second = new CompletableFuture<>();

        answers.add(player, before);
        answers.answerWith(player, first);
        answers.add(player, after);
        answers.answerWith(player, second);

        second.complete(true);
        assertFalse(before.isDone());
        first.complete(false);
        assertFalse(before.join());
        assertTrue(after.join());
    }

    @Test
    void aWriteThatThrowsCountsAsNotWritten() {
        CompletableFuture<Boolean> caller = new CompletableFuture<>();
        answers.add(player, caller);
        answers.answerWith(player, CompletableFuture.failedFuture(new IllegalStateException()));
        assertFalse(caller.join());
    }

    @Test
    void trueIsToldOnlyOnceTheRowIsInTheDatabase() {
        CompletableFuture<Boolean> caller = new CompletableFuture<>();
        answers.add(player, caller);
        answers.answerWith(player, UUID.randomUUID(), CompletableFuture.completedFuture(true));
        assertFalse(caller.isDone());
        landed.complete(true);
        assertTrue(caller.join());

        CompletableFuture<Boolean> failed = new CompletableFuture<>();
        answers.add(player, failed);
        answers.answerWith(player, UUID.randomUUID(), CompletableFuture.completedFuture(false));
        assertFalse(failed.join());
    }

    @Test
    void whatIsStillOnItsWayAtTheEndIsToldFalse() {
        CompletableFuture<Boolean> caller = new CompletableFuture<>();
        answers.add(player, caller);
        answers.answerWith(player, UUID.randomUUID(), CompletableFuture.completedFuture(true));
        answers.finish(java.time.Duration.ofMillis(20));
        assertFalse(caller.join());
    }

    @Test
    void otherPlayersKeepWaiting() {
        CompletableFuture<Boolean> other = new CompletableFuture<>();
        answers.add(UUID.randomUUID(), other);
        answers.answerWith(player, CompletableFuture.completedFuture(true));
        assertFalse(other.isDone());
    }
}
