package com.mystipixel.royalskyblock.util;

import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One-off jobs that must not get lost. EcoPlugin.reload() cancels every task of the plugin, also once at the
 * end of startup, and a stopping server runs none; jobs handed in here are kept until they have run, so
 * {@link #resume} can schedule them again after a reload and {@link #close} can run what is left at disable.
 */
public final class ReloadSafeTasks {

    /** Where jobs run; Bukkit's scheduler outside tests. Each method may refuse by throwing IllegalPluginAccessException. */
    interface Ticks {
        void next(Runnable task);

        void async(Runnable task);

        /** Runs the task every tick until the returned canceller is called. */
        Runnable repeat(Runnable task);
    }

    private abstract static class Job {
        abstract void schedule();

        /** At disable; nothing by default. */
        void finish() {
        }
    }

    private final Ticks ticks;
    private final Logger logger;
    // whoever removes a job from here runs it, so one scheduled twice still runs once
    private final Queue<Job> waiting = new ConcurrentLinkedQueue<>();
    private volatile boolean closed;

    public ReloadSafeTasks(Plugin plugin) {
        this(new BukkitTicks(plugin), plugin.getLogger());
    }

    ReloadSafeTasks(Ticks ticks, Logger logger) {
        this.ticks = ticks;
        this.logger = logger;
    }

    /** Runs {@code task} on the main thread next tick. After {@link #close} it runs at once on the calling thread. */
    public void next(Runnable task) {
        Job job = new Job() {
            @Override
            void schedule() {
                ticks.next(this::finish);
            }

            @Override
            void finish() {
                if (waiting.remove(this)) {
                    runLogged(task);
                }
            }
        };
        add(job);
        if (closed) {
            job.finish();
        }
    }

    /** Runs {@code task} off the main thread. Dropped if it has not started when the plugin is disabled. */
    public void async(Runnable task) {
        add(new Job() {
            @Override
            void schedule() {
                ticks.async(() -> {
                    if (waiting.remove(this)) {
                        runLogged(task);
                    }
                });
            }
        });
    }

    /** Runs {@code step} on the main thread every tick until it returns true. Main thread. */
    public void everyTick(BooleanSupplier step) {
        add(new Job() {
            private Runnable cancel;

            @Override
            void schedule() {
                if (cancel != null) {
                    cancel.run();
                }
                cancel = ticks.repeat(() -> {
                    if (step.getAsBoolean()) {
                        waiting.remove(this);
                        cancel.run();
                    }
                });
            }
        });
    }

    /** Schedules everything still waiting again. Call from createTasks(), which follows every reload. Main thread. */
    public void resume() {
        for (Job job : waiting) {
            schedule(job);
        }
    }

    /** Runs the {@link #next} jobs still waiting. Plugin disable, main thread. */
    public void close() {
        closed = true;
        runWaiting();
    }

    /**
     * As {@link #close}, but jobs handed in later still wait for the main thread, so this can be called again
     * for them. Plugin disable, main thread.
     */
    public void runWaiting() {
        for (Job job : waiting) {
            job.finish();
        }
    }

    private void add(Job job) {
        waiting.add(job);
        schedule(job);
    }

    private void schedule(Job job) {
        if (closed) {
            return;
        }
        try {
            job.schedule();
        } catch (IllegalPluginAccessException disabling) {
            // stays waiting: close() runs it
        }
    }

    private void runLogged(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "A scheduled job failed", e);
        }
    }

    private record BukkitTicks(Plugin plugin) implements Ticks {
        @Override
        public void next(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public void async(Runnable task) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public Runnable repeat(Runnable task) {
            BukkitTask running = Bukkit.getScheduler().runTaskTimer(plugin, task, 0L, 1L);
            return running::cancel;
        }
    }
}
