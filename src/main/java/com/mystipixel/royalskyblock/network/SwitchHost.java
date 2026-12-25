package com.mystipixel.royalskyblock.network;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.ProfileManager;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.logging.Logger;

/** The rest of the plugin as {@link PlayerSwitches} sees it; apart so two servers can run in one test. */
interface SwitchHost {

    Logger logger();

    ProfileManager profiles();

    String text(Reason reason);

    void tell(Player player, Reason message);

    /** Runs on the main thread next tick. */
    void onMain(Runnable task);

    /** Runs on the database thread, behind every write queued before. */
    void write(Runnable task);

    /** Whether a payment of the player's is still running, whose refund may yet come. */
    boolean paying(UUID player);

    static SwitchHost of(RoyalSkyblockPlugin plugin) {
        return new SwitchHost() {
            @Override
            public Logger logger() {
                return plugin.getLogger();
            }

            @Override
            public ProfileManager profiles() {
                return plugin.profiles();
            }

            @Override
            public String text(Reason reason) {
                return plugin.messages().raw(reason);
            }

            @Override
            public void tell(Player player, Reason message) {
                plugin.messages().send(player, message.key(), message.placeholders());
            }

            @Override
            public void onMain(Runnable task) {
                plugin.reloadSafe().next(task);
            }

            @Override
            public void write(Runnable task) {
                plugin.writeAsync(task);
            }

            @Override
            public boolean paying(UUID player) {
                return plugin.bank().moving(player) || plugin.upgrades().paying(player);
            }
        };
    }
}
