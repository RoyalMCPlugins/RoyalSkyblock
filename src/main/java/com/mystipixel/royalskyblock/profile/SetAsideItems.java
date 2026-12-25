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
 * well past the note at join means they played without the plugin. A crash rolls both back together. Main thread.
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

    boolean waiting(UUID player) {
        return away.contains(player);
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
        List<ItemStack> all = new ArrayList<>(stored(uuid));   // from an earlier time
        all.addAll(items);
        ProfileData row = state.leftoverRow(all);
        if (row == null || !state.rows().saveNow(id(uuid), uuid, row)) {
            throw new StorageException("What they carried from a time without RoyalSkyblock could not be put aside", null);
        }
        plugin.getLogger().warning(player.getName() + " played here while RoyalSkyblock was not running. " + count
                + " item stack(s) they carried are put aside: /is admin items " + player.getName());
        plugin.messages().send(player, "profile.items-aside", "count", String.valueOf(count));
    }

    /** Once their profile is loaded. */
    void loaded(Player player) {
        if (away.remove(player.getUniqueId())) {
            note(player);
            player.saveData();   // or a crash now would bring back both the items and the old note
        }
    }

    /** What is put aside for them; empty when nothing is. Throws {@link StorageException} when it can't be read. */
    public List<ItemStack> stored(UUID player) {
        ProfileData row = state.savedData(id(player), player);
        List<ItemStack> items = row == null ? List.of() : state.itemsOf(row);
        if (items == null) {
            throw new StorageException("The items put aside for " + player + " can't be read; they are kept", null);
        }
        return items;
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
        List<ItemStack> items = stored(uuid);
        if (active == null || items.isEmpty()) {
            return new Given(null, 0, items.size());
        }
        int[] left = {0};
        CoopItemPayout.Result result = CoopItemPayout.deliver(items, ProfileManager.pockets(player),
                () -> state.save(player, active),
                rest -> {
                    left[0] = rest.size();
                    ProfileData row = state.leftoverRow(rest);
                    return row != null && state.rows().saveNow(id(uuid), uuid, row);
                },
                () -> state.rows().deleteNow(id(uuid), uuid));
        if (result == CoopItemPayout.Result.ROLLED_BACK) {
            return new Given(new Reason("profile.errors.storage"), 0, items.size());
        }
        return new Given(null, items.size() - left[0], left[0]);
    }

    // a row like any profile's, under an id no profile has
    static UUID id(UUID player) {
        return UUID.nameUUIDFromBytes(("royalskyblock:set-aside:" + player).getBytes(StandardCharsets.UTF_8));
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
