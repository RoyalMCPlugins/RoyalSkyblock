package com.mystipixel.royalskyblock.config;

import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Effects that only exist while another plugin is installed. The shipped perks and upgrades use some of them, and
 * libreforge reports each as an invalid id on a server without that plugin, so they are left out there. An id that is
 * not listed here is still reported.
 */
public final class PluginEffects {

    private static final Map<String, Set<String>> BY_PLUGIN = Map.of("EcoSkills", Set.of(
            "add_stat", "add_stat_temporarily", "multiply_stat", "multiply_stat_temporarily", "multiply_all_stats",
            "give_skill_xp", "give_skill_xp_naturally", "multiply_skill_xp", "skill_xp_multiplier"));

    private PluginEffects() {
    }

    public static boolean installed(String plugin) {
        return Bukkit.getPluginManager().getPlugin(plugin) != null;
    }

    /** The plugin this effect needs when it is known and not installed, else null. */
    public static @Nullable String missingPlugin(@Nullable Object effectId, Predicate<String> installed) {
        String id = String.valueOf(effectId).toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Set<String>> entry : BY_PLUGIN.entrySet()) {
            if (entry.getValue().contains(id)) {
                return installed.test(entry.getKey()) ? null : entry.getKey();
            }
        }
        return null;
    }

    /**
     * The plugin without which a perk or upgrade tier does nothing at all: every one of its effects needs a plugin that
     * isn't installed, and it runs no commands. Null when it still does something, or never listed an effect.
     */
    public static @Nullable String uselessWithout(ConfigurationSection section, Predicate<String> installed) {
        List<?> effects = section.getList("effects", List.of());
        if (effects.isEmpty() || !section.getStringList("unlock-commands").isEmpty()) {
            return null;
        }
        String missing = null;
        for (Object effect : effects) {
            missing = effect instanceof Map<?, ?> map ? missingPlugin(map.get("id"), installed) : null;
            if (missing == null) {
                return null;
            }
        }
        return missing;
    }
}
