package com.mystipixel.royalskyblock.api.garden;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** A plot was bought. */
public final class GardenPlotUnlockEvent extends GardenEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String plot;
    private final int count;

    public GardenPlotUnlockEvent(Player player, UUID garden, String plot, int count) {
        super(player, garden);
        this.plot = plot;
        this.count = count;
    }

    /** The plot, such as {@code B2}. */
    public String getPlot() {
        return plot;
    }

    /** Plots now owned, the farmhouse not counted. */
    public int getCount() {
        return count;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
