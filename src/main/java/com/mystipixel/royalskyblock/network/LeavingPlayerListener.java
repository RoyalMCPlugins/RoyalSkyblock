package com.mystipixel.royalskyblock.network;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.jetbrains.annotations.Nullable;

/**
 * A player who is on their way to another server can't do anything here, and nothing happens to them: what they
 * have is being saved for the last time, or is already gone.
 */
public final class LeavingPlayerListener implements Listener {

    private final PlayerSwitches switches;

    public LeavingPlayerListener(PlayerSwitches switches) {
        this.switches = switches;
    }

    @EventHandler
    public void onTickStart(ServerTickStartEvent event) {
        switches.kickWhenCutOff();
    }

    private void stop(@Nullable Entity who, Cancellable event) {
        if (who instanceof Player player && switches.leaving(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    // LOWEST throughout: before any plugin acts on it

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onFill(PlayerBucketFillEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEmpty(PlayerBucketEmptyEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onConsume(PlayerItemConsumeEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onItemDamage(PlayerItemDamageEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onFish(PlayerFishEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEditBook(PlayerEditBookEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onExp(PlayerPickupExperienceEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRecipe(PlayerRecipeBookClickEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLaunch(PlayerLaunchProjectileEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickupArrow(PlayerPickupArrowEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDispenseArmor(BlockDispenseArmorEvent event) {
        stop(event.getTargetEntity(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreakHanging(HangingBreakByEntityEvent event) {
        stop(event.getRemover(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamageVehicle(VehicleDamageEvent event) {
        stop(event.getAttacker(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSign(SignChangeEvent event) {
        stop(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onShoot(EntityShootBowEvent event) {
        stop(event.getEntity(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent event) {
        stop(event.getEntity(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        stop(event.getEntity(), event);
        if (event instanceof EntityDamageByEntityEvent by) {
            Entity source = by.getDamager();
            stop(source instanceof Projectile shot && shot.getShooter() instanceof Entity shooter ? shooter : source, event);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onFood(FoodLevelChangeEvent event) {
        stop(event.getEntity(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onOpen(InventoryOpenEvent event) {
        HumanEntity who = event.getPlayer();
        stop(who, event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        stop(event.getWhoClicked(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        stop(event.getWhoClicked(), event);
    }
}
