package com.mystipixel.royalskyblock.level;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads {@code levels.yml}: the block-to-points table and scan tuning. A block absent from the table
 * is worth zero, so the scanner skips it cheaply.
 */
public final class LevelConfig {

    private final JavaPlugin plugin;
    private final Map<Material, Long> values = new EnumMap<>(Material.class);
    // level to console commands run once when an island first reaches it
    private final Map<Integer, List<String>> rewards = new HashMap<>();

    private long pointsPerLevel = 100;
    private int minY = 40;
    private int maxY = 200;
    private int chunksPerTick = 4;
    private long cooldownSeconds = 60;
    private long autoRecalcMinutes = 0;
    private int autoRecalcMaxPerCycle = 3;
    private boolean recalcOnUnload = true;
    private boolean rewardsPerPlayer = false;

    public LevelConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        saveDefault();
        reload();
    }

    private void saveDefault() {
        if (!new File(plugin.getDataFolder(), "levels.yml").exists()) {
            plugin.saveResource("levels.yml", false);
        }
    }

    public void reload() {
        FileConfiguration cfg = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "levels.yml"));
        pointsPerLevel = Math.max(1, cfg.getLong("points-per-level", 100));
        minY = cfg.getInt("scan.min-y", 40);
        maxY = cfg.getInt("scan.max-y", 200);
        if (maxY < minY) {
            int tmp = minY;
            minY = maxY;
            maxY = tmp;
        }
        chunksPerTick = Math.max(1, cfg.getInt("scan.chunks-per-tick", 4));
        cooldownSeconds = Math.max(0, cfg.getLong("scan.recalc-cooldown-seconds", 60));
        autoRecalcMinutes = Math.max(0, cfg.getLong("auto-recalc.interval-minutes", 0));
        autoRecalcMaxPerCycle = Math.max(1, cfg.getInt("auto-recalc.max-per-cycle", 3));
        recalcOnUnload = cfg.getBoolean("auto-recalc.on-unload", true);
        rewardsPerPlayer = "player".equalsIgnoreCase(cfg.getString("rewards-per", "profile"));

        rewards.clear();
        // recompile reward chains now, so a broken one is reported while levels.yml is read
        com.mystipixel.royalskyblock.libreforge.LevelRewardChains.invalidate();
        ConfigurationSection rewardSec = cfg.getConfigurationSection("rewards");
        if (rewardSec != null) {
            for (String key : rewardSec.getKeys(false)) {
                int level;
                try {
                    level = Integer.parseInt(key);
                } catch (NumberFormatException e) {
                    plugin.getLogger().warning("levels.yml rewards: '" + key + "' isn't a level number: skipping.");
                    continue;
                }
                // One list, two forms: getStringList sees only the console commands and getMapList only the effect
                // blocks, so both formats work without converting.
                List<String> commands = new ArrayList<>(rewardSec.getStringList(key));
                if (!commands.isEmpty()) {
                    rewards.put(level, commands);
                }
                com.mystipixel.royalskyblock.libreforge.LevelRewardChains.compile(
                        level, rewardSec.getMapList(key));
            }
        }

        values.clear();
        ConfigurationSection blocks = cfg.getConfigurationSection("blocks");
        if (blocks != null) {
            for (String key : blocks.getKeys(false)) {
                long points = blocks.getLong(key, 0);
                if (points <= 0) {
                    continue; // zero/negative means don't count it (keeps the scan lookup lean)
                }
                Material material = Material.matchMaterial(key.toUpperCase(Locale.ROOT));
                if (material != null && material.isBlock()) {
                    values.put(material, points);
                } else {
                    plugin.getLogger().warning("levels.yml: '" + key + "' isn't a valid block: skipping.");
                }
            }
        }
    }

    /** Points for a block, or 0 if it doesn't count. */
    public long value(Material material) {
        return values.getOrDefault(material, 0L);
    }

    public Map<Material, Long> values() {
        return values;
    }

    /** Level for a raw point total. */
    public double levelFor(long points) {
        return (double) points / pointsPerLevel;
    }

    public long pointsPerLevel() {
        return pointsPerLevel;
    }

    public int minY() {
        return minY;
    }

    public int maxY() {
        return maxY;
    }

    public int chunksPerTick() {
        return chunksPerTick;
    }

    public long cooldownSeconds() {
        return cooldownSeconds;
    }

    public long autoRecalcMinutes() {
        return autoRecalcMinutes;
    }

    /** Whether a level is paid once per owner across all their profiles, rather than once per profile. */
    public boolean rewardsPerPlayer() {
        return rewardsPerPlayer;
    }

    public boolean recalcOnUnload() {
        return recalcOnUnload;
    }

    public int autoRecalcMaxPerCycle() {
        return autoRecalcMaxPerCycle;
    }

    /** Console commands to run when an island first reaches {@code level}, or null if none. */
    public List<String> rewardsFor(int level) {
        return rewards.get(level);
    }
}
