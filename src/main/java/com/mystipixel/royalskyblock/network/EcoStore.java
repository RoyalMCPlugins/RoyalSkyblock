package com.mystipixel.royalskyblock.network;

import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import com.willfp.eco.core.EcoPlugin;
import com.willfp.eco.core.data.keys.PersistentDataKey;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.UUID;

/**
 * What a hand-over and the first profile need from eco, which keeps skills, coins and the like: whether everything
 * of a profile has reached the database, and a way to drop what is in memory. eco has no API for either, so this
 * reads its profile handler.
 */
public final class EcoStore {

    private final Object handler;
    private final Object writer;
    private final Object shared;
    private final Object local;
    private final Method flush;
    private final Method hasPending;
    private final Method inFlight;
    private final Method unload;

    private EcoStore(Plugin eco) throws ReflectiveOperationException {
        this.handler = call(eco, "getProfileHandler");
        this.writer = call(handler, "getProfileWriter");
        this.shared = call(handler, "getDefaultHandler");
        this.local = call(handler, "getLocalHandler");
        this.flush = method(writer, "flush");
        this.hasPending = method(writer, "hasPending", UUID.class);
        this.inFlight = method(shared, "hasWritesInFlight", UUID.class);
        this.unload = method(handler, "unloadProfile", UUID.class);
    }

    /** Null when this eco works differently. */
    public static @Nullable EcoStore of(@Nullable Plugin eco) {
        if (eco == null) {
            return null;
        }
        try {
            EcoStore store = new EcoStore(eco);
            store.saved(new UUID(0, 0), new UUID(0, 0));
            return store;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static Method method(Object on, String name, Class<?>... types) throws NoSuchMethodException {
        Method method = on.getClass().getMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    private static Object call(Object on, String name) throws ReflectiveOperationException {
        return method(on, name).invoke(on);
    }

    /** Whether eco's data is in a database other servers can use too. */
    public boolean shared() {
        return shared != local;
    }

    /** Whether nothing of this profile still waits to be written. */
    boolean saved(UUID player, UUID profile) throws ReflectiveOperationException {
        return saved(EcoProfileBridge.shadowUuid(player, profile));
    }

    private boolean saved(UUID id) throws ReflectiveOperationException {
        // in the order a value travels, so one that moves on meanwhile is still seen
        return !(boolean) hasPending.invoke(writer, id) && !(boolean) inFlight.invoke(local, id)
                && !(boolean) inFlight.invoke(shared, id);
    }

    /** Has eco start writing now what it would write in its next interval. */
    void flush() throws ReflectiveOperationException {
        flush.invoke(writer);
    }

    /** Waits until {@link #saved}; false when that takes longer than {@code max}. */
    boolean awaitSaved(UUID player, UUID profile, Duration max) throws ReflectiveOperationException {
        return awaitSaved(EcoProfileBridge.shadowUuid(player, profile), max);
    }

    /** As above, for the id eco keeps the data under. */
    public boolean awaitSaved(UUID id, Duration max) throws ReflectiveOperationException {
        long start = System.nanoTime();
        while (!saved(id)) {
            if (System.nanoTime() - start > max.toNanos()) {
                return false;
            }
            flush();
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** Drops the profile from memory, so it is read again: another server may have changed it. */
    void forget(UUID player, UUID profile) throws ReflectiveOperationException {
        forget(EcoProfileBridge.shadowUuid(player, profile));
    }

    /** As above, for the id eco keeps the data under. */
    public void forget(UUID id) throws ReflectiveOperationException {
        unload.invoke(handler, id);
    }

    /** Whether eco keeps this key on this server only: all of them do, or it is a local key or plugin. */
    public boolean local(PersistentDataKey<?> key) {
        if (!shared() || key.isLocal()) {
            return true;
        }
        EcoPlugin owner = EcoPlugin.getPlugin(key.getKey().getNamespace());
        return owner != null && owner.isUsingLocalStorage();
    }

    /** While eco brings its old data.yml over in the background: has it do this player now. */
    public void finishMigration(UUID player) throws ReflectiveOperationException {
        Object migration = call(handler, "getLiveMigration");
        if (migration != null) {
            method(migration, "ensureMigrated", UUID.class).invoke(migration, player);
        }
    }
}
