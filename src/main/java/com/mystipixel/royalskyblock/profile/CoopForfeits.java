package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.CoopForfeitClaimEvent;
import com.mystipixel.royalskyblock.api.CoopForfeitExpireEvent;
import com.mystipixel.royalskyblock.bank.BankService;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.gui.GuiManager;
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge;
import com.mystipixel.royalskyblock.message.Reason;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Things removed members left with their coop ({@code coop.leaving.settlement: forfeit}): the remaining
 * members claim them with {@code /is claim}, and what nobody claims in time is deleted. Main thread.
 */
public final class CoopForfeits {

    private final RoyalSkyblockPlugin plugin;
    private final Storage storage;
    private final ProfileManager profiles;

    CoopForfeits(RoyalSkyblockPlugin plugin, Storage storage, ProfileManager profiles) {
        this.plugin = plugin;
        this.storage = storage;
        this.profiles = profiles;
    }

    /** What can still be claimed on the coop the player is on; empty on any other profile. */
    public List<CoopForfeit> claimable(Player player) {
        Profile coop = coopOf(player);
        long now = System.currentTimeMillis();
        return coop == null ? List.of() : storage.getForfeits(coop.id()).stream()
                .filter(forfeit -> forfeit.expiresAt() > now && !coop.isMember(forfeit.member()))
                .toList();
    }

    /** "1h 5m" until the forfeit can no longer be claimed. */
    public String timeLeft(CoopForfeit forfeit) {
        return format(forfeit.expiresAt() - System.currentTimeMillis());
    }

    String format(long millis) {
        return GuiManager.formatDuration(Math.max(1, millis / 1000),
                (unit, value) -> plugin.messages().raw("format.duration." + unit, "value", String.valueOf(value)));
    }

    /**
     * Hand what a former member left behind to {@code player}. Returns why not, or null once it was handed
     * over (everything that fit; the player is told if some of it is still waiting).
     */
    public @Nullable Reason claim(Player player, String formerMember) {
        try {
            return tryClaim(player, formerMember);
        } catch (StorageException e) {
            plugin.getLogger().severe("Coop claim by " + player.getName() + " failed: " + e.getMessage());
            return new Reason("profile.errors.storage");
        }
    }

    private @Nullable Reason tryClaim(Player player, String formerMember) {
        Profile coop = coopOf(player);
        if (coop == null) {
            return new Reason("coop.errors.not-on-coop");
        }
        CoopForfeit forfeit = claimable(player).stream()
                .filter(f -> f.name().equalsIgnoreCase(formerMember)).findFirst().orElse(null);
        if (forfeit == null) {
            return new Reason("coop.errors.nothing-to-claim", "player", formerMember);
        }
        UUID former = forfeit.member();
        // the roster here can be seconds old on a shared database: neither may have changed meanwhile
        Profile fresh = storage.findProfile(coop.id());
        if (fresh == null || !fresh.isMember(player.getUniqueId())) {
            return new Reason("coop.errors.not-member");
        }
        if (fresh.isMember(former)) {
            storage.removeForfeit(coop.id(), former);   // they are back, and so are their things
            return new Reason("coop.errors.nothing-to-claim", "player", formerMember);
        }
        // until the member was moved off the coop their things are still in their hands
        long wait = forfeit.removedAt() + CoopRules.SETTLE_MILLIS - System.currentTimeMillis();
        Player online = Bukkit.getPlayer(former);
        if (wait > 0 || online != null && coop.id().equals(profiles.loadedActiveProfileId(former))
                || online == null && storage.playingElsewhere(former, coop.id())) {
            return new Reason("coop.errors.claim-settling", "seconds", String.valueOf(Math.max(1, (wait + 999) / 1000)));
        }
        UUID earlier = forfeit.claimedBy();
        if (!storage.claimForfeit(coop.id(), former, player.getUniqueId(),
                earlier != null && !fresh.isMember(earlier) ? earlier : null)) {
            return new Reason("coop.errors.claimed-by-other", "player", forfeit.name());
        }
        Profile reserved = storage.findProfile(coop.id());
        if (reserved == null || reserved.isMember(former)) {
            return new Reason("coop.errors.nothing-to-claim", "player", formerMember);   // back since the look above
        }
        boolean all = profiles.handOver(player, coop.id(), former, coop.id(), coop.name(),
                new ProfileManager.HandOverText("coop.claim.coins", "coop.claim.items", "coop.claim.partial",
                        forfeit.name()));
        if (!all) {
            plugin.messages().send(player, "coop.claim.rest-waiting", "player", forfeit.name(),
                    "time", timeLeft(forfeit));
            return null;
        }
        // before the record goes, so a crash in between fires it again rather than never
        Bukkit.getPluginManager().callEvent(new CoopForfeitClaimEvent(player, coop.id(), former));
        storage.removeForfeit(coop.id(), former);
        plugin.messages().send(player, "coop.claim.done", "player", forfeit.name());
        return null;
    }

    private @Nullable Profile coopOf(Player player) {
        Profile active = profiles.getActiveProfile(player);
        return active != null && active.gamemode() == Gamemode.COOP && active.isMember(player.getUniqueId())
                ? active : null;
    }

    /** Delete what was not claimed in time. Runs every minute. */
    public void tick() {
        DbExecutor db = plugin.db();
        if (db == null) {
            return;
        }
        // catches a removal on another server that the roster poll missed
        profiles.moveOffRemoved();
        db.submit("expired coop forfeits", () -> storage.getExpiredForfeits(System.currentTimeMillis()))
                .thenAcceptAsync(expired -> expired.forEach(this::expire), db.mainThread());
    }

    /** Delete a forfeit now, whether or not its time is up. */
    void expire(CoopForfeit forfeit) {
        if (plugin.bank().pursesUnreachable()) {
            return;   // the purse couldn't be emptied; tried again in a minute
        }
        UUID coop = forfeit.profileId();
        UUID former = forfeit.member();
        try {
            Profile fresh = storage.findProfile(coop);
            // the record goes first: whichever server removes it does the rest, and a member who just came
            // back has removed it already
            if (!storage.removeForfeit(coop, former) || fresh != null && fresh.isMember(former)) {
                return;
            }
        } catch (StorageException e) {
            plugin.getLogger().warning("Could not expire what " + forfeit.name() + " left on coop " + coop + ": "
                    + e.getMessage() + "; retried in a minute.");
            return;
        }
        profiles.discard(coop, former);
        plugin.bank().discard(BankService.personalId(coop, former), EcoProfileBridge.shadowUuid(former, coop));
        Bukkit.getPluginManager().callEvent(new CoopForfeitExpireEvent(coop, former));
    }
}
