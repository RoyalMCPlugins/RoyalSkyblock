package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.island.IslandRole;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// What a player without any profile starts their new one with when they join.
class NewProfileOnJoinTest {

    private static final UUID PLAYER = UUID.randomUUID();

    private final RoyalSkyblockPlugin plugin = mock(RoyalSkyblockPlugin.class, Mockito.RETURNS_DEEP_STUBS);
    private final Storage storage = mock(Storage.class);
    private final PlayerStateService state = mock(PlayerStateService.class, Mockito.RETURNS_DEEP_STUBS);
    private final Player player = mock(Player.class);
    private MockedStatic<Bukkit> bukkit;
    private ProfileManager profiles;

    @BeforeEach
    void setUp() {
        bukkit = Mockito.mockStatic(Bukkit.class, Mockito.RETURNS_DEEP_STUBS);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(() -> Bukkit.getPlayer(PLAYER)).thenReturn(player);
        when(player.getUniqueId()).thenReturn(PLAYER);
        when(player.getName()).thenReturn("Alex");
        when(plugin.network()).thenReturn(null);
        when(plugin.db()).thenReturn(null);
        when(storage.getProfilesByOwner(PLAYER)).thenReturn(List.of());
        when(storage.getCoopPayouts(PLAYER)).thenReturn(List.of());
        when(storage.insertProfile(any())).thenReturn(true);
        profiles = new ProfileManager(plugin, storage, state);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFirstProfileKeepsWhatTheyCarry(boolean preload) {
        join(preload);
        verify(state).save(eq(player), any());
        verify(state, never()).load(any(), any());
        verify(state, never()).load(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLaterOneStartsEmpty(boolean preload) {
        Profile coop = new Profile(UUID.randomUUID(), UUID.randomUUID(), "Apple", Gamemode.COOP, 0);
        coop.putMember(new ProfileMember(coop.owner(), "Sam", IslandRole.OWNER, 0));
        when(storage.getActiveProfile(PLAYER)).thenReturn(coop.id());
        when(storage.findProfile(coop.id())).thenReturn(coop);

        join(preload);
        verify(state, never()).save(any(), any());
        verify(state).load(eq(player), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aProfileThatCouldNotBeStoredIsNotUsed(boolean preload) {
        when(storage.insertProfile(any())).thenReturn(false);
        when(plugin.messages().raw(any(String.class))).thenReturn("");
        join(preload);
        verify(storage, never()).setActiveProfile(any(), any());
        verify(state, never()).save(any(), any());
        verify(player).kick(any());
        assertTrue(profiles.refused(PLAYER));
    }

    private void join(boolean preload) {
        if (preload) {
            profiles.preload(PLAYER);
        }
        profiles.handleJoin(player);
    }
}
