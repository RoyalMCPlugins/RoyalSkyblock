package com.mystipixel.royalskyblock.api.garden;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** A Garden level was reached while its player was online. Called once per level. */
public final class GardenLevelUpEvent extends GardenEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final int level;

    public GardenLevelUpEvent(Player player, UUID garden, int level) {
        super(player, garden);
        this.level = level;
    }

    public int getLevel() {
        return level;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
