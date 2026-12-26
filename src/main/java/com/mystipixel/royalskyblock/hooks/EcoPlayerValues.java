package com.mystipixel.royalskyblock.hooks;

import com.mystipixel.royalskyblock.network.EcoStore;
import com.mystipixel.royalskyblock.takeover.PlayerValues;
import com.mystipixel.royalskyblock.takeover.ValueText;
import com.willfp.eco.core.Eco;
import com.willfp.eco.core.config.interfaces.Config;
import com.willfp.eco.core.data.PlayerProfile;
import com.willfp.eco.core.data.Profile;
import com.willfp.eco.core.data.keys.PersistentDataKey;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** {@link PlayerValues} on eco. The calls that eco only has since 2026.48 are looked up by name. */
public final class EcoPlayerValues implements PlayerValues {

    private static final String OWN_NAMESPACE = "royalskyblock";

    // what a plugin reads under the player's own id whatever profile they are on: moving it would only lose it there
    private static final Set<String> ACCOUNT_KEYS = Set.of("ecominions:placed_minions");

    private final EcoStore store;
    private final Method readAll;
    private final Method compute;

    private EcoPlayerValues(EcoStore store) throws NoSuchMethodException {
        this.store = store;
        this.readAll = Eco.class.getMethod("readAllProfileValuesForKeys", Set.class, Collection.class);
        this.compute = Profile.class.getMethod("compute", PersistentDataKey.class, UnaryOperator.class);
    }

    /** Null when this eco works differently. */
    public static @Nullable EcoPlayerValues of(@Nullable Plugin eco) {
        EcoStore store = EcoStore.of(eco);
        try {
            return store == null ? null : new EcoPlayerValues(store);
        } catch (NoSuchMethodException older) {
            return null;
        }
    }

    /** Whether eco's data is in a database that other servers can use too. */
    public boolean shared() {
        return store.shared();
    }

    @Override
    public Set<String> keys() {
        return byName().keySet();
    }

    @Override
    public boolean local(String key) {
        PersistentDataKey<?> found = byName().get(key);
        return found != null && store.local(found);
    }

    @Override
    public Map<String, Value> stored(UUID id) throws ReflectiveOperationException {
        Map<String, Value> out = new LinkedHashMap<>();
        for (Map.Entry<PersistentDataKey<?>, Object> entry : read(id, byName().values()).entrySet()) {
            String text = text(entry.getValue());
            if (!text.equals(text(entry.getKey().getDefaultValue()))) {
                out.put(entry.getKey().getKey().toString(), new Value(entry.getValue(), text));
            }
        }
        return out;
    }

    /** What the database holds under the id, by key. Throws when it can't be read. */
    public Map<PersistentDataKey<?>, Object> read(UUID id, Collection<PersistentDataKey<?>> keys)
            throws ReflectiveOperationException {
        Map<?, ?> found;
        try {
            found = (Map<?, ?>) readAll.invoke(Eco.get(), Set.of(id), keys);
        } catch (InvocationTargetException e) {
            throw new ReflectiveOperationException("eco could not read " + id, e.getCause());
        }
        Map<PersistentDataKey<?>, Object> out = new LinkedHashMap<>();
        found.forEach((key, values) -> {
            Object value = ((Map<?, ?>) values).get(id);
            if (value != null) {
                out.put((PersistentDataKey<?>) key, value);
            }
        });
        return out;
    }

    @Override
    public void write(UUID id, String key, Object value) {
        PlayerProfile.load(id).write(key(key), value);
    }

    @Override
    public void change(UUID id, String key, String text, Object value) throws ReflectiveOperationException {
        PersistentDataKey<Object> found = key(key);
        replace(id, found, text.isEmpty() ? text(found.getDefaultValue()) : text, value);
    }

    @Override
    public void empty(UUID id, String key, String text) throws ReflectiveOperationException {
        PersistentDataKey<Object> found = key(key);
        replace(id, found, text, found.getDefaultValue());
    }

    // eco writes whatever the function returns, and gives it the default when its read failed. So for a value that
    // isn't the expected one it has to throw, or eco could write that default over the real value.
    private void replace(UUID id, PersistentDataKey<Object> key, String expected, Object value)
            throws ReflectiveOperationException {
        UnaryOperator<Object> change = now -> {
            if (!text(now).equals(expected)) {
                throw new OtherValue();
            }
            return value;
        };
        try {
            compute.invoke(PlayerProfile.load(id), key, change);
        } catch (InvocationTargetException e) {
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof OtherValue) {
                    return;
                }
            }
            throw e;
        }
    }

    private static final class OtherValue extends RuntimeException {
        OtherValue() {
            super(null, null, false, false);
        }
    }

    @Override
    public boolean settle(UUID id, Duration max) throws ReflectiveOperationException {
        return store.awaitSaved(id, max);
    }

    @Override
    public void finishEcoMigration(UUID player) throws ReflectiveOperationException {
        store.finishMigration(player);
    }

    @Override
    public void forget(UUID id) throws ReflectiveOperationException {
        store.forget(id);
    }

    @SuppressWarnings("unchecked")
    private static PersistentDataKey<Object> key(String name) {
        PersistentDataKey<?> key = byName().get(name);
        if (key == null) {
            throw new IllegalStateException("eco no longer knows " + name);
        }
        return (PersistentDataKey<Object>) key;
    }

    private static Map<String, PersistentDataKey<?>> byName() {
        Map<String, PersistentDataKey<?>> out = new HashMap<>();
        for (PersistentDataKey<?> key : PersistentDataKey.values()) {
            if (!OWN_NAMESPACE.equals(key.getKey().getNamespace()) && !ACCOUNT_KEYS.contains(key.getKey().toString())) {
                out.put(key.getKey().toString(), key);
            }
        }
        return out;
    }

    private static String text(Object value) {
        return ValueText.of(plain(value));
    }

    private static Object plain(Object value) {
        return switch (value) {
            case Config config -> plain(config.toMap());
            case Map<?, ?> map -> {
                Map<String, Object> out = new HashMap<>();
                map.forEach((key, item) -> out.put(String.valueOf(key), plain(item)));
                yield out;
            }
            case Collection<?> list -> list.stream().map(EcoPlayerValues::plain).toList();
            case null, default -> value == null ? "" : value;
        };
    }
}
