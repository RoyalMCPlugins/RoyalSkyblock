package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.ProfileRows;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.network.PlayerSwitches;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Swaps a player's live state per profile: inventory, ender chest, XP and vitals (in
 * {@code profile_data}), plus eco progression via the eco bridge. Item arrays use Bukkit's object
 * stream so slot positions round-trip exactly. Main thread only.
 */
public final class PlayerStateService {

    private static final double DEFAULT_MAX_HEALTH = 20.0;
    private static final int[] EMPTY_SLOTS = new int[0];

    private final RoyalSkyblockPlugin plugin;
    private final Storage storage;

    // Players whose last load couldn't decode their saved items. save() refuses to run for them, so the
    // empty replacement inventory never overwrites the stored row. Cleared on the next successful load.
    private final java.util.Set<UUID> loadFailed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final CarriedNotes notes = new CarriedNotes();

    private final ProfileRowWriter rows;

    public PlayerStateService(RoyalSkyblockPlugin plugin, Storage storage) {
        this.plugin = plugin;
        this.storage = storage;
        this.rows = new ProfileRowWriter(storage, plugin::writeAsync);
    }

    ProfileRowWriter rows() {
        return rows;
    }

    CarriedNotes notes() {
        return notes;
    }

    // with several servers, a save counts only while this one has the player
    private ProfileRows target(Player player) {
        PlayerSwitches network = plugin.network();
        return network == null ? storage::saveProfileData : network.rows(player.getUniqueId());
    }

    /**
     * What the player carries, for a write outside this class that is their last here; saves still queued are
     * skipped. Null when it may not be saved. Main thread.
     *
     * @param written how that write ends
     */
    @Nullable ProfileData lastState(Player player, UUID profileId, CompletableFuture<Boolean> written) {
        ProfileData data = capture(player, profileId);
        if (data != null) {
            rows.handOff(profileId, player.getUniqueId(), written);
        }
        return data;
    }

    /** Takes off the player everything {@link #lastState} saved. */
    void empty(Player player) {
        ItemStack[] carried = player.getInventory().getContents();
        ItemStack[] left = new ItemStack[carried.length];
        // what stays belongs to them or another plugin, see keepWithPlayer; nothing is restored, so nothing is displaced
        keepWithPlayer(left, carried, externallyManagedSlots(), PlayerStateService::keptAcrossProfiles);
        player.getInventory().setContents(left);
        player.getEnderChest().clear();
        player.setLevel(0);
        player.setExp(0f);
        player.updateInventory();
    }

    /** Capture the player's current state into {@code profileId}'s saved data + eco shadow. */
    public boolean save(Player player, UUID profileId) {
        ProfileData data = capture(player, profileId);
        if (data == null) {
            return false;
        }
        boolean written = rows.saveNow(profileId, player.getUniqueId(), data, target(player));
        plugin.eco().save(player.getUniqueId(), profileId);
        // the native bank is keyed by (profile, player), so it is already per-profile
        return written;
    }

    /**
     * Like {@link #save}, but the row is written on the storage thread, after anything already queued there; until
     * it lands, {@link #savedData} returns it. For quits and profile switches. Main thread.
     */
    public CompletableFuture<Boolean> saveQueued(Player player, UUID profileId) {
        return queue(player, profileId);
    }

    // Captures now and queues the row write. The result is false when there was nothing that may be saved.
    private CompletableFuture<Boolean> queue(Player player, UUID profileId) {
        ProfileData data = capture(player, profileId);
        if (data == null) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> written = rows.saveLaterTracked(profileId, player.getUniqueId(), data, target(player));
        plugin.eco().save(player.getUniqueId(), profileId);
        return written;
    }

    /** A save of this row that is still queued, or null. Any thread. */
    public @Nullable ProfileData pendingData(UUID profileId, UUID player) {
        return rows.pending(profileId, player);
    }

    /** The player's saved row of a profile, including a queued save not yet written. Any thread. */
    public @Nullable ProfileData savedData(UUID profileId, UUID player) {
        ProfileData queued = rows.pending(profileId, player);
        return queued != null ? queued : storage.getProfileData(profileId, player);
    }

    /**
     * A note as the database holds it: blank if there is none, null if nothing is saved. Throws a StorageException
     * when it can't be read, or a newer save of the row has not been written. Storage thread.
     */
    @Nullable String storedNote(UUID player, UUID profileId, String key) {
        requireWritten(player, profileId);
        Map<String, String> stored = storage.getStoredNotes(profileId, player);
        requireWritten(player, profileId);
        return stored == null ? null : stored.getOrDefault(key, "");
    }

    private void requireWritten(UUID player, UUID profileId) {
        if (rows.pending(profileId, player) != null) {
            throw new com.mystipixel.royalskyblock.data.StorageException("A save of profile " + profileId + " for "
                    + player + " is not written yet", null);
        }
    }

    /**
     * Like {@link #save}, but only the capture runs here; the row is written on the storage thread, and
     * skipped if a later save of the same row happened first. Main thread.
     */
    public CompletableFuture<Boolean> saveInBackground(Player player, UUID profileId) {
        if (profileId == null || loadFailed.contains(player.getUniqueId())) {
            return CompletableFuture.completedFuture(false);   // already reported at load; save() reports it on quit
        }
        return queue(player, profileId);
    }

    // The row to write, or null when none may be written (nothing to save, load failed, or an item would
    // not serialize; eco progression is still saved in that last case).
    private @Nullable ProfileData capture(Player player, UUID profileId) {
        if (profileId == null) {
            return null;
        }
        if (loadFailed.contains(player.getUniqueId())) {
            plugin.getLogger().severe("Refusing to save profile " + profileId + " for " + player.getName()
                    + ": their last profile load failed to deserialize, so what they are carrying is the"
                    + " emptied fallback, not their real inventory. The stored row is being kept.");
            return null;
        }
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot : externallyManagedSlots()) {
            if (slot < contents.length) {
                contents[slot] = null;
            }
        }
        for (int slot = 0; slot < contents.length; slot++) {
            if (keptAcrossProfiles(contents[slot])) {
                contents[slot] = null;   // belongs to the player, not the profile
            }
        }
        byte[] inventory = serialize(contents);
        byte[] enderChest = serialize(player.getEnderChest().getContents());

        // A null blob means serialization failed (an item Bukkit can't write). load() reads null as an empty
        // profile, so keep the last good row instead of wiping it.
        if (inventory == null || enderChest == null) {
            plugin.getLogger().severe("Refusing to save profile " + profileId + " for " + player.getName()
                    + ": item serialization failed, so the previous save is being kept. "
                    + "This session's inventory changes are NOT saved; check the error above for the item.");
            plugin.eco().save(player.getUniqueId(), profileId);   // progression is unaffected, still save it
            return null;
        }
        return new ProfileData(
                inventory,
                enderChest,
                player.getLevel(),
                player.getExp(),
                player.getHealth(),
                player.getFoodLevel(),
                player.getSaturation(),
                notes.toSave(player.getUniqueId(), profileId));
    }

    // effects this long are kept up by a plugin or an admin, not brewed; clearing them would switch a perk off
    private static final int KEPT_EFFECT_TICKS = 24 * 60 * 60 * 20;

    /** Drops what a player would otherwise carry from one profile to the next: potion effects and absorption. */
    public void clearCarriedOver(Player player) {
        for (org.bukkit.potion.PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            if (!effect.isInfinite() && effect.getDuration() < KEPT_EFFECT_TICKS) {
                player.removePotionEffect(effect.getType());
            }
        }
        player.setAbsorptionAmount(0);
    }

    /** Load {@code profileId}'s saved data (or a fresh slate) onto the player, plus its eco shadow. */
    public void load(Player player, UUID profileId) {
        load(player, profileId, null);
    }

    /**
     * Apply a profile's saved state. {@code preloaded} is the row already read off-thread by
     * {@code ProfileManager.preload}; pass null to read it here (the fallback path).
     */
    public void load(Player player, UUID profileId, ProfileData preloaded) {
        if (profileId == null) {
            return;
        }
        ProfileData data = preloaded != null ? preloaded : savedData(profileId, player.getUniqueId());
        if (data == null) {
            data = ProfileData.fresh();
        }

        int size = player.getInventory().getSize();
        ItemStack[] restored = data.inventory() == null ? new ItemStack[size] : deserialize(data.inventory());
        ItemStack[] chest = data.enderChest() == null ? null : deserialize(data.enderChest());
        // Read-side twin of the null-blob guard in save(): give empty containers for the session, flag the
        // player so save() keeps the stored row, and tell them.
        if ((data.inventory() != null && restored == null) || (data.enderChest() != null && chest == null)) {
            loadFailed.add(player.getUniqueId());
            notes.forget(player.getUniqueId());
            player.getInventory().clear();
            player.getEnderChest().clear();
            player.updateInventory();
            plugin.getLogger().severe("Could not deserialize saved items of profile " + profileId + " for "
                    + player.getName() + ". Their inventory is empty for this session and will NOT be saved"
                    + " over the stored one: the row is intact; check the error above for the cause.");
            return;
        }
        loadFailed.remove(player.getUniqueId());
        notes.loaded(player.getUniqueId(), profileId, data.notes());
        List<ItemStack> displaced = keepWithPlayer(restored, player.getInventory().getContents(),
                externallyManagedSlots(), PlayerStateService::keptAcrossProfiles);
        player.getInventory().setContents(restored);
        for (ItemStack item : displaced) {
            for (ItemStack left : player.getInventory().addItem(item).values()) {
                player.getWorld().dropItem(player.getLocation(), left);
            }
        }
        if (chest == null) {
            player.getEnderChest().clear();
        } else {
            player.getEnderChest().setContents(chest);
        }

        player.setLevel(Math.max(0, data.expLevel()));
        player.setExp(clamp01(data.expProgress()));
        player.setFoodLevel(Math.max(0, Math.min(20, data.food())));
        player.setSaturation(Math.max(0f, data.saturation()));
        player.setHealth(Math.max(1.0, Math.min(data.health(), DEFAULT_MAX_HEALTH)));

        plugin.eco().load(player.getUniqueId(), profileId);
        player.updateInventory();
    }

    /**
     * Items carrying this key (BYTE 1) are another plugin's own, such as a menu item pinned to the hotbar:
     * they are left out of every saved profile and stay in the inventory through a switch.
     */
    public static final org.bukkit.NamespacedKey KEEP_ACROSS_PROFILES =
            new org.bukkit.NamespacedKey("royalskyblock", "keep_across_profiles");

    /**
     * Puts what belongs to the player rather than the profile into {@code restored}: the live contents of
     * slots another plugin manages (never saved, so restoring over them would delete or copy the item), and
     * tagged items, back in their slot. A tagged item saved in the row by an older version is dropped from it,
     * since the player carries the real one. Returns the tagged items whose slot the profile uses.
     */
    static <T> List<T> keepWithPlayer(T[] restored, T[] carried, int[] managedSlots,
                                      java.util.function.Predicate<T> tagged) {
        for (int slot = 0; slot < restored.length; slot++) {
            if (tagged.test(restored[slot])) {
                restored[slot] = null;
            }
        }
        java.util.Set<Integer> managed = new java.util.HashSet<>();
        for (int slot : managedSlots) {
            if (slot < restored.length && slot < carried.length) {
                restored[slot] = carried[slot];
                managed.add(slot);
            }
        }
        List<T> displaced = new java.util.ArrayList<>();
        for (int slot = 0; slot < carried.length; slot++) {
            if (managed.contains(slot) || !tagged.test(carried[slot])) {
                continue;
            }
            if (slot < restored.length && restored[slot] == null) {
                restored[slot] = carried[slot];
            } else {
                displaced.add(carried[slot]);
            }
        }
        return displaced;
    }

    static boolean keptAcrossProfiles(@Nullable ItemStack item) {
        if (item == null || item.isEmpty() || !item.hasItemMeta()) {
            return false;
        }
        Byte flag = item.getItemMeta().getPersistentDataContainer()
                .get(KEEP_ACROSS_PROFILES, org.bukkit.persistence.PersistentDataType.BYTE);
        return flag != null && flag == 1;
    }

    // Hotbar slots (1-9) owned by another plugin (e.g. RoyalJoin), left out of the profile snapshot so
    // a pinned item isn't captured into one profile and handed back on another.
    private int[] externallyManagedSlots() {
        List<Integer> configured = plugin.conf().getIntegerList("profile.externally-managed-hotbar-slots");
        if (configured.isEmpty()) {
            return EMPTY_SLOTS;
        }
        return configured.stream()
                .filter(slot -> slot >= 1 && slot <= 9)
                .mapToInt(slot -> slot - 1)
                .toArray();
    }

    /** What loading a profile takes off them, as {@link #itemsOf} lists a saved row. The stacks are copies. */
    List<ItemStack> carried(Player player) {
        List<ItemStack> out = new java.util.ArrayList<>();
        ItemStack[] inventory = player.getInventory().getContents().clone();
        for (int slot : externallyManagedSlots()) {
            if (slot < inventory.length) {
                inventory[slot] = null;   // stays where it is
            }
        }
        for (ItemStack[] items : new ItemStack[][]{inventory, player.getEnderChest().getContents()}) {
            for (ItemStack item : items) {
                if (item != null && !item.getType().isAir() && !keptAcrossProfiles(item)) {
                    out.add(item.clone());
                }
            }
        }
        return out;
    }

    /**
     * Every item in a saved row (inventory then ender chest, empty slots dropped), for a coop payout.
     * Null if the row can't be decoded, which callers must treat as "keep the row", never "nothing there".
     */
    public List<ItemStack> itemsOf(ProfileData data) {
        List<ItemStack> out = new java.util.ArrayList<>();
        for (byte[] blob : new byte[][]{data.inventory(), data.enderChest()}) {
            if (blob == null) {
                continue;
            }
            ItemStack[] items = deserialize(blob);
            if (items == null) {
                return null;
            }
            for (ItemStack item : items) {
                if (item != null && !item.getType().isAir() && !keptAcrossProfiles(item)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    /** A row holding only {@code items}: what is left of a payout that did not fit. Null on failure. */
    public ProfileData leftoverRow(List<ItemStack> items) {
        return leftoverRow(items, Map.of());
    }

    /** As above, with the notes of the row it replaces; null leaves the stored ones. */
    public ProfileData leftoverRow(List<ItemStack> items, @Nullable Map<String, String> notes) {
        byte[] blob = serialize(items.toArray(new ItemStack[0]));
        return blob == null ? null : new ProfileData(blob, null, 0, 0f, DEFAULT_MAX_HEALTH, 20, 5f, notes);
    }

    private byte[] serialize(ItemStack[] items) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             BukkitObjectOutputStream out = new BukkitObjectOutputStream(bytes)) {
            out.writeInt(items.length);
            for (ItemStack item : items) {
                out.writeObject(item);
            }
            out.flush();
            return bytes.toByteArray();
        } catch (Exception e) {
            plugin.getLogger().severe("Could not serialize items: " + e.getMessage());
            return null;
        }
    }

    // the stored items, or null when the blob can't be read; callers must not treat that as empty
    private ItemStack[] deserialize(byte[] data) {
        try (BukkitObjectInputStream in = new BukkitObjectInputStream(new ByteArrayInputStream(data))) {
            int length = in.readInt();
            ItemStack[] items = new ItemStack[length];
            for (int i = 0; i < length; i++) {
                items[i] = (ItemStack) in.readObject();
            }
            return items;
        } catch (Exception e) {
            plugin.getLogger().severe("Could not deserialize items: " + e.getMessage());
            return null;
        }
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(0.9999f, v));
    }
}
