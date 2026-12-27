package com.mystipixel.royalskyblock.api.garden;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** A Crop Milestone tier was reached. Called once per tier. */
public final class GardenMilestoneEvent extends GardenEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String crop;
    private final int tier;

    public GardenMilestoneEvent(Player player, UUID garden, String crop, int tier) {
        super(player, garden);
        this.crop = crop;
        this.tier = tier;
    }

    /** Its id in milestones.yml. */
    public String getCrop() {
        return crop;
    }

    public int getTier() {
        return tier;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
