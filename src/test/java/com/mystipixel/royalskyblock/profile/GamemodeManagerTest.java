package com.mystipixel.royalskyblock.profile;

import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// A YAML typo in a gamemode file never lifts its blocked commands.
class GamemodeManagerTest {

    @TempDir
    Path dir;
    private JavaPlugin plugin;

    @BeforeEach
    void setUp() throws IOException {
        plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("GamemodeManagerTest"));
        when(plugin.getResource(anyString())).thenAnswer(call ->
                GamemodeManagerTest.class.getResourceAsStream("/" + call.getArgument(0, String.class)));
        Files.createDirectories(dir.resolve("gamemodes"));
        for (Gamemode mode : Gamemode.values()) {
            Files.writeString(dir.resolve("gamemodes/" + mode.key() + ".yml"), "blocked-commands: []\n");
        }
    }

    private void ironman(String text) throws IOException {
        Files.writeString(dir.resolve("gamemodes/ironman.yml"), text);
    }

    @Test
    void aBrokenFileOnReloadKeepsTheRulesInUse() throws IOException {
        ironman("blocked-commands:\n  - ah\n  - pay\n");
        GamemodeManager modes = new GamemodeManager(plugin);
        assertEquals(Set.of("ah", "pay"), modes.ruleset(Gamemode.IRONMAN).blockedCommands());

        ironman("blocked-commands:\n  - ah\n  pay: [\n");
        modes.reload();
        assertEquals(Set.of("ah", "pay"), modes.ruleset(Gamemode.IRONMAN).blockedCommands());
    }

    @Test
    void aBrokenFileAtStartupUsesTheShippedRules() throws IOException {
        ironman("blocked-commands:\n  - ah\n  pay: [\n");
        GamemodeManager modes = new GamemodeManager(plugin);
        Set<String> blocked = modes.ruleset(Gamemode.IRONMAN).blockedCommands();
        assertTrue(blocked.containsAll(Set.of("ah", "bazaar", "pay", "trade")), blocked.toString());
    }

    @Test
    void aFixedFileIsPickedUpOnReload() throws IOException {
        ironman("blocked-commands:\n  - ah\n");
        GamemodeManager modes = new GamemodeManager(plugin);
        ironman("blocked-commands:\n  - ah\n  - trade\n");
        modes.reload();
        assertEquals(Set.of("ah", "trade"), modes.ruleset(Gamemode.IRONMAN).blockedCommands());
    }

    @Test
    void pickupFromOthersIsAllowedUnlessAFileSaysNo() throws IOException {
        GamemodeManager modes = new GamemodeManager(plugin);
        assertTrue(modes.ruleset(Gamemode.IRONMAN).pickupFromOthers());
        assertEquals(false, modes.anyRefusesForeignItems());
        ironman("blocked-commands: []\npickup-from-others: false\n");
        modes.reload();
        assertEquals(false, modes.ruleset(Gamemode.IRONMAN).pickupFromOthers());
        assertTrue(modes.ruleset(Gamemode.SOLO).pickupFromOthers());
        assertTrue(modes.anyRefusesForeignItems());
    }
}
