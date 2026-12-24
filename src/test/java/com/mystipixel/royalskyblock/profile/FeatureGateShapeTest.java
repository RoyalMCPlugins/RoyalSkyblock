package com.mystipixel.royalskyblock.profile;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

// Which event classes RoyalSkyblockApi.gate accepts, and what it reads from them.
class FeatureGateShapeTest {

    public abstract static class Base extends Event implements Cancellable {
        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public void setCancelled(boolean cancel) {
        }

        @Override
        public HandlerList getHandlers() {
            return new HandlerList();
        }
    }

    public static class Minimal extends Base {
        public Player getPlayer() {
            return null;
        }
    }

    public static class TwoParty extends Minimal {
        public Player getOtherPlayer() {
            return null;
        }

        public String getFeature() {
            return "trade.accept";
        }
    }

    public static class OfflineParty extends Minimal {
        public UUID getOtherPlayerId() {
            return null;
        }
    }

    public static class NoPlayer extends Base {
    }

    public static class WrongPlayerType extends Base {
        public UUID getPlayer() {
            return null;
        }
    }

    public static class NotCancellable extends Event {
        public Player getPlayer() {
            return null;
        }

        @Override
        public HandlerList getHandlers() {
            return new HandlerList();
        }
    }

    public static class WrongOptionalTypes extends Minimal {
        public String getOtherPlayer() {
            return "";
        }

        public int getFeature() {
            return 0;
        }
    }

    @Test
    void aCancellableEventWithAPlayerFits() {
        FeatureGate.Shape shape = FeatureGate.shapeOf(Minimal.class);
        assertNotNull(shape);
        assertNull(shape.other());
        assertNull(shape.feature());
    }

    @Test
    void theOtherPartyAndFeatureAreFoundWhenPresent() {
        FeatureGate.Shape shape = FeatureGate.shapeOf(TwoParty.class);
        assertNotNull(shape);
        assertEquals("getOtherPlayer", shape.other().getName());
        assertEquals("getFeature", shape.feature().getName());
        assertEquals("getOtherPlayerId", FeatureGate.shapeOf(OfflineParty.class).other().getName());
    }

    @Test
    void classesThatDoNotFitAreRefused() {
        assertNull(FeatureGate.shapeOf(NoPlayer.class));
        assertNull(FeatureGate.shapeOf(WrongPlayerType.class));
        assertNull(FeatureGate.shapeOf(NotCancellable.class));
    }

    @Test
    void optionalGettersOfTheWrongTypeAreIgnored() {
        FeatureGate.Shape shape = FeatureGate.shapeOf(WrongOptionalTypes.class);
        assertNotNull(shape);
        assertNull(shape.other());
        assertNull(shape.feature());
    }
}
