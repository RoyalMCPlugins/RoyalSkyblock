package com.mystipixel.royalskyblock.listener;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.GamemodeManager;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileManager;
import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

// A gamemode that blocks pay takes no payments either, whichever command makes them.
class PayRuleTest {

    private final RoyalSkyblockPlugin plugin = mock(RoyalSkyblockPlugin.class, Mockito.RETURNS_DEEP_STUBS);
    private final ProfileManager profiles = mock(ProfileManager.class);
    private final GamemodeManager modes = mock(GamemodeManager.class);
    private final Server server = mock(Server.class);
    private final CommandMap commands = mock(CommandMap.class);
    private final Player sender = online("Sam", Gamemode.SOLO);
    private final Player iron = online("Iris", Gamemode.IRONMAN);
    private final Player solo = online("Otto", Gamemode.SOLO);
    private final PayRule rule = new PayRule(plugin, server);

    @BeforeEach
    void setUp() {
        when(plugin.profiles()).thenReturn(profiles);
        when(plugin.gamemodes()).thenReturn(modes);
        when(server.getCommandMap()).thenReturn(commands);
        when(modes.isBlocked(eq(Gamemode.IRONMAN), eq("pay"))).thenReturn(true);
        doReturn(List.of(sender, iron, solo)).when(server).getOnlinePlayers();
    }

    private Player online(String name, Gamemode mode) {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        Profile profile = new Profile(UUID.randomUUID(), id, "Apple", mode, 0);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.displayName()).thenReturn(Component.text("~" + name + "Nick"));
        when(server.getPlayerExact(name)).thenReturn(player);
        when(server.getPlayer(id)).thenReturn(player);
        when(profiles.loadedActiveProfileId(id)).thenReturn(profile.id());
        when(profiles.cachedProfile(profile.id())).thenReturn(profile);
        when(profiles.getActiveProfile(player)).thenReturn(profile);
        return player;
    }

    private OfflinePlayer offline(String name, Gamemode mode) {
        OfflinePlayer player = mock(OfflinePlayer.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(server.getOfflinePlayerIfCached(name)).thenReturn(player);
        when(server.getOfflinePlayer(id)).thenReturn(player);
        when(profiles.storedGamemode(id)).thenReturn(mode);
        return player;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pay Iris 5", "pay Iris 5", "/PAY  Iris 5", "/ecobits pay Iris coins 5",
            "/coins PAY Iris 5", "/pay * 5", "/pay ** 5"})
    void theReceiversGamemodeCounts(String line) {
        assertTrue(rule.refuse(sender, line));
        verify(plugin.messages()).send(sender, "profile.blocked-feature-other", "player", "Iris",
                "gamemode", "ironman");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pay Otto 5", "/coins pay Otto 5", "/pay Nobody 5", "/pay Sam 5", "/pay", "/pay Iris",
            "/msg Iris pay me", "/r pay Iris 5 tomorrow", "/coins give Iris 5"})
    void everythingElseGoesOn(String line) {
        assertFalse(rule.refuse(sender, line));
        verify(plugin.messages(), never()).send(any(), anyString(), any(String[].class));
    }

    @Test
    void anAliasOfPayIsPay() {
        Command pay = mock(Command.class);
        when(pay.getName()).thenReturn("pay");
        when(pay.getAliases()).thenReturn(List.of("epay"));
        when(commands.getCommand("epay")).thenReturn(pay);
        when(modes.isBlocked(Gamemode.IRONMAN, "epay")).thenReturn(true);
        assertTrue(rule.refuse(sender, "/epay Iris 5"));
    }

    @Test
    void anOfflineReceiverIsJudgedByTheProfileTheyAreOn() {
        OfflinePlayer away = offline("Ines", Gamemode.IRONMAN);
        offline("Olga", Gamemode.COOP);
        offline("Newt", null);
        assertTrue(rule.refuse(sender, "/pay Ines 5"));
        assertTrue(rule.refuse(sender, "/pay " + away.getUniqueId() + " 5"));
        assertTrue(rule.refuse(sender, "/pay " + away.getUniqueId().toString().replace("-", "") + " 5"));
        assertFalse(rule.refuse(sender, "/pay Olga 5"));
        assertFalse(rule.refuse(sender, "/pay Newt 5"));
    }

    @Test
    void aProfileThatIsNotKnownYetIsNotPaid() {
        UUID id = solo.getUniqueId();
        when(profiles.loadedActiveProfileId(id)).thenReturn(null);
        assertTrue(rule.refuse(sender, "/pay Otto 5"));
        OfflinePlayer away = offline("Ines", null);
        when(profiles.storedGamemode(away.getUniqueId())).thenThrow(new StorageException("down", null));
        assertTrue(rule.refuse(sender, "/pay Ines 5"));
        verify(plugin.messages(), Mockito.times(2)).send(sender, "profile.feature-loading");
    }

    @Test
    void withoutPayInTheRulesNothingIsAsked() {
        when(modes.isBlocked(Gamemode.IRONMAN, "pay")).thenReturn(false);
        when(profiles.loadedActiveProfileId(iron.getUniqueId())).thenReturn(null);
        assertFalse(rule.refuse(sender, "/pay Iris 5"));
        assertFalse(rule.refuse(iron, "/coins pay Otto 5"));
    }

    @Test
    void theSendersOwnRuleCoversSubcommands() {
        assertTrue(rule.refuse(iron, "/coins pay Otto 5"));
        verify(plugin.messages()).send(iron, "profile.blocked-command", "gamemode", "ironman");
        assertFalse(rule.refuse(iron, "/bills pay rent 5"), "nobody is called rent");
    }

    @Test
    void theBypassCountsForWhoeverHoldsIt() {
        when(iron.hasPermission("royalskyblock.gamemode.bypass")).thenReturn(true);
        assertFalse(rule.refuse(sender, "/pay Iris 5"));
        assertFalse(rule.refuse(iron, "/coins pay Otto 5"));
    }

    @Test
    void aPartOfANameOrNicknameCounts() {
        when(server.matchPlayer("ris")).thenReturn(List.of(iron));
        assertTrue(rule.refuse(sender, "/pay ris 5"));
        assertTrue(rule.refuse(sender, "/pay ~irisn 5"));
        assertFalse(rule.refuse(sender, "/pay ~otton 5"));
        assertFalse(rule.refuse(sender, "/bills pay ris 5"), "only the plain command takes a part of a name");
    }

    /** Stands in for the main class of Essentials, asked by name. */
    public interface EssentialsLike extends Plugin {
        EssentialsUser getOfflineUser(String name);
    }

    public record EssentialsUser(UUID getUUID) {
    }

    @Test
    void essentialsIsAskedForItsOwnPlayers() {
        OfflinePlayer away = offline("Ines", Gamemode.IRONMAN);
        when(server.getOfflinePlayerIfCached("Ines")).thenReturn(null);
        EssentialsLike essentials = mock(EssentialsLike.class);
        when(essentials.getName()).thenReturn("Essentials");
        EssentialsUser user = new EssentialsUser(away.getUniqueId());
        when(essentials.getOfflineUser("Ines")).thenReturn(user);
        Command pay = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class));
        when(((PluginIdentifiableCommand) pay).getPlugin()).thenReturn(essentials);
        when(pay.getName()).thenReturn("pay");
        when(commands.getCommand("pay")).thenReturn(pay);
        assertTrue(rule.refuse(sender, "/pay Ines 5"));
    }

    @Test
    void onlyEcoBitsIsWorthALookupForANameNobodyHereKnows() {
        OfflinePlayer away = offline("Ines", Gamemode.IRONMAN);
        when(server.getOfflinePlayerIfCached("Ines")).thenReturn(null);
        when(server.getOfflinePlayer("Ines")).thenReturn(away);
        assertFalse(rule.refuse(sender, "/pay Ines 5"));
        verify(server, never()).getOfflinePlayer("Ines");

        Command pay = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class));
        when(pay.getName()).thenReturn("pay");
        Plugin ecoBits = mock(Plugin.class);
        when(ecoBits.getName()).thenReturn("EcoBits");
        when(((PluginIdentifiableCommand) pay).getPlugin()).thenReturn(ecoBits);
        when(commands.getCommand("pay")).thenReturn(pay);
        assertTrue(rule.refuse(sender, "/pay Ines 5"));

        Command currency = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class));
        when(currency.getName()).thenReturn("m");
        when(((PluginIdentifiableCommand) currency).getPlugin()).thenReturn(ecoBits);
        when(commands.getCommand("m")).thenReturn(currency);
        assertTrue(rule.refuse(sender, "/m pay Iris 5"), "a currency called m");
    }
}
