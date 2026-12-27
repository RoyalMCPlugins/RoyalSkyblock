package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.island.IslandRole;
import com.mystipixel.royalskyblock.takeover.EcoTakeOver;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// What a player without any profile starts their new one with when they join.
class NewProfileOnJoinTest {

    private static final UUID PLAYER = UUID.randomUUID();

    private final RoyalSkyblockPlugin plugin = mock(RoyalSkyblockPlugin.class, Mockito.RETURNS_DEEP_STUBS);
    private final Storage storage = mock(Storage.class);
    private final PlayerStateService state = mock(PlayerStateService.class, Mockito.RETURNS_DEEP_STUBS);
    private final Player player = mock(Player.class);
    private final PersistentDataContainer noted = mock(PersistentDataContainer.class);
    private MockedStatic<Bukkit> bukkit;
    private ProfileManager profiles;

    @BeforeEach
    void setUp() {
        bukkit = Mockito.mockStatic(Bukkit.class, Mockito.RETURNS_DEEP_STUBS);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(() -> Bukkit.getPlayer(PLAYER)).thenReturn(player);
        when(player.getUniqueId()).thenReturn(PLAYER);
        when(player.getName()).thenReturn("Alex");
        when(player.getPersistentDataContainer()).thenReturn(noted);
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFirstProfileIsTheOneTheirOldEcoDataWaitsOn(boolean first) {
        UUID waiting = UUID.randomUUID();
        TakeOver moved = new TakeOver(PLAYER, waiting, "", Map.of(), Set.of(), true);
        EcoTakeOver takeOver = mock(EcoTakeOver.class);
        when(takeOver.beforeLogin(eq(PLAYER), anyBoolean(), any())).thenAnswer(call -> {
            assertEquals(first, call.<Boolean>getArgument(1));
            call.<Consumer<UUID>>getArgument(2).accept(waiting);
            return moved;
        });
        when(storage.findTakeOver(PLAYER)).thenReturn(moved);
        profiles.setTakeOver(takeOver);
        if (!first) {   // they had one before, it is gone
            when(storage.getActiveProfile(PLAYER)).thenReturn(UUID.randomUUID());
        }

        assertTrue(profiles.preload(PLAYER));
        assertEquals(first ? waiting : null, profiles.preparedProfileId(PLAYER));
        profiles.handleJoin(player);

        ArgumentCaptor<UUID> active = ArgumentCaptor.forClass(UUID.class);
        verify(storage).setActiveProfile(eq(PLAYER), active.capture());
        assertEquals(first, waiting.equals(active.getValue()));
        if (first) {
            verify(state).save(player, waiting);
        }
        assertNull(profiles.preparedProfileId(PLAYER));
    }

    @Test
    void anOfflinePlayerIsPaidOnTheProfileThatWaits() {
        UUID waiting = UUID.randomUUID();
        when(storage.findTakeOver(PLAYER)).thenReturn(new TakeOver(PLAYER, waiting, "", Map.of(), Set.of(), true));
        profiles.setTakeOver(mock(EcoTakeOver.class));
        assertNull(profiles.peekActiveProfileId(PLAYER));
        assertEquals(waiting, profiles.preparedProfileId(PLAYER));
    }

    @Test
    void theLoginIsRefusedWhenTheMoveCouldNotBeDone() {
        EcoTakeOver takeOver = mock(EcoTakeOver.class);
        when(takeOver.beforeLogin(eq(PLAYER), anyBoolean(), any())).thenThrow(new StorageException("down", null));
        profiles.setTakeOver(takeOver);
        assertFalse(profiles.preload(PLAYER));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void whatTheyCarriedWithoutThePluginIsStoredBeforeTheirProfileReplacesIt(boolean stored) {
        Profile solo = new Profile(UUID.randomUUID(), PLAYER, "Apple", Gamemode.SOLO, 0);
        solo.putMember(new ProfileMember(PLAYER, "Alex", IslandRole.OWNER, 0));
        when(storage.getProfilesByOwner(PLAYER)).thenReturn(List.of(solo));
        when(storage.getActiveProfile(PLAYER)).thenReturn(solo.id());
        when(noted.get(any(), eq(PersistentDataType.INTEGER))).thenReturn(1000);
        when(player.getStatistic(Statistic.PLAY_ONE_MINUTE)).thenReturn(5000);
        ItemStack bread = mock(ItemStack.class);
        when(bread.getAmount()).thenReturn(3);
        ProfileData row = ProfileData.fresh();
        when(state.savedData(any(), eq(PLAYER))).thenReturn(null);
        when(state.carried(player)).thenReturn(List.of(bread));
        when(state.leftoverRow(List.of(bread))).thenReturn(row);
        when(state.rows().saveNow(SetAsideItems.id(PLAYER, 0), PLAYER, row)).thenReturn(stored);
        when(plugin.messages().raw(any(String.class))).thenReturn("");

        profiles.handleJoin(player);

        verify(state, times(stored ? 1 : 0)).load(eq(player), eq(solo.id()), any());
        verify(player, times(stored ? 1 : 0)).saveData();
        assertEquals(!stored, profiles.refused(PLAYER));
    }

    @ParameterizedTest
    @CsvSource({"true,1000,true", "false,1000,true", "true,3000,false", "false,3000,false", "true,0,false"})
    void theirFirstVisitToAnotherServerStoresWhatThatServerStillHad(boolean preload, long lastHere, boolean stored) {
        Profile solo = new Profile(UUID.randomUUID(), PLAYER, "Apple", Gamemode.SOLO, 2000);
        solo.putMember(new ProfileMember(PLAYER, "Alex", IslandRole.OWNER, 2000));
        when(storage.getProfilesByOwner(PLAYER)).thenReturn(List.of(solo));
        when(storage.getActiveProfile(PLAYER)).thenReturn(solo.id());
        when(player.getLastPlayed()).thenReturn(lastHere);
        ItemStack bread = mock(ItemStack.class);
        when(bread.getAmount()).thenReturn(3);
        ProfileData row = ProfileData.fresh();
        when(state.savedData(any(), eq(PLAYER))).thenReturn(null);
        when(state.carried(player)).thenReturn(List.of(bread));
        when(state.leftoverRow(List.of(bread))).thenReturn(row);
        when(state.rows().saveNow(SetAsideItems.id(PLAYER, 0), PLAYER, row)).thenReturn(true);

        join(preload);

        verify(state.rows(), times(stored ? 1 : 0)).saveNow(SetAsideItems.id(PLAYER, 0), PLAYER, row);
        verify(state).load(eq(player), eq(solo.id()), any());
        assertFalse(profiles.refused(PLAYER));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCoopPayoutTellsTheNotesStoredWithIt(boolean rowLeft) {
        Profile solo = new Profile(UUID.randomUUID(), PLAYER, "Apple", Gamemode.SOLO, 0);
        solo.putMember(new ProfileMember(PLAYER, "Alex", IslandRole.OWNER, 0));
        UUID coop = UUID.randomUUID();
        when(storage.getProfile(solo.id())).thenReturn(solo);
        when(storage.getActiveProfile(PLAYER)).thenReturn(solo.id());
        when(storage.getCoopPayouts(PLAYER)).thenReturn(List.of(coop));
        when(plugin.messages().raw(any(String.class))).thenReturn("");
        ProfileData row = new ProfileData(null, null, 0, 0f, 20, 20, 5f, Map.of("garden:seq", "7"));
        when(state.savedData(coop, PLAYER)).thenReturn(rowLeft ? row : null);
        when(state.itemsOf(row)).thenReturn(List.of());
        org.bukkit.plugin.PluginManager events = mock(org.bukkit.plugin.PluginManager.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(events);

        profiles.deliverCoopPayouts(player);

        ArgumentCaptor<com.mystipixel.royalskyblock.api.CoopPayoutEvent> fired =
                ArgumentCaptor.forClass(com.mystipixel.royalskyblock.api.CoopPayoutEvent.class);
        verify(events).callEvent(fired.capture());
        assertEquals(rowLeft ? "7" : null, fired.getValue().getNote("garden:seq"));
    }

    private void join(boolean preload) {
        if (preload) {
            profiles.preload(PLAYER);
        }
        profiles.handleJoin(player);
    }
}
