package com.mystipixel.royalskyblock.hooks;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Thin wrapper over the Vault economy. Only instantiated when Vault is present, so
 * {@code net.milkbowl.vault.*} is never linked on a server without it.
 */
public final class VaultHook {

    private final Economy economy;
    private final boolean perProfile;

    public VaultHook() {
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        this.economy = rsp != null ? rsp.getProvider() : null;
        this.perProfile = rsp != null && rsp.getPlugin().getDescription().getDepend().contains("eco");
    }

    public boolean isReady() {
        return economy != null;
    }

    /**
     * Whether balances are kept in eco's player data (EcoBits), so that every profile has its own purse. Then
     * the purse on a profile the player isn't on is the balance of that profile's shadow id
     * ({@link EcoProfileBridge#shadowUuid}). Any other economy has one purse per player.
     */
    public boolean perProfile() {
        return perProfile;
    }

    public double balance(OfflinePlayer player) {
        return economy == null ? 0 : economy.getBalance(player);
    }

    public boolean has(OfflinePlayer player, double amount) {
        return economy != null && economy.has(player, amount);
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        return economy != null && economy.withdrawPlayer(player, amount).transactionSuccess();
    }

    /** Whether the economy accepted it; one with a balance cap refuses past the cap. */
    public boolean deposit(OfflinePlayer player, double amount) {
        return economy != null && economy.depositPlayer(player, amount).transactionSuccess();
    }
}
