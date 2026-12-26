package com.mystipixel.royalskyblock.takeover;

import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Moves what a player has in eco from before this plugin (coins, skills, pets) onto their first profile. eco keeps it
 * under the player's own id, while every read and write goes to the active profile, so without this it looks lost.
 *
 * <p>Runs while the player logs in, before they have a profile. The values are copied to an id made up for this one
 * attempt. Only once they are all in the database is that id stored as the one the first profile will get, and only
 * then are the player's own values emptied. An attempt that stops earlier leaves a copy nobody can open, and the next
 * login starts over with another id. That matters because eco may still write long after a login gave up waiting.
 */
public final class EcoTakeOver {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private final PlayerValues eco;
    private final Storage storage;
    private final BooleanSupplier automatic;
    private final String server;
    private final Logger logger;
    private final Object[] locks = new Object[64];

    /**
     * @param automatic whether new players' data may be moved; what has been started is finished either way
     * @param server    this server's id in the storage
     */
    public EcoTakeOver(PlayerValues eco, Storage storage, BooleanSupplier automatic, String server, Logger logger) {
        this.eco = eco;
        this.storage = storage;
        this.automatic = automatic;
        this.server = server;
        this.logger = logger;
        java.util.Arrays.setAll(locks, i -> new Object());
    }

    /**
     * Off the main thread, before the player's profiles open. Throws {@link StorageException} when the login has to be
     * refused; nothing is lost or half open then.
     *
     * @param first whether the player never had a profile
     * @param ready told the id of the first profile as soon as its data counts, before the player's own is emptied
     */
    public @Nullable TakeOver beforeLogin(UUID player, boolean first, Consumer<UUID> ready) {
        synchronized (locks[Math.floorMod(player.hashCode(), locks.length)]) {
            TakeOver known = storage.findTakeOver(player);
            if (known == null) {
                if (!first || !automatic.getAsBoolean()) {
                    return null;
                }
                try {
                    known = copy(player);
                } catch (StorageException e) {
                    throw e;
                } catch (Exception e) {
                    throw new StorageException("Could not move the eco data of " + player
                            + " to their first profile (profiles.take-over-eco-data)", e);
                }
                if (known == null) {
                    return null;
                }
            }
            ready.accept(known.profile());
            if (!known.done()) {
                try {
                    emptySource(known);
                } catch (Exception e) {
                    // the profile has everything and nobody reads the old values while this plugin runs
                    logger.warning("The old eco data of " + player + " could not be emptied yet; trying again when they"
                            + " next log in: " + e);
                }
            }
            return known;
        }
    }

    // null when there is nothing to move
    private @Nullable TakeOver copy(UUID player) throws Exception {
        eco.finishEcoMigration(player);
        if (!eco.settle(player, WAIT)) {
            throw new IllegalStateException("eco is still writing their data");
        }
        Set<String> plugins = eco.keys().stream().map(EcoTakeOver::plugin)
                .collect(Collectors.toCollection(TreeSet::new));
        Map<String, PlayerValues.Value> own = eco.stored(player);
        if (own.isEmpty()) {
            return storage.findTakeOver(player);   // another server may just have done it
        }
        UUID profile = UUID.randomUUID();
        Set<String> refused = unsaved(player, profile, own);
        if (!refused.isEmpty()) {
            // once more on another id; one value eco can't save must not keep the player out for good
            profile = UUID.randomUUID();
            Set<String> again = unsaved(player, profile, own);
            if (!refused.containsAll(again) || again.size() == own.size()) {
                throw new IllegalStateException("eco did not save " + again);   // it can't write at all
            }
            if (!again.isEmpty()) {
                logger.severe("eco can't save " + again + " of " + player + " again, so they stay under the player's"
                        + " own id and don't reach their first profile.");
                again.forEach(own::remove);
                profile = UUID.randomUUID();
                if (!unsaved(player, profile, own).isEmpty()) {
                    throw new IllegalStateException("eco did not save everything");
                }
            }
        }
        Map<String, TakeOver.Moved> moved = new LinkedHashMap<>();
        own.forEach((key, value) -> moved.put(key, new TakeOver.Moved(value.text(), eco.local(key))));
        TakeOver accepted = storage.addTakeOver(new TakeOver(player, profile, server, moved, plugins, false));
        if (accepted.profile().equals(profile)) {
            logger.info("Moved the eco data " + player + " had before to their first profile: "
                    + String.join(", ", moved.keySet()));
        }
        return accepted;
    }

    // Copies the values to the profile's data. Returns those that are not in the database as they should be.
    private Set<String> unsaved(UUID player, UUID profile, Map<String, PlayerValues.Value> values) throws Exception {
        UUID target = EcoProfileBridge.shadowUuid(player, profile);
        for (Map.Entry<String, PlayerValues.Value> value : values.entrySet()) {
            eco.write(target, value.getKey(), value.getValue().raw());
        }
        if (!eco.settle(target, WAIT)) {
            throw new IllegalStateException("eco did not write the profile in time");
        }
        Map<String, PlayerValues.Value> written = eco.stored(target);   // eco only logs a write it gave up on
        eco.forget(target);
        Set<String> out = new TreeSet<>();
        values.forEach((key, value) -> {
            PlayerValues.Value there = written.get(key);
            if (there == null || !there.text().equals(value.text())) {
                out.add(key);
            }
        });
        return out;
    }

    private void emptySource(TakeOver record) throws Exception {
        UUID player = record.player();
        if (!eco.settle(player, WAIT)) {
            throw new IllegalStateException("eco is still writing their data");
        }
        eco.forget(player);
        Set<String> known = eco.keys();
        Map<String, PlayerValues.Value> own = eco.stored(player);
        boolean all = true;
        Map<String, TakeOver.Moved> moved = new LinkedHashMap<>(record.moved());
        for (Map.Entry<String, TakeOver.Moved> value : record.moved().entrySet()) {
            String key = value.getKey();
            if (!known.contains(key) || value.getValue().local() && !record.server().equals(server)) {
                all = false;   // its plugin is off, or only the other server can reach it
                continue;
            }
            PlayerValues.Value there = own.get(key);
            if (there != null && there.text().equals(value.getValue().text())) {
                eco.empty(player, key, value.getValue().text());
            }
        }
        if (!eco.settle(player, WAIT)) {
            throw new IllegalStateException("eco did not write in time");
        }
        Map<String, PlayerValues.Value> left = eco.stored(player);
        for (Map.Entry<String, TakeOver.Moved> value : record.moved().entrySet()) {
            PlayerValues.Value there = left.get(value.getKey());
            if (there == null || value.getValue().local() && !record.server().equals(server)) {
                continue;
            }
            if (there.text().equals(value.getValue().text())) {
                all = false;
            } else {
                moved.put(value.getKey(), new TakeOver.Moved(value.getValue().text(), value.getValue().local(), true));
                logger.warning(value.getKey() + " of " + player + " changed under their own id while it was moved to"
                        + " their first profile. The profile has what was there before; " + there.raw()
                        + " is left under their own id.");
            }
        }
        eco.forget(player);
        if (all) {
            storage.updateTakeOver(new TakeOver(player, record.profile(), record.server(), moved, record.plugins(), true));
        }
    }

    static String plugin(String key) {
        return key.substring(0, key.indexOf(':'));
    }
}
