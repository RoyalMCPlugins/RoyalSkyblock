package com.mystipixel.royalskyblock.takeover;

import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import com.mystipixel.royalskyblock.takeover.EcoMove.Mode;
import com.mystipixel.royalskyblock.takeover.EcoMove.State;
import com.mystipixel.royalskyblock.takeover.EcoMove.Step;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Moves eco data that is still under a player's own id onto a profile they may be using: what a plugin has that was off
 * when their first profile took over the rest ({@link EcoTakeOver}), and what staff ask for.
 *
 * <p>Only while the player logs in, so nothing they do can change the profile meanwhile. What both sides hold is
 * stored first, then the profile is written, and only once it has arrived is the player's own value emptied. After a
 * crash the two values tell how far it came. If they tell nothing, because something else changed one, it is left to
 * staff. While eco may still write, the player is not let in.
 */
public final class EcoMoves {

    /** In {@link TakeOver#plugins()}: the server copied eco data between ids since, so an own value can be a copy. */
    public static final String COPIED = "*";

    private static final Duration WAIT = Duration.ofSeconds(10);
    // how long another server that stopped halfway may still be writing
    private static final long OTHER_SERVER_MILLIS = 6 * 60_000;

    private final PlayerValues eco;
    private final Storage storage;
    private final BooleanSupplier automatic;
    private final String server;
    private final Logger logger;
    private final Object[] locks = new Object[64];

    /** As for {@link EcoTakeOver}. */
    public EcoMoves(PlayerValues eco, Storage storage, BooleanSupplier automatic, String server, Logger logger) {
        this.eco = eco;
        this.storage = storage;
        this.automatic = automatic;
        this.server = server;
        this.logger = logger;
        java.util.Arrays.setAll(locks, i -> new Object());
    }

    private Object lock(UUID player) {
        return locks[Math.floorMod(player.hashCode(), locks.length)];
    }

    /**
     * Off the main thread, while the player logs in and is on no server. Throws {@link StorageException} when the login
     * has to be refused.
     *
     * @param usable whether the profile is still the player's and may take what they had before
     * @param start  whether something new may be started; what was started is finished either way
     */
    public void beforeLogin(UUID player, @Nullable TakeOver first, Predicate<UUID> usable, boolean start) {
        synchronized (lock(player)) {
            EcoMove move = storage.findEcoMove(player);
            try {
                if (move != null && move.wanted()) {
                    move = start ? wanted(move, first, usable) : null;
                } else if (start && (move == null || move.steps().values().stream().noneMatch(Step::open))) {
                    move = later(player, move, first, usable);
                }
            } catch (StorageException e) {
                throw e;
            } catch (Exception e) {
                // nothing was written yet, so they can play and it is tried again next time
                logger.warning("The eco data " + player + " still has under their own id could not be looked at: " + e);
                return;
            }
            if (move == null) {
                return;
            }
            try {
                carryOut(move, first, usable);
            } catch (StorageException e) {
                throw e;
            } catch (Exception e) {
                throw new StorageException("Could not finish moving eco data of " + player + " to profile "
                        + move.profile(), e);
            }
        }
    }

    // --- staff ---

    /** What one key has on both sides, as eco gives it; null for nothing. */
    public record Line(@Nullable Object own, @Nullable Object profile, @Nullable String moved) {
    }

    /** Everything still under the player's own id, by key. As last saved. */
    public Map<String, Line> look(UUID player, UUID profile, @Nullable TakeOver first, @Nullable EcoMove move)
            throws Exception {
        Map<String, PlayerValues.Value> own = eco.stored(player);
        Map<String, PlayerValues.Value> there = eco.stored(EcoProfileBridge.shadowUuid(player, profile));
        Map<String, Line> out = new TreeMap<>();
        own.forEach((key, value) -> {
            if (!waitsToBeEmptied(first, key)) {
                String moved = movedAlready(first, move, key, value);
                out.put(key, new Line(value.raw(), there.containsKey(key) ? there.get(key).raw() : null,
                        moved.equals("0") ? null : moved));
            }
        });
        return out;
    }

    /** Has it done when the player next logs in here. False when something is on its way for them already. */
    public boolean ask(UUID player, UUID profile, Set<String> keys, Mode mode) {
        synchronized (lock(player)) {
            EcoMove was = storage.findEcoMove(player);
            if (was != null && was.steps().values().stream().anyMatch(Step::open)) {
                return false;
            }
            Map<String, Step> steps = was == null ? new LinkedHashMap<>() : new LinkedHashMap<>(was.steps());
            new TreeSet<>(keys).forEach(key -> steps.put(key, Step.wanted(mode,
                    steps.containsKey(key) ? steps.get(key).moved() : "0")));
            return storage.saveEcoMove(new EcoMove(player, profile, server, server, steps, after(was)), was);
        }
    }

    public @Nullable EcoMove pending(UUID player) {
        return storage.findEcoMove(player);
    }

    /**
     * Drops what was not started and what is unclear; both values stay as they are. False if there was nothing.
     *
     * @param all drops the rest as well, with what is known about how far it came
     */
    public boolean cancel(UUID player, boolean all) {
        synchronized (lock(player)) {
            EcoMove move = storage.findEcoMove(player);
            if (move == null) {
                return false;
            }
            Map<String, Step> left = new LinkedHashMap<>(move.steps());
            Set<String> begun = new TreeSet<>();
            boolean any = false;
            for (Map.Entry<String, Step> entry : move.steps().entrySet()) {
                State state = entry.getValue().state();
                if (all) {
                    left.remove(entry.getKey());
                } else if (state == State.WANTED || state == State.UNCLEAR) {
                    drop(left, entry.getKey());
                } else {
                    continue;
                }
                any = true;
                if (state != State.WANTED) {
                    begun.add(EcoTakeOver.plugin(entry.getKey()));
                }
            }
            TakeOver first = begun.isEmpty() ? null : storage.findTakeOver(player);
            if (first != null && !first.plugins().containsAll(begun)) {
                // the profile may have it already, so it mustn't start again by itself
                storage.updateTakeOver(first.withPlugins(begun));
            }
            if (any) {
                store(move, left);
            }
            return any;
        }
    }

    // out of the list, but what is known of a part that was moved before stays known
    private static void drop(Map<String, Step> steps, String key) {
        Step step = steps.get(key);
        if (step.moved().equals("0")) {
            steps.remove(key);
        } else {
            steps.put(key, step.as(State.LEFT));
        }
    }

    private static Set<String> asked(EcoMove move) {
        return move.steps().entrySet().stream().filter(e -> e.getValue().state() == State.WANTED)
                .map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
    }

    // --- what to move ---

    // what plugins have that were not there when the first profile took over the rest
    private @Nullable EcoMove later(UUID player, @Nullable EcoMove was, @Nullable TakeOver first,
                                    Predicate<UUID> usable) throws Exception {
        if (first == null || first.plugins().contains(COPIED) || !automatic.getAsBoolean()) {
            return null;
        }
        Set<String> plugins = eco.keys().stream().map(EcoTakeOver::plugin).collect(Collectors.toCollection(TreeSet::new));
        plugins.removeAll(first.plugins());
        if (plugins.isEmpty()) {
            return null;
        }
        settle(player);
        Set<String> keys = eco.stored(player).keySet().stream().filter(k -> plugins.contains(EcoTakeOver.plugin(k)))
                .filter(k -> was == null || !was.steps().containsKey(k))
                .collect(Collectors.toCollection(TreeSet::new));
        EcoMove move = keys.isEmpty() || !usable.test(first.profile()) ? null
                : prepare(player, first.profile(), keys, k -> Mode.FILL, first, was);
        if (move == null) {
            // not looked at again; what is left is for staff
            storage.updateTakeOver(first.withPlugins(plugins));
        }
        return move;
    }

    private @Nullable EcoMove wanted(EcoMove move, @Nullable TakeOver first, Predicate<UUID> usable) throws Exception {
        if (!move.server().equals(server)) {
            return null;   // the other one may have plugins this one hasn't
        }
        Set<String> asked = asked(move);
        EcoMove ready = null;
        if (usable.test(move.profile())) {
            ready = prepare(move.player(), move.profile(), asked, key -> move.steps().get(key).mode(), first, move);
        }
        if (ready == null) {
            logger.warning("Nothing was moved of the eco data staff asked for: " + move.player() + " has none of "
                    + asked + " that profile " + move.profile() + " can take.");
            Map<String, Step> left = new LinkedHashMap<>(move.steps());
            asked.forEach(key -> drop(left, key));
            store(move, left);
        }
        return ready;
    }

    // Stores what both sides hold and what the profile is to have. Null when nothing can be moved.
    private @Nullable EcoMove prepare(UUID player, UUID profile, Set<String> keys,
                                      java.util.function.Function<String, Mode> modes, @Nullable TakeOver first,
                                      @Nullable EcoMove was) throws Exception {
        UUID target = EcoProfileBridge.shadowUuid(player, profile);
        settle(player);
        settle(target);
        Map<String, PlayerValues.Value> own = eco.stored(player);
        Map<String, PlayerValues.Value> there = eco.stored(target);
        Map<String, Step> steps = was == null ? new LinkedHashMap<>() : new LinkedHashMap<>(was.steps());
        if (was != null) {
            asked(was).forEach(key -> drop(steps, key));
        }
        boolean any = false;
        for (String key : keys) {
            PlayerValues.Value from = own.get(key);
            PlayerValues.Value to = there.get(key);
            Mode mode = modes.apply(key);
            if (from == null || waitsToBeEmptied(first, key) || to != null && mode == Mode.FILL) {
                continue;
            }
            String moved = movedAlready(first, was, key, from);
            Step step = new Step(State.WRITING, mode, from.text(), moved, to == null ? "" : to.text(), "");
            Object after = after(from.raw(), step.less(), mode == Mode.ADD && to != null ? to.raw() : null);
            if (after != null) {
                steps.put(key, new Step(step.state(), mode, step.own(), moved, step.before(), text(after, from)));
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        return save(new EcoMove(player, profile, server, server, steps, after(was)), was);
    }

    // the first profile has it, and the own value is only still there because it could not be emptied yet
    private static boolean waitsToBeEmptied(@Nullable TakeOver first, String key) {
        return first != null && !first.done() && first.moved().containsKey(key);
    }

    // of a number that grew under the player's own id while it was moved, the part that did reach a profile
    private static String movedAlready(@Nullable TakeOver first, @Nullable EcoMove move, String key,
                                       PlayerValues.Value own) {
        Step known = move == null ? null : move.steps().get(key);
        if (known != null && (known.state() == State.LEFT || known.state() == State.WANTED)
                && !known.moved().equals("0")) {
            return known.moved();
        }
        TakeOver.Moved moved = first == null ? null : first.moved().get(key);
        if (moved == null || !moved.left() || !moved.text().startsWith("n") || !(own.raw() instanceof Number)) {
            return "0";
        }
        return moved.text().substring(1);
    }

    /** {@code own} less {@code moved}, plus {@code add} if given. Null when that can't be worked out or is nothing. */
    static @Nullable Object after(Object own, String moved, @Nullable Object add) {
        if (moved.equals("0") && add == null) {
            return own;
        }
        if (!(own instanceof Number) || add != null && !(add instanceof Number)) {
            return null;
        }
        try {
            BigDecimal rest = new BigDecimal(own.toString()).subtract(new BigDecimal(moved));
            if (rest.signum() <= 0) {
                return null;
            }
            BigDecimal sum = add == null ? rest : rest.add(new BigDecimal(add.toString()));
            return switch (own) {
                case Integer i -> sum.intValueExact();
                case Long l -> sum.longValueExact();
                case BigDecimal b -> sum;
                case Double d -> sum.doubleValue();
                case Float f -> sum.floatValue();
                default -> null;
            };
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    // --- moving it ---

    private void carryOut(EcoMove started, @Nullable TakeOver first, Predicate<UUID> usable) throws Exception {
        EcoMove move = started;
        UUID player = move.player();
        UUID target = EcoProfileBridge.shadowUuid(player, move.profile());
        Set<String> known = eco.keys();
        // not here: its plugin is off or another server keeps it, so nobody can change it here either
        Predicate<String> here = key -> known.contains(key) && (!eco.local(key) || started.server().equals(server));
        Map<String, Step> steps = new LinkedHashMap<>(move.steps());
        if (steps.entrySet().stream().noneMatch(e -> here.test(e.getKey()) && active(e.getValue()))) {
            return;
        }
        if (!move.writer().equals(server) && System.currentTimeMillis() - move.at() < OTHER_SERVER_MILLIS
                && steps.values().stream().anyMatch(s -> s.state() == State.WRITING)) {
            throw new IllegalStateException("server " + move.writer() + " may still be writing it");
        }

        settle(player);
        settle(target);
        Map<String, PlayerValues.Value> own = eco.stored(player);
        Map<String, PlayerValues.Value> there = eco.stored(target);
        boolean writable = usable.test(move.profile());
        Map<String, Object> writes = new LinkedHashMap<>();
        for (Map.Entry<String, Step> entry : steps.entrySet()) {
            String key = entry.getKey();
            Step step = entry.getValue();
            if (step.state() != State.WRITING || !here.test(key) || text(there, key).equals(step.after())
                    || !text(there, key).equals(step.before()) || !text(own, key).equals(step.own())) {
                continue;
            }
            Object add = step.mode() == Mode.ADD && there.containsKey(key) ? there.get(key).raw() : null;
            Object after = after(own.get(key).raw(), step.less(), add);
            if (writable && after != null && text(after, own.get(key)).equals(step.after())) {
                writes.put(key, after);
            }
        }
        if (!writes.isEmpty()) {
            if (move == started) {
                // others go by this time when they find it unfinished
                move = save(new EcoMove(player, move.profile(), move.server(), server, steps, after(move)), move);
            }
            for (Map.Entry<String, Object> write : writes.entrySet()) {
                eco.change(target, write.getKey(), steps.get(write.getKey()).before(), write.getValue());
            }
            settle(target);
            there = eco.stored(target);
        }
        for (Map.Entry<String, Step> entry : Map.copyOf(steps).entrySet()) {
            String key = entry.getKey();
            Step step = entry.getValue();
            if (step.state() != State.WRITING || !here.test(key)) {
                continue;
            }
            boolean unchanged = text(own, key).equals(step.own());
            if (unchanged && text(there, key).equals(step.after())) {
                steps.put(key, step.as(State.ARRIVED));
            } else if (unchanged && text(there, key).equals(step.before())) {
                drop(steps, key);
                logger.severe((writable ? "eco did not save " + key + " on profile " + move.profile() + " of " + player
                        : key + " of " + player + " can't go to profile " + move.profile() + ", which isn't theirs any more")
                        + ". Nothing was moved; it is still under the player's own id.");
            } else {
                steps.put(key, step.as(State.UNCLEAR));
                logger.severe(key + " of " + player + " changed while it was moved to profile " + move.profile()
                        + ", so it is left as it is: /is admin ecodata shows both sides.");
            }
        }
        // before anything is emptied: from here on the profile's value counts
        move = store(move, steps);
        eco.forget(target);
        if (move == null) {
            return;
        }

        Set<String> moved = new TreeSet<>();
        Set<String> emptied = new TreeSet<>();
        try {
            for (Map.Entry<String, Step> entry : steps.entrySet()) {
                if (entry.getValue().state() == State.ARRIVED && here.test(entry.getKey())) {
                    eco.empty(player, entry.getKey(), entry.getValue().own());
                }
            }
            settle(player);
            own = eco.stored(player);
            for (Map.Entry<String, Step> entry : Map.copyOf(steps).entrySet()) {
                String key = entry.getKey();
                Step step = entry.getValue();
                if (step.state() != State.ARRIVED || !here.test(key) || text(own, key).equals(step.own())) {
                    continue;
                }
                moved.add(key);
                if (!own.containsKey(key)) {
                    steps.remove(key);
                    emptied.add(key);
                } else {
                    boolean number = step.own().startsWith("n") && own.get(key).raw() instanceof Number;
                    if (number) {
                        steps.put(key, new Step(State.LEFT, step.mode(), "", step.own().substring(1), "", ""));
                    } else {
                        steps.remove(key);
                    }
                    logger.warning(key + " of " + player + " changed under their own id while it was moved to profile "
                            + move.profile() + ", which has what was there before. " + own.get(key).raw()
                            + " is left under their own id.");
                }
            }
            eco.forget(player);
        } catch (Exception e) {
            logger.warning("The eco data of " + player + " that was moved could not be emptied yet; trying again when"
                    + " they next log in: " + e);
        }
        if (!moved.isEmpty()) {
            store(move, steps);
            if (first != null && emptied.stream().anyMatch(k -> first.moved().containsKey(k))) {
                storage.updateTakeOver(first.without(emptied));
            }
            logger.info("Moved eco data of " + player + " to profile " + move.profile() + ": "
                    + String.join(", ", moved));
        }
    }

    private static boolean active(Step step) {
        return step.state() == State.WRITING || step.state() == State.ARRIVED;
    }

    private static String text(Map<String, PlayerValues.Value> values, String key) {
        PlayerValues.Value value = values.get(key);
        return value == null ? "" : value.text();
    }

    // the text eco's own values have, which ValueText can't tell for what eco hands out as an object of its own
    private static String text(Object after, PlayerValues.Value own) {
        return after == own.raw() ? own.text() : ValueText.of(after);
    }

    // null when nothing is left
    private @Nullable EcoMove store(EcoMove move, Map<String, Step> steps) {
        if (!steps.isEmpty()) {
            return save(new EcoMove(move.player(), move.profile(), move.server(), move.writer(), steps, after(move)), move);
        }
        if (!storage.deleteEcoMove(move)) {
            throw changed(move.player());
        }
        return null;
    }

    private EcoMove save(EcoMove move, @Nullable EcoMove was) {
        if (!storage.saveEcoMove(move, was)) {
            throw changed(move.player());
        }
        return move;
    }

    private static StorageException changed(UUID player) {
        return new StorageException("The eco data on its way for " + player + " was changed from another server", null);
    }

    // now, but never the same again: it is what tells two versions apart
    private static long after(@Nullable EcoMove was) {
        long now = System.currentTimeMillis();
        return was == null ? now : Math.max(now, was.at() + 1);
    }

    // nothing waiting to be written, and eco reads it again from the database
    private void settle(UUID id) throws Exception {
        if (!eco.settle(id, WAIT)) {
            throw new IllegalStateException("eco is still writing " + id);
        }
        eco.forget(id);
    }
}
