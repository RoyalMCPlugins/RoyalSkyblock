package com.mystipixel.royalskyblock.world.asp.loaders;

import com.infernalsuite.asp.api.exceptions.UnknownWorldException;
import com.infernalsuite.asp.api.loaders.SlimeLoader;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Wraps the real loader and records how each world's most recent save went. ASP's
 * {@code saveWorld} on a loaded world catches and logs a failed {@link SlimeLoader#saveWorld} and
 * returns normally, so {@code AspIslandWorldService} checks the outcome here instead.
 */
public final class SaveTrackingLoader implements SlimeLoader, AutoCloseable {

    /** Asked before every write and delete. */
    @FunctionalInterface
    public interface SaveGuard {
        /** Throws when the world must not be written from this server. */
        void check(String worldName) throws IOException;

        /** As {@link #check}, before a world is deleted. */
        default void checkDelete(String worldName) throws IOException {
        }
    }

    /** One save's outcome. {@code sequence} orders saves across threads; {@code error} is null on success. */
    public record Outcome(long sequence, @Nullable IOException error) {
    }

    private final SlimeLoader delegate;
    private final SaveGuard guard;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<String, Outcome> lastSave = new ConcurrentHashMap<>();

    public SaveTrackingLoader(SlimeLoader delegate) {
        this(delegate, worldName -> {
        });
    }

    public SaveTrackingLoader(SlimeLoader delegate, SaveGuard guard) {
        this.delegate = delegate;
        this.guard = guard;
    }

    /** A number no save has used yet: saves that finish after this call record a larger one. */
    public long mark() {
        return sequence.incrementAndGet();
    }

    /** The latest save of {@code worldName} to finish after {@code mark}, or null if none has. */
    public @Nullable Outcome outcomeSince(String worldName, long mark) {
        Outcome outcome = lastSave.get(worldName);
        return outcome != null && outcome.sequence() > mark ? outcome : null;
    }

    /**
     * Throws unless {@code worldName} was written after {@code mark}. No write at all is a failure too: ASP
     * only logs it when a world can't be serialized, and never gets as far as the loader.
     */
    public void requireSaved(String worldName, long mark) throws IOException {
        Outcome outcome = outcomeSince(worldName, mark);
        if (outcome == null) {
            throw new IOException("nothing was written, see the error logged above");
        }
        if (outcome.error() != null) {
            throw outcome.error();
        }
    }

    @Override
    public void saveWorld(String worldName, byte[] serializedWorld) throws IOException {
        try {
            guard.check(worldName);
            delegate.saveWorld(worldName, serializedWorld);
            lastSave.put(worldName, new Outcome(sequence.incrementAndGet(), null));
        } catch (IOException e) {
            lastSave.put(worldName, new Outcome(sequence.incrementAndGet(), e));
            throw e;
        } catch (RuntimeException e) {
            lastSave.put(worldName, new Outcome(sequence.incrementAndGet(), new IOException(e.getMessage(), e)));
            throw e;
        }
    }

    @Override
    public void deleteWorld(String worldName) throws UnknownWorldException, IOException {
        guard.checkDelete(worldName);
        delegate.deleteWorld(worldName);
        lastSave.remove(worldName);
    }

    @Override
    public byte[] readWorld(String worldName) throws UnknownWorldException, IOException {
        return delegate.readWorld(worldName);
    }

    @Override
    public boolean worldExists(String worldName) throws IOException {
        return delegate.worldExists(worldName);
    }

    @Override
    public List<String> listWorlds() throws IOException {
        return delegate.listWorlds();
    }

    @Override
    public void close() throws Exception {
        if (delegate instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }
}
