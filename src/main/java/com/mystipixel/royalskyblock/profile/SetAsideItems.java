package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.message.Reason;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;

/**
 * What players carried while the server ran without this plugin. Loading their profile replaces it, so it is stored
 * first, for staff to look at and hand over.
 *
 * <p>Every second each player's play time is noted on the player, in the same file as their inventory. A play time
 * well past the note at join means they played without the plugin. A crash rolls both back together.
 *
 * <p>Several servers, each with its own player files: what a player carried on one of them from before this plugin is
 * found by their last visit there, which was before they had any profile. Main thread.
 */
public final class SetAsideItems {

    // far more than the second between two notes, so lag or a reload is not mistaken for it
    static final int UNNOTED_TICKS = 200;

    private final RoyalSkyblockPlugin plugin;
    private final PlayerStateService state;
    private final NamespacedKey notedKey;
    private final Set<UUID> away = new HashSet<>();   // their profile isn't loaded yet

    SetAsideItems(RoyalSkyblockPlugin plugin, PlayerStateService state) {
        this.plugin = plugin;
        this.state = state;
        this.notedKey = new NamespacedKey("royalskyblock", "played");
    }

    /** Notes the play time of everyone online. */
    public void tick() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!away.contains(player.getUniqueId())) {
                note(player);
            }
        }
    }

    private void note(Player player) {
        player.getPersistentDataContainer().set(notedKey, PersistentDataType.INTEGER,
                player.getStatistic(Statistic.PLAY_ONE_MINUTE));   // in ticks, despite its name
    }

    /** First thing at join. */
    void joined(Player player) {
        Integer noted = player.getPersistentDataContainer().get(notedKey, PersistentDataType.INTEGER);
        if (playedWithout(noted, player.getStatistic(Statistic.PLAY_ONE_MINUTE))) {
            away.add(player.getUniqueId());
        }
    }

    // no note: they were last here before there was one, which says nothing
    static boolean playedWithout(@Nullable Integer noted, int played) {
        return noted != null && played - noted > UNNOTED_TICKS;
    }

    /** They left, or keep what they carry. */
    void forget(UUID player) {
        away.remove(player);
    }

    /**
     * Whether what they carry has to be stored before a profile is loaded over it.
     *
     * @param profileSince when they got their first profile, in epoch milliseconds; 0 if that isn't known
     */
    boolean waiting(Player player, long profileSince) {
        if (!player.getPersistentDataContainer().has(notedKey, PersistentDataType.INTEGER)
                && lastHereBefore(player.getLastPlayed(), profileSince)) {
            away.add(player.getUniqueId());
        }
        return away.contains(player.getUniqueId());
    }

    // lastPlayed: when this server last saved them, 0 if they were never here
    static boolean lastHereBefore(long lastPlayed, long profileSince) {
        return lastPlayed > 0 && lastPlayed < profileSince;
    }

    /**
     * Before the profile is loaded over what they carry: stores that, less what the profile holds anyway. Throws
     * {@link StorageException} when it can't be stored, and then nothing may be loaded.
     */
    void store(Player player, @Nullable ProfileData profile) {
        UUID uuid = player.getUniqueId();
        List<ItemStack> held = profile == null ? null : state.itemsOf(profile);
        List<ItemStack> items = without(state.carried(player), held == null ? List.of() : held,
                ItemStack::isSimilar, ItemStack::getAmount, ItemStack::setAmount);
        if (items.isEmpty()) {
            return;
        }
        int count = items.size();
        items.removeIf(item -> {
            if (state.leftoverRow(List.of(item)) != null) {
                return false;
            }
            plugin.getLogger().severe(player.getName() + " carried an item that can't be stored, so it is gone: " + item);
            return true;
        });
        Row row = row(uuid);   // may hold some from an earlier time
        List<ItemStack> all = new ArrayList<>(row.items());
        all.addAll(items);
        if (!write(row.id(), uuid, all)) {
            throw new StorageException("What they carried from a time without RoyalSkyblock could not be put aside", null);
        }
        plugin.getLogger().warning(player.getName() + " played here while RoyalSkyblock was not running. " + count
                + " item stack(s) they carried are put aside: /is admin items " + player.getName());
        plugin.messages().send(player, "profile.items-aside", "count", String.valueOf(count));
    }

    /**
     * Once their profile is loaded.
     *
     * @param stored whether what was put aside is on disk by now, and not only in eco's memory
     */
    void loaded(Player player, boolean stored) {
        if (away.remove(player.getUniqueId())) {
            note(player);
            if (stored) {
                player.saveData();   // or a crash now would bring back both the items and the old note
            }
        }
    }

    /** What is put aside for them; empty when nothing is. Throws {@link StorageException} when the store fails. */
    public List<ItemStack> stored(UUID player) {
        return row(player).items();
    }

    private record Row(UUID id, List<ItemStack> items) {
    }

    // the first row that can be read: one that can't is kept as it is, and the next one used
    private Row row(UUID player) {
        for (int n = 0; ; n++) {
            UUID id = id(player, n);
            ProfileData row = state.savedData(id, player);
            List<ItemStack> items = row == null ? List.of() : state.itemsOf(row);
            if (items != null) {
                return new Row(id, items);
            }
            plugin.getLogger().severe("Some items put aside for " + player + " can't be read. They are kept as " + id
                    + " in the saved profile data.");
        }
    }

    // an empty list too, rather than deleting the row: this way it is known whether it worked
    private boolean write(UUID id, UUID player, List<ItemStack> items) {
        ProfileData row = state.leftoverRow(items);
        return row != null && state.rows().saveNow(id, player, row);
    }

    /** How a hand-over went: {@code problem}, or the stacks given and those still waiting. */
    public record Given(@Nullable Reason problem, int given, int left) {
    }

    /** Hands it over into the profile they are on. What doesn't fit stays put aside. */
    public Given give(Player player) {
        ProfileManager profiles = plugin.profiles();
        Reason busy = profiles.holdBack(player);
        if (busy != null) {
            return new Given(busy, 0, 0);
        }
        UUID uuid = player.getUniqueId();
        UUID active = profiles.loadedActiveProfileId(uuid);
        Row row = row(uuid);
        List<ItemStack> items = row.items();
        if (active == null || items.isEmpty()) {
            return new Given(null, 0, items.size());
        }
        int[] left = {0};
        CoopItemPayout.Result result = CoopItemPayout.deliver(items, ProfileManager.pockets(player),
                () -> state.save(player, active),
                rest -> {
                    left[0] = rest.size();
                    return write(row.id(), uuid, rest);
                },
                () -> write(row.id(), uuid, List.of()));
        if (result == CoopItemPayout.Result.ROLLED_BACK) {
            return new Given(new Reason("profile.errors.storage"), 0, items.size());
        }
        return new Given(null, items.size() - left[0], left[0]);
    }

    // a row like any profile's, under an id no profile has
    static UUID id(UUID player, int n) {
        return UUID.nameUUIDFromBytes(("royalskyblock:set-aside:" + player + ":" + n).getBytes(StandardCharsets.UTF_8));
    }

    /** {@code carried} less {@code held}, counted item by item. {@code carried}'s own stacks are made smaller. */
    static <T> List<T> without(List<T> carried, List<T> held, BiPredicate<T, T> similar, ToIntFunction<T> amount,
                               ObjIntConsumer<T> setAmount) {
        int[] unmatched = held.stream().mapToInt(amount).toArray();
        List<T> rest = new ArrayList<>();
        for (T item : carried) {
            int left = amount.applyAsInt(item);
            for (int i = 0; i < unmatched.length && left > 0; i++) {
                if (unmatched[i] > 0 && similar.test(item, held.get(i))) {
                    int same = Math.min(left, unmatched[i]);
                    left -= same;
                    unmatched[i] -= same;
                }
            }
            if (left > 0) {
                setAmount.accept(item, left);
                rest.add(item);
            }
        }
        return rest;
    }
}
