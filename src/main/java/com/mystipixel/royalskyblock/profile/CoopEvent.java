package com.mystipixel.royalskyblock.profile;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

/**
 * One entry in a coop's history. Names are the ones the players had at the time.
 *
 * @param player who joined, left, was removed or changed rank
 * @param actor  who invited them, removed them or changed their rank, the owner before them for {@link Type#TAKEOVER};
 *               null when it was their own doing, a vote or staff
 */
public record CoopEvent(Type type, UUID player, String playerName, @Nullable UUID actor, @Nullable String actorName,
                        long at) {

    /** Stored by name, so a constant must never be renamed. */
    public enum Type {
        JOIN, LEAVE, KICK, VOTE_KICK, INACTIVE, PROMOTE, DEMOTE, TRANSFER, STAFF_TRANSFER, TAKEOVER;

        /** The key under {@code types:} in gui/coop/coop-history.yml. */
        public String key() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }

        /** Null for a type this version doesn't know, written by a newer one. */
        public static @Nullable Type byName(String name) {
            for (Type type : values()) {
                if (type.name().equals(name)) {
                    return type;
                }
            }
            return null;
        }
    }
}
