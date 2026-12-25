package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.data.Storage;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The open coop invites: in the database, where they survive a restart and every server sees them, or in memory
 * on a store that can't keep them. The database methods throw {@link com.mystipixel.royalskyblock.data.StorageException}. */
final class CoopInvites {

    private final Storage storage;
    private final Map<UUID, CoopInvite> memory = new ConcurrentHashMap<>();

    CoopInvites(Storage storage) {
        this.storage = storage;
    }

    /** Replaces the player's last invite. */
    void put(UUID player, UUID coop, UUID inviter, String inviterName, Duration valid) {
        CoopInvite invite = new CoopInvite(player, coop, inviter, inviterName,
                System.currentTimeMillis() + valid.toMillis(), false);
        if (storage.keepsInvites()) {
            storage.putInvite(invite, valid);
        } else {
            memory.put(player, invite);
        }
    }

    /** The player's invite, which is used up by this, also when it has run out. */
    @Nullable CoopInvite take(UUID player) {
        if (storage.keepsInvites()) {
            return storage.takeInvite(player);
        }
        CoopInvite invite = memory.remove(player);
        return invite == null || invite.expiresAt() >= System.currentTimeMillis() ? invite
                : new CoopInvite(player, invite.profileId(), invite.inviter(), invite.inviterName(),
                        invite.expiresAt(), true);
    }

    /** Every open invite; none on a store that keeps them in memory, whose players all heard of theirs. */
    List<CoopInvite> stored() {
        return storage.keepsInvites() ? storage.openInvites() : List.of();
    }

    void drop(UUID coop) {
        if (storage.keepsInvites()) {
            storage.dropInvites(coop);
        } else {
            memory.values().removeIf(invite -> invite.profileId().equals(coop));
        }
    }
}
