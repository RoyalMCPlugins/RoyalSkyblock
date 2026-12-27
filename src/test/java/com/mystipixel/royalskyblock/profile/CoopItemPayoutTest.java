package com.mystipixel.royalskyblock.profile;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// A coop payout is never paid twice: when what didn't fit can't be stored, the items handed over are taken back.
class CoopItemPayoutTest {

    // pockets with room for `room` items; what was saved each time the current profile was saved
    private static final class FakePlayer implements CoopItemPayout.Pockets<String> {
        final List<String> held = new ArrayList<>(List.of("own"));
        final int room;
        final List<List<String>> saves = new ArrayList<>();
        final List<String> calls = new ArrayList<>();

        FakePlayer(int room) {
            this.room = room;
        }

        @Override
        public Object snapshot() {
            return new ArrayList<>(held);
        }

        @Override
        @SuppressWarnings("unchecked")
        public void restore(Object snapshot) {
            held.clear();
            held.addAll((List<String>) snapshot);
        }

        @Override
        public List<String> add(List<String> items) {
            List<String> left = new ArrayList<>();
            for (String item : items) {
                if (held.size() - 1 < room) {
                    held.add(item);
                } else {
                    left.add(item);
                }
            }
            return left;
        }

        CoopItemPayout.Result deliver(List<String> items, boolean leftoverStored) {
            return deliver(items, leftoverStored, true);
        }

        CoopItemPayout.Result deliver(List<String> items, boolean leftoverStored, boolean saved) {
            return CoopItemPayout.deliver(items, this,
                    () -> saves.add(List.copyOf(held)) && saved,
                    left -> {
                        calls.add("store " + left);
                        return leftoverStored;
                    },
                    () -> calls.add("delete"));
        }
    }

    @Test
    void nothingIsHandedOverWhenThePlayerCannotBeSaved() {
        FakePlayer player = new FakePlayer(5);
        assertEquals(CoopItemPayout.Result.ROLLED_BACK, player.deliver(List.of("a", "b"), true, false));
        assertEquals(List.of("own"), player.held);
        assertEquals(List.of(), player.calls, "the coop's row is still owed");
    }

    @Test
    void everythingFits() {
        FakePlayer player = new FakePlayer(5);
        assertEquals(CoopItemPayout.Result.ALL_GIVEN, player.deliver(List.of("a", "b"), true));
        assertEquals(List.of("own", "a", "b"), player.held);
        assertEquals(List.of("delete"), player.calls);
    }

    @Test
    void theItemsAreTakenBackWhenTheRowStillHoldsThem() {
        FakePlayer player = new FakePlayer(5);
        assertEquals(CoopItemPayout.Result.ROLLED_BACK, CoopItemPayout.deliver(List.of("a"), player,
                () -> player.saves.add(List.copyOf(player.held)), left -> true, () -> false));
        assertEquals(List.of("own"), player.held);
        assertEquals(List.of("own"), player.saves.getLast());
    }

    @Test
    void theRestIsStoredWhenItDoesNotFit() {
        FakePlayer player = new FakePlayer(1);
        assertEquals(CoopItemPayout.Result.PARTIAL, player.deliver(List.of("a", "b"), true));
        assertEquals(List.of("own", "a"), player.held);
        assertEquals(List.of("store [b]"), player.calls);
    }

    @Test
    void aFailedLeftoverWriteTakesTheItemsBack() {
        FakePlayer player = new FakePlayer(1);
        assertEquals(CoopItemPayout.Result.ROLLED_BACK, player.deliver(List.of("a", "b"), false));
        // nothing was handed over, and the last save of the current profile doesn't hold the coop items
        assertEquals(List.of("own"), player.held);
        assertEquals(List.of("own"), player.saves.get(player.saves.size() - 1));
        assertEquals(List.of("store [b]"), player.calls);
        // the retry on next join (the original row is still owed) pays out once, not on top of a first payout
        FakePlayer roomier = player;
        assertEquals(CoopItemPayout.Result.PARTIAL, roomier.deliver(List.of("a", "b"), true));
        assertEquals(List.of("own", "a"), roomier.held);
    }
}
