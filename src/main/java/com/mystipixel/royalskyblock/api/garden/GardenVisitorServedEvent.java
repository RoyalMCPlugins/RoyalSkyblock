package com.mystipixel.royalskyblock.api.garden;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** A visitor was given what they asked for. */
public final class GardenVisitorServedEvent extends GardenEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String visitor;
    private final long served;

    public GardenVisitorServedEvent(Player player, UUID garden, String visitor, long served) {
        super(player, garden);
        this.visitor = visitor;
        this.served = served;
    }

    /** Its id in visitors.yml. */
    public String getVisitor() {
        return visitor;
    }

    /** Visitors served on this Garden so far. */
    public long getServed() {
        return served;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
