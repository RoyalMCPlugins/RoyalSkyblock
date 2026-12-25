package com.mystipixel.royalskyblock.currency;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.hooks.VaultHook;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Resolves the config-driven {@code currencies:} section and handles affordability checks and charging.
 * Two currency kinds:
 * <ul>
 *   <li><b>vault</b>: money via the Vault economy.</li>
 *   <li><b>command</b>: read the balance from a PlaceholderAPI placeholder for the check, and run a
 *       console command to charge. Works with EcoBits gems or any currency plugin.</li>
 * </ul>
 */
public final class CurrencyService {

    private enum Kind { VAULT, COMMAND }

    private record CurrencyDef(Kind kind, String displayName, String balancePlaceholder,
                               String takeCommand, String giveCommand) {
    }

    private final Supplier<FileConfiguration> config;
    private final Logger logger;
    private final Map<String, CurrencyDef> currencies = new HashMap<>();
    private final VaultHook vault;
    // null without EconGuard
    private @Nullable CoinReport report;

    public CurrencyService(RoyalSkyblockPlugin plugin) {
        this(plugin::conf, plugin.vault(), plugin.getLogger());
    }

    CurrencyService(Supplier<FileConfiguration> config, VaultHook vault, Logger logger) {
        this.config = config;
        this.vault = vault;
        this.logger = logger;
        reload();
    }

    /** Where the coins of {@link #charge(Player, Cost, String, String)} are reported; null reports nothing. */
    public void setReport(@Nullable CoinReport report) {
        this.report = report;
    }

    public void reload() {
        currencies.clear();
        ConfigurationSection section = config.get().getConfigurationSection("currencies");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection c = section.getConfigurationSection(key);
            if (c == null) {
                continue;
            }
            Kind kind = "command".equalsIgnoreCase(c.getString("type", "vault")) ? Kind.COMMAND : Kind.VAULT;
            currencies.put(key.toLowerCase(Locale.ROOT), new CurrencyDef(kind,
                    c.getString("display-name", key),
                    c.getString("balance-placeholder", ""),
                    c.getString("take-command", ""),
                    c.getString("give-command", "")));
        }
    }

    /** Whether the player can afford {@code cost}. Free costs and unknown currencies pass/deny sensibly. */
    public boolean canAfford(Player player, Cost cost) {
        if (cost.isFree()) {
            return true;
        }
        CurrencyDef def = currencies.get(cost.currency().toLowerCase(Locale.ROOT));
        if (def == null) {
            logger.warning("Unknown currency '" + cost.currency() + "': treating as unaffordable.");
            return false;
        }
        if (def.kind() == Kind.VAULT) {
            return vault.has(player, cost.amount());
        }
        String placeholder = def.balancePlaceholder();
        if (placeholder == null || placeholder.isBlank()) {
            return true; // no check configured, trust the charge command
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            logger.warning("Currency '" + cost.currency() + "' needs PlaceholderAPI for its balance check.");
            return false;
        }
        return parseAmount(me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, placeholder)) >= cost.amount();
    }

    /** Charge the player. Assumes {@link #canAfford} already passed. Returns false only on a hard failure. */
    public boolean charge(Player player, Cost cost) {
        if (cost.isFree()) {
            return true;
        }
        CurrencyDef def = currencies.get(cost.currency().toLowerCase(Locale.ROOT));
        if (def == null) {
            return false;
        }
        if (def.kind() == Kind.VAULT) {
            return vault.withdraw(player, cost.amount());
        }
        if (def.takeCommand() == null || def.takeCommand().isBlank()) {
            return false;
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), fill(def.takeCommand(), player, cost.amount()));
        return true;
    }

    /**
     * As {@link #charge(Player, Cost)}, and reports the coins taken.
     *
     * @param action what was bought, as the ledger groups it, e.g. {@code upgrade}
     * @param item   which one, for staff
     */
    public boolean charge(Player player, Cost cost, String action, String item) {
        if (!charge(player, cost)) {
            return false;
        }
        report(player, cost, action, false, item);
        return true;
    }

    /** Refund the player (used if a purchase can't complete). Best-effort. */
    public void refund(Player player, Cost cost) {
        giveBack(player, cost);
    }

    /** Undoes {@link #charge(Player, Cost, String, String)}; reported as {@code <action>-refund}. */
    public void refund(Player player, Cost cost, String action, String item) {
        if (giveBack(player, cost)) {
            report(player, cost, action + "-refund", true, item);
        }
    }

    /**
     * Runs a reward and reports the coins it paid {@code player}. Rewards are console commands or effect chains,
     * so that is what their balance gained meanwhile; one that pays later is not seen. Paper holds a command back
     * while another command runs, so don't call this from inside one. Main thread.
     *
     * @param action which kind of reward, e.g. {@code level-reward}
     * @param item   which one, for staff
     */
    public void reward(UUID player, String name, String action, String item, Runnable reward) {
        if (report == null) {
            reward.run();
            return;
        }
        OfflinePlayer account = Bukkit.getOfflinePlayer(player);
        double before = balance(account);
        reward.run();
        double after = balance(account);
        if (after > before) {                          // false when either is unknown
            // decimal arithmetic: 100.3 - 100.1 is 0.2, not 0.20000000000000284
            double gained = BigDecimal.valueOf(after).subtract(BigDecimal.valueOf(before)).doubleValue();
            report.record(player, name, action, gained, after, true, item);
        }
    }

    // the ledger is about coins: free purchases and other currencies are left out
    private void report(Player player, Cost cost, String action, boolean incoming, String item) {
        if (report != null && !cost.isFree() && isVault(cost.currency())) {
            report.record(player.getUniqueId(), player.getName(), action, cost.amount(), balance(player),
                    incoming, item);
        }
    }

    // NaN when unknown. An economy that fails here must not stop the purchase or the reward.
    private double balance(OfflinePlayer player) {
        try {
            double balance = vault.isReady() ? vault.balance(player) : Double.NaN;
            return Double.isFinite(balance) ? balance : Double.NaN;
        } catch (RuntimeException | LinkageError unreadable) {
            return Double.NaN;
        }
    }

    // false when the economy refused, or there was nothing to give
    private boolean giveBack(Player player, Cost cost) {
        if (cost.isFree()) {
            return false;
        }
        CurrencyDef def = currencies.get(cost.currency().toLowerCase(Locale.ROOT));
        if (def == null) {
            return false;
        }
        if (def.kind() == Kind.VAULT) {
            return vault.deposit(player, cost.amount());
        }
        if (def.giveCommand() == null || def.giveCommand().isBlank()) {
            return false;
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), fill(def.giveCommand(), player, cost.amount()));
        return true;
    }

    public boolean isDefined(String currency) {
        return currencies.containsKey(currency.toLowerCase(Locale.ROOT));
    }

    public boolean isVault(String currency) {
        CurrencyDef def = currencies.get(currency.toLowerCase(Locale.ROOT));
        return def != null && def.kind() == Kind.VAULT;
    }

    /** Whether a defined command-currency relies on a PlaceholderAPI balance check. */
    public boolean needsPlaceholderApi(String currency) {
        CurrencyDef def = currencies.get(currency.toLowerCase(Locale.ROOT));
        return def != null && def.kind() == Kind.COMMAND
                && def.balancePlaceholder() != null && !def.balancePlaceholder().isBlank();
    }

    /** Human-readable, e.g. {@code "175 coins"}. */
    public String format(Cost cost) {
        CurrencyDef def = currencies.get(cost.currency().toLowerCase(Locale.ROOT));
        String name = def != null ? def.displayName() : cost.currency();
        return trimAmount(cost.amount()) + " " + name;
    }

    private String fill(String command, Player player, double amount) {
        return command.replace("%player%", player.getName()).replace("%amount%", trimAmount(amount));
    }

    private static String trimAmount(double amount) {
        return amount == Math.floor(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    private static double parseAmount(String raw) {
        if (raw == null) {
            return 0;
        }
        StringBuilder digits = new StringBuilder();
        for (char ch : raw.toCharArray()) {
            if (Character.isDigit(ch) || ch == '.' || ch == '-') {
                digits.append(ch);
            }
        }
        try {
            return digits.length() == 0 ? 0 : Double.parseDouble(digits.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
