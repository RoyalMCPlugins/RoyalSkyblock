package com.mystipixel.royalskyblock.api.garden;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** A pest was killed. The Garden is the killer's own, which is not always the one it was killed in. */
public final class GardenPestKillEvent extends GardenEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String pest;
    private final long kills;

    public GardenPestKillEvent(Player player, UUID garden, String pest, long kills) {
        super(player, garden);
        this.pest = pest;
        this.kills = kills;
    }

    /** Its id in pests.yml. */
    public String getPest() {
        return pest;
    }

    /** Pests killed on this Garden so far. */
    public long getKills() {
        return kills;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
