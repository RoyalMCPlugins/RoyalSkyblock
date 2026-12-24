package com.mystipixel.royalskyblock.util;

import org.bukkit.plugin.IllegalPluginAccessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReloadSafeTasksTest {

    // a scheduler that can lose its tasks, as a reload makes Bukkit's do, or refuse new ones, as at disable
    private static final class FakeTicks implements ReloadSafeTasks.Ticks {
        private List<Runnable> once = new ArrayList<>();
        private final List<Runnable> repeating = new ArrayList<>();
        private boolean refusing;

        @Override
        public void next(Runnable task) {
            if (refusing) {
                throw new IllegalPluginAccessException("disabled");
            }
            once.add(task);
        }

        @Override
        public void async(Runnable task) {
            next(task);
        }

        @Override
        public Runnable repeat(Runnable task) {
            repeating.add(task);
            return () -> repeating.remove(task);
        }

        void tick() {
            List<Runnable> now = once;
            once = new ArrayList<>();
            now.forEach(Runnable::run);
            List.copyOf(repeating).forEach(Runnable::run);
        }

        void cancelAll() {
            once.clear();
            repeating.clear();
        }
    }

    private final FakeTicks ticks = new FakeTicks();
    private final ReloadSafeTasks tasks = new ReloadSafeTasks(ticks, Logger.getLogger("test"));
    private final List<String> ran = new ArrayList<>();

    @Test
    @DisplayName("jobs cancelled by a reload run after it, once and in order")
    void reloadKeepsJobs() {
        tasks.next(() -> ran.add("a"));
        tasks.async(() -> ran.add("b"));
        ticks.cancelAll();
        tasks.resume();
        tasks.resume();   // scheduled twice
        ticks.tick();
        ticks.tick();
        assertEquals(List.of("a", "b"), ran);
    }

    @Test
    @DisplayName("a job per tick goes on where it was after a reload, and ends")
    void reloadKeepsRepeatingJob() {
        int[] steps = {0};
        tasks.everyTick(() -> ++steps[0] == 3);
        ticks.tick();
        ticks.cancelAll();
        ticks.tick();
        assertEquals(1, steps[0]);
        tasks.resume();
        tasks.resume();
        ticks.tick();
        assertEquals(2, steps[0], "not two timers");
        ticks.tick();
        ticks.tick();
        tasks.resume();
        ticks.tick();
        assertEquals(3, steps[0]);
    }

    @Test
    @DisplayName("what the last tick never ran is run at disable, also when the scheduler refused it")
    void closeRunsWhatIsLeft() {
        tasks.next(() -> ran.add("posted"));
        ticks.refusing = true;
        tasks.next(() -> ran.add("refused"));
        tasks.next(() -> {
            throw new IllegalStateException("one bad job");
        });
        tasks.next(() -> ran.add("after the bad one"));
        tasks.async(() -> ran.add("async"));
        tasks.close();
        assertEquals(List.of("posted", "refused", "after the bad one"), ran);

        ticks.tick();   // the tick that was still scheduled finds nothing
        tasks.next(() -> ran.add("late"));
        assertEquals(List.of("posted", "refused", "after the bad one", "late"), ran);
    }

    @Test
    @DisplayName("at disable, an answer that starts another step can be waited for again")
    void runWaitingKeepsLaterJobs() {
        ticks.refusing = true;
        tasks.next(() -> {
            ran.add("reserved");
            tasks.next(() -> ran.add("finished"));
        });
        tasks.runWaiting();
        assertEquals("reserved", ran.get(0));
        tasks.runWaiting();
        assertEquals(List.of("reserved", "finished"), ran);
    }
}
