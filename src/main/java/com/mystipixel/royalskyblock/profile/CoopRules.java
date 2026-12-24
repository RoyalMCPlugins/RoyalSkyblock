package com.mystipixel.royalskyblock.profile;

import org.bukkit.configuration.ConfigurationSection;

import java.util.concurrent.TimeUnit;

/**
 * The {@code coop.leaving} and {@code coop.kick} settings: what happens to a removed member's things, and
 * who decides that a member goes. The shipped values are a full payout and kicks by the owner.
 *
 * @param forfeit        a removed member's things stay with the coop instead of being paid out to them
 * @param claimMillis    how long the remaining members can claim forfeited things
 * @param vote           members vote a member out, instead of the owner or a co-owner kicking them
 * @param votePercent    share of the other members that has to agree
 * @param voteMillis     how long one vote counts
 * @param inactiveMillis how long a member has to be away before a two-player coop may drop them, and before
 *                       an owner can be voted out; 0 = never
 */
public record CoopRules(boolean forfeit, long claimMillis, boolean vote, int votePercent, long voteMillis,
                        long inactiveMillis) {

    /** Forfeited things can't be claimed at once: the server the member is on first has to save them. */
    static final long SETTLE_MILLIS = 30_000L;

    static CoopRules of(ConfigurationSection config) {
        return new CoopRules(
                "forfeit".equalsIgnoreCase(config.getString("coop.leaving.settlement", "payout")),
                // never shorter than twice the settle time, or the window would close before it opens
                Math.max(2 * SETTLE_MILLIS, millis(config.getDouble("coop.leaving.claim-hours", 36), TimeUnit.HOURS)),
                "vote".equalsIgnoreCase(config.getString("coop.kick.mode", "owner")),
                Math.max(1, Math.min(100, config.getInt("coop.kick.vote-percent", 100))),
                millis(config.getDouble("coop.kick.vote-hours", 72), TimeUnit.HOURS),
                millis(config.getDouble("coop.kick.inactive-days", 35), TimeUnit.DAYS));
    }

    private static long millis(double amount, TimeUnit unit) {
        return amount > 0 ? (long) (amount * unit.toMillis(1)) : 0L;
    }

    /** Votes it takes with this many members besides the target. Never one alone, that is what a vote is for. */
    int votesNeeded(int others) {
        int share = (int) Math.ceil(others * votePercent / 100.0);
        return Math.max(Math.min(2, others), share);
    }

    boolean inactive(long lastSeen, long now) {
        return inactiveMillis > 0 && now - lastSeen >= inactiveMillis;
    }

    long inactiveDays() {
        return TimeUnit.MILLISECONDS.toDays(inactiveMillis);
    }

    /** What a member's {@code /is kick} does under the vote rules. */
    enum Step {
        /** counts as a vote */
        VOTE,
        /** the member is gone long enough: the only other member decides */
        REMOVE_INACTIVE,
        /** an owner who still plays can't be voted out */
        OWNER_ACTIVE,
        /** with two members there is nobody to vote with, and the other one still plays */
        TWO_PLAYERS_ACTIVE
    }

    Step step(int others, boolean targetIsOwner, boolean targetInactive) {
        if (others <= 1) {
            return targetInactive ? Step.REMOVE_INACTIVE : Step.TWO_PLAYERS_ACTIVE;
        }
        return targetIsOwner && !targetInactive ? Step.OWNER_ACTIVE : Step.VOTE;
    }
}
