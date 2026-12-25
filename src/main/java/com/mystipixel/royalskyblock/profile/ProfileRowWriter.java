package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.data.ProfileRows;
import com.mystipixel.royalskyblock.data.Storage;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Every write to a player's {@code profile_data} row, so a background save can never land on top of a
 * later one. Each write takes a ticket when its data is captured; a background write runs only if no
 * later ticket was taken for the same row. Call everything except the background task from the main thread.
 */
final class ProfileRowWriter {

    private record Key(UUID profileId, UUID player) {
    }

    // latest ticket taken for one row; also the lock a row's write holds while it runs
    private static final class Slot {
        final AtomicLong latest = new AtomicLong();
        // the newest queued data not yet written, so a read before the write lands still gets it
        volatile @Nullable Pending pending;
        // a background write is running, so how it ends is not known yet
        volatile boolean writing;
        // callers waiting to hear that a write covering their ticket landed
        final ConcurrentLinkedQueue<Waiter> waiters = new ConcurrentLinkedQueue<>();

        // A write for `ticket` finished: it covers every earlier capture of the row too.
        void settle(long ticket, boolean written) {
            waiters.removeIf(waiter -> {
                if (waiter.ticket() > ticket) {
                    return false;
                }
                waiter.written().complete(written);
                return true;
            });
        }
    }

    private record Waiter(long ticket, CompletableFuture<Boolean> written) {
    }

    private record Pending(long ticket, ProfileData data, ProfileRows to) {
    }

    private final Storage storage;
    private final Executor background;
    private final AtomicLong tickets = new AtomicLong();
    private final Map<Key, Slot> slots = new ConcurrentHashMap<>();

    ProfileRowWriter(Storage storage, Executor background) {
        this.storage = storage;
        this.background = background;
    }

    // Writes now. Waits only if a background write of this same row is mid-flight, so it lands after it.
    boolean saveNow(UUID profileId, UUID player, ProfileData data) {
        return saveNow(profileId, player, data, storage::saveProfileData);
    }

    boolean saveNow(UUID profileId, UUID player, ProfileData data, ProfileRows to) {
        long ticket = tickets.incrementAndGet();
        Slot slot = take(new Key(profileId, player), ticket);
        synchronized (slot) {
            boolean written = false;
            try {
                written = to.write(profileId, player, data);
            } finally {
                slot.settle(ticket, written);
            }
            return written;
        }
    }

    void deleteNow(UUID profileId, UUID player) {
        long ticket = tickets.incrementAndGet();
        Slot slot = take(new Key(profileId, player), ticket);
        synchronized (slot) {
            try {
                storage.deleteProfileData(profileId, player);
            } finally {
                slot.settle(ticket, false);   // what they captured is not in the store
            }
        }
    }

    // data must already be captured (serialized) by the caller; only the storage write is deferred
    void saveLater(UUID profileId, UUID player, ProfileData data) {
        saveLater(profileId, player, data, storage::saveProfileData, null);
    }

    /**
     * As {@link #saveLater(UUID, UUID, ProfileData)}. The result completes, on whichever thread wrote, once
     * this data or a later capture of the same row is in the store: true if that write succeeded. Never
     * completes exceptionally.
     */
    CompletableFuture<Boolean> saveLaterTracked(UUID profileId, UUID player, ProfileData data) {
        return saveLaterTracked(profileId, player, data, storage::saveProfileData);
    }

    CompletableFuture<Boolean> saveLaterTracked(UUID profileId, UUID player, ProfileData data, ProfileRows to) {
        CompletableFuture<Boolean> written = new CompletableFuture<>();
        saveLater(profileId, player, data, to, written);
        return written;
    }

    /**
     * Something else writes the row from here on: queued saves of it are skipped, and whoever waits for one hears
     * how that write ended. Waits for a save that is running.
     */
    void handOff(UUID profileId, UUID player, CompletableFuture<Boolean> written) {
        long ticket = tickets.incrementAndGet();
        Slot slot = take(new Key(profileId, player), ticket);
        synchronized (slot) {
            // only to let a running write finish
        }
        written.whenComplete((ok, error) -> slot.settle(ticket, error == null && ok));
    }

    private void saveLater(UUID profileId, UUID player, ProfileData data, ProfileRows to,
                           @Nullable CompletableFuture<Boolean> written) {
        Key key = new Key(profileId, player);
        long ticket = tickets.incrementAndGet();
        slots.compute(key, (k, existing) -> {
            Slot slot = existing != null ? existing : new Slot();
            slot.latest.set(ticket);
            slot.pending = new Pending(ticket, data, to);
            if (written != null) {
                slot.waiters.add(new Waiter(ticket, written));
            }
            return slot;
        });
        try {
            background.execute(() -> writeIfCurrent(key, ticket, data, to));
        } catch (RuntimeException rejected) {
            if (written != null) {
                written.complete(false);
            }
            throw rejected;
        }
    }

    /** The newest data queued for the row and not yet written, or null. Safe from any thread. */
    @Nullable ProfileData pending(UUID profileId, UUID player) {
        Slot slot = slots.get(new Key(profileId, player));
        Pending pending = slot != null ? slot.pending : null;
        return pending != null ? pending.data() : null;
    }

    // atomic with a queued forget, which must not drop a slot this ticket is being set on
    private Slot take(Key key, long ticket) {
        return slots.compute(key, (k, existing) -> {
            Slot slot = existing != null ? existing : new Slot();
            slot.latest.set(ticket);
            slot.pending = null;
            return slot;
        });
    }

    // a missing slot means the player's rows were dropped after a newer save, which counts as superseded
    private void writeIfCurrent(Key key, long ticket, ProfileData data, ProfileRows to) {
        Slot slot = slots.get(key);
        if (slot == null) {
            return;
        }
        synchronized (slot) {
            if (slot.latest.get() != ticket) {
                return;   // superseded: the later write answers anyone waiting on this one
            }
            boolean written = false;
            slot.writing = true;
            try {
                written = to.write(key.profileId(), key.player(), data);
            } finally {
                slot.writing = false;
                slot.settle(ticket, written);
            }
            if (written) {
                // under the map's lock, like take(), so a save queued meanwhile is not cleared
                slots.computeIfPresent(key, (k, current) -> {
                    Pending pending = current.pending;
                    if (pending != null && pending.ticket() == ticket) {
                        current.pending = null;
                    }
                    return current;
                });
            }
        }
    }

    // Drop a player's tickets after their final save (on quit or at shutdown). Runs on the storage thread behind
    // everything queued so far, which still gets written: a switch may have queued another profile's row. Keeps any
    // row a newer session (a quick rejoin) has taken a ticket on since.
    void forgetQueued(UUID player) {
        forgetQueued(player, false);
    }

    /** @param keepFailed keeps the rows whose write failed, for {@link #writeFailed} */
    void forgetQueued(UUID player, boolean keepFailed) {
        long upTo = tickets.get();
        background.execute(() -> {
            for (Key key : List.copyOf(slots.keySet())) {
                if (key.player().equals(player)) {
                    slots.computeIfPresent(key, (k, slot) -> {
                        if (slot.latest.get() > upTo || keepFailed && slot.pending != null) {
                            return slot;
                        }
                        slot.settle(Long.MAX_VALUE, false);
                        return null;
                    });
                }
            }
        });
    }

    /** Writes what is left of the player's rows because its write failed; false when something still is. Storage thread. */
    boolean writeFailed(UUID player) {
        boolean all = true;
        for (Map.Entry<Key, Slot> entry : slots.entrySet()) {
            Pending pending = entry.getValue().pending;
            if (entry.getKey().player().equals(player) && pending != null) {
                writeIfCurrent(entry.getKey(), pending.ticket(), pending.data(), pending.to());
                all &= entry.getValue().pending == null;
            }
        }
        return all;
    }

    /** Drops them: the player's session here is over, and another server may have written these rows since. */
    void dropFailed(UUID player) {
        for (Key key : List.copyOf(slots.keySet())) {
            if (key.player().equals(player)) {
                slots.computeIfPresent(key, (k, slot) -> {
                    slot.settle(Long.MAX_VALUE, false);
                    return null;
                });
            }
        }
    }

    // Once the storage thread was stopped: what it never got to is not in the store. A write it could not
    // finish in time answers for itself when it ends.
    void abandonQueued() {
        for (Slot slot : slots.values()) {
            if (!slot.writing) {
                slot.settle(Long.MAX_VALUE, false);
            }
        }
    }

    int trackedRows() {
        return slots.size();
    }
}
