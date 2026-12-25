package com.mystipixel.royalskyblock.listener;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.profile.Profile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Enforces a gamemode's {@code pickup-from-others: false}. Whatever a player drops, loses on death or throws is
 * marked with the profile it came from; a profile on such a gamemode can't pick up anything marked with another
 * one, including the same player's other profiles, and neither can hoppers and mobs on its island. The mark is
 * on the entity, never on the item. Items no player dropped (mobs, blocks, minions) are never marked.
 */
public final class ForeignItemListener implements Listener {

    private record Death(String mark, Location at, int tick, List<ItemStack> drops) {
    }

    private static final double DEATH_DROP_RANGE_SQUARED = 9;

    private final RoyalSkyblockPlugin plugin;
    private final NamespacedKey key;
    // the drops of a death spawn right after its event, with nothing that says whose they are
    private @Nullable Death lastDeath;
    // profiles of players quitting this tick: the server drops their cursor and crafting grid after the event
    private final Map<UUID, UUID> quitting = new HashMap<>();

    public ForeignItemListener(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "dropped_by");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (active()) {
            mark(event.getItemDrop(), markOf(event.getPlayer()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (event.getEntity() instanceof AbstractArrow arrow && arrow.getShooter() instanceof Player shooter && active()) {
            mark(arrow, markOf(shooter));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        lastDeath = active() && !event.getDrops().isEmpty()
                ? new Death(markOf(event.getEntity()), event.getEntity().getLocation(), Bukkit.getCurrentTick(),
                new ArrayList<>(event.getDrops())) : null;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent event) {
        ItemStack stack = event.getEntity().getItemStack();
        if (stack.getType() == Material.TRIDENT && active()) {
            // a returning loyalty trident whose thrower died turns into an item
            for (Trident trident : event.getLocation().getNearbyEntitiesByType(Trident.class, 2)) {
                String mark = markOn(trident);
                if (mark != null) {
                    mark(event.getEntity(), mark);
                    return;
                }
            }
        }
        Death death = lastDeath;
        if (death == null) {
            return;
        }
        if (death.tick() != Bukkit.getCurrentTick()) {
            lastDeath = null;
            return;
        }
        Location at = event.getLocation();
        if (Objects.equals(at.getWorld(), death.at().getWorld())
                && at.distanceSquared(death.at()) <= DEATH_DROP_RANGE_SQUARED && takeDrop(death.drops(), stack)) {
            mark(event.getEntity(), death.mark());
        }
    }

    // Type and amount only: other plugins may dress a stack while it spawns. Not "any item nearby", or a chest
    // blown up in the same tick would be marked as the dead player's.
    static boolean takeDrop(List<ItemStack> drops, ItemStack spawned) {
        for (Iterator<ItemStack> left = drops.iterator(); left.hasNext(); ) {
            ItemStack drop = left.next();
            if (drop != null && drop.getType() == spawned.getType() && drop.getAmount() == spawned.getAmount()) {
                left.remove();
                return true;
            }
        }
        return false;
    }

    // Before the profile is unloaded for the quit.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        UUID profile = active() ? plugin.profiles().loadedActiveProfileId(player) : null;
        if (profile != null && plugin.isEnabled()) {
            quitting.put(player, profile);
            Bukkit.getScheduler().runTask(plugin, () -> quitting.remove(player, profile));
        }
    }

    // A dropped bundle or shulker box that is destroyed spills its contents as new, unmarked items.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Item item && active() && markOn(item) != null
                && event.getCause() != EntityDamageEvent.DamageCause.VOID && holdsItems(item.getItemStack())) {
            event.setCancelled(true);
        }
    }

    private static boolean holdsItems(ItemStack stack) {
        return stack.getItemMeta() instanceof BundleMeta bundle && bundle.hasItems()
                || stack.getItemMeta() instanceof BlockStateMeta block && block.hasBlockState()
                && block.getBlockState() instanceof Container container && !container.getSnapshotInventory().isEmpty();
    }

    // a merged stack keeps one mark, which would launder the other half
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMerge(ItemMergeEvent event) {
        if (active() && !Objects.equals(markOn(event.getEntity()), markOn(event.getTarget()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        String mark = active() ? markOn(event.getItem()) : null;
        if (mark == null) {
            return;
        }
        if (event.getEntity() instanceof Player player ? refuses(player, mark)
                : refuses(event.getItem().getWorld(), mark)) {
            event.setCancelled(true);   // no message: it fires every tick next to the item
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onArrowPickup(PlayerPickupArrowEvent event) {
        String mark = active() ? markOn(event.getArrow()) : null;
        if (mark != null && refuses(event.getPlayer(), mark)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHopper(InventoryPickupItemEvent event) {
        String mark = active() ? markOn(event.getItem()) : null;
        if (mark != null && refuses(event.getItem().getWorld(), mark)) {
            event.setCancelled(true);
        }
    }

    /** Whether something on the island in the item's world, such as a minion, may take it: as for a hopper there. */
    public boolean islandMayTake(Item item) {
        String mark = active() ? markOn(item) : null;
        return mark == null || !refuses(item.getWorld(), mark);
    }

    private boolean active() {
        return plugin.gamemodes().anyRefusesForeignItems();
    }

    private boolean refuses(Player player, String mark) {
        if (player.hasPermission("royalskyblock.gamemode.bypass")) {
            return false;
        }
        UUID active = plugin.profiles().loadedActiveProfileId(player.getUniqueId());
        Profile profile = active == null ? null : plugin.profiles().cachedProfile(active);
        return profile != null && !plugin.gamemodes().ruleset(profile.gamemode()).pickupFromOthers()
                && !mark.equals(profile.id().toString());
    }

    // for whatever collects items on an island by itself
    private boolean refuses(World world, String mark) {
        Island island = plugin.islands().getIslandByWorld(world);
        if (island == null || mark.equals(island.profileId().toString())) {
            return false;
        }
        Profile host = plugin.profiles().peekProfileOffline(island.profileId());
        // not read yet: wait, the hopper tries again
        return host == null || !plugin.gamemodes().ruleset(host.gamemode()).pickupFromOthers();
    }

    // a player without a profile still marks what they drop, as nobody else's
    private String markOf(Player player) {
        UUID active = plugin.profiles().loadedActiveProfileId(player.getUniqueId());
        if (active == null) {
            active = quitting.get(player.getUniqueId());
        }
        return (active != null ? active : player.getUniqueId()).toString();
    }

    private void mark(Entity entity, String mark) {
        entity.getPersistentDataContainer().set(key, PersistentDataType.STRING, mark);
    }

    private @Nullable String markOn(Entity entity) {
        return entity.getPersistentDataContainer().get(key, PersistentDataType.STRING);
    }
}
