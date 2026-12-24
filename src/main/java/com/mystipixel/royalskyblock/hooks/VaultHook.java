package com.mystipixel.royalskyblock.hooks;

import com.mystipixel.royalcommon.hooks.VaultEconomy;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * The server's money. The economy is looked up on every call, so one that registers after this plugin, or
 * replaces another later, is used at once. Safe to create without Vault: then {@link #isReady} is false,
 * balances are 0 and every movement is refused.
 */
public final class VaultHook {

    private final Plugin plugin;
    private final VaultEconomy economy;
    private volatile boolean seen;
    private volatile boolean perProfile;

    public VaultHook(Plugin plugin) {
        this.plugin = plugin;
        this.economy = new VaultEconomy(plugin);
    }

    public boolean isReady() {
        if (!economy.isReady()) {
            return false;
        }
        perProfile = Provider.dependsOnEco(plugin);
        seen = true;
        return true;
    }

    /**
     * Whether there are purses per profile that can't be reached now: their economy went away, or EcoBits is
     * installed and has not registered. What is in them must stay owed, not count as nothing.
     */
    public boolean pursesUnreachable() {
        return !isReady() && (seen ? perProfile : plugin.getServer().getPluginManager().getPlugin("EcoBits") != null);
    }

    /**
     * Whether balances are kept in eco's player data (EcoBits), so that every profile has its own purse. Then
     * the purse on a profile the player isn't on is the balance of that profile's shadow id
     * ({@link EcoProfileBridge#shadowUuid}). Any other economy has one purse per player. Answers for the last
     * economy known when there is none now, as {@link #deposit} still pays into that one at shutdown.
     */
    public boolean perProfile() {
        isReady();
        return perProfile;
    }

    public double balance(OfflinePlayer player) {
        return isReady() ? economy.balance(player) : 0;
    }

    public boolean has(OfflinePlayer player, double amount) {
        return isReady() && economy.has(player, amount);
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        return isReady() && economy.withdraw(player, amount);
    }

    /** Whether the economy accepted it; one with a balance cap refuses past the cap. */
    public boolean deposit(OfflinePlayer player, double amount) {
        // without one now it goes to the last one known, which at shutdown may be disabled before this plugin
        return (isReady() || seen) && economy.deposit(player, amount);
    }

    // the only reference to a Vault class, loaded once Vault is known to be there
    private static final class Provider {

        static boolean dependsOnEco(Plugin plugin) {
            RegisteredServiceProvider<Economy> provider =
                    plugin.getServer().getServicesManager().getRegistration(Economy.class);
            return provider != null && provider.getPlugin().getDescription().getDepend().contains("eco");
        }
    }
}
