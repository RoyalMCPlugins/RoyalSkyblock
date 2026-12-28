package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import com.mystipixel.royalskyblock.api.ProfileInfo;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.message.ReasonException;
import com.mystipixel.royalskyblock.util.ReloadSafeTasks;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Which profiles other plugins are told about while one of them is being deleted.
class ProfileListTest {

    private static final UUID PLAYER = UUID.randomUUID();

    private final RoyalSkyblockPlugin plugin = mock(RoyalSkyblockPlugin.class, Mockito.RETURNS_DEEP_STUBS);
    private final Storage storage = mock(Storage.class);
    private final Player player = mock(Player.class);
    private final PluginManager events = mock(PluginManager.class);
    private final Profile first = profile("Apple", 1);
    private final Profile second = profile("Banana", 2);
    private final List<Profile> stored = new ArrayList<>(List.of(first, second));
    private final CompletableFuture<Void> claimed = CompletableFuture.completedFuture(null);
    private final CompletableFuture<Void> islandGone = new CompletableFuture<>();
    private final Queue<Runnable> nextTick = new ArrayDeque<>();
    private final List<List<UUID>> listedAtEvent = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;
    private boolean mainThread = true;
    private ProfileManager profiles;

    @BeforeEach
    void setUp() {
        bukkit = Mockito.mockStatic(Bukkit.class, Mockito.RETURNS_DEEP_STUBS);
        bukkit.when(Bukkit::isPrimaryThread).thenAnswer(call -> mainThread);
        bukkit.when(Bukkit::getPluginManager).thenReturn(events);
        doAnswer(call -> {
            if (call.getArgument(0) instanceof ProfileDeleteEvent) {
                listedAtEvent.add(listed());
            }
            return null;
        }).when(events).callEvent(any());
        when(player.getUniqueId()).thenReturn(PLAYER);
        when(plugin.network()).thenReturn(null);

        ReloadSafeTasks tasks = mock(ReloadSafeTasks.class);
        doAnswer(call -> nextTick.add(call.getArgument(0))).when(tasks).next(any());
        when(plugin.reloadSafe()).thenReturn(tasks);
        DbExecutor db = mock(DbExecutor.class);
        when(db.submit(anyString(), Mockito.<Callable<Object>>any())).thenAnswer(call ->
                CompletableFuture.completedFuture(call.<Callable<?>>getArgument(1).call()));
        when(plugin.db()).thenReturn(db);

        Island island = mock(Island.class);
        when(island.id()).thenReturn(UUID.randomUUID());
        when(plugin.islands().getIslandByProfileFresh(first.id())).thenReturn(island);
        when(plugin.islands().claimForDelete(any())).thenReturn(claimed);
        when(plugin.islands().askDelete(any(), any(), any())).thenReturn(null);
        when(plugin.islands().deleteIsland(any())).thenReturn(islandGone);
        when(plugin.resetCooldown().refusal(any())).thenReturn(null);

        when(storage.getProfilesByOwner(PLAYER)).thenAnswer(call -> List.copyOf(stored));
        when(storage.getProfile(first.id())).thenReturn(first);
        when(storage.findProfile(first.id())).thenReturn(first);
        when(storage.deleteProfile(first.id())).thenAnswer(call -> stored.remove(first));
        profiles = new ProfileManager(plugin, storage, mock(PlayerStateService.class, Mockito.RETURNS_DEEP_STUBS));
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void aProfileIsLeftOutWhileItsIslandIsBeingDeleted() {
        assertEquals(List.of(first.id(), second.id()), listed());
        CompletableFuture<Boolean> result = profiles.deleteProfile(player, first.id());
        assertFalse(result.isDone());
        assertEquals(List.of(second.id()), listed());

        islandGone.complete(null);
        assertTrue(result.join());
        assertEquals(List.of(List.of(second.id())), listedAtEvent);
        assertFalse(profiles.isDeleting(first.id()));
    }

    @Test
    void aProfileIsListedAgainWhenItCouldNotBeDeleted() {
        CompletableFuture<Boolean> result = profiles.deleteProfile(player, first.id());
        islandGone.completeExceptionally(new IllegalStateException("archive failed"));
        assertTrue(result.isCompletedExceptionally());
        assertEquals(List.of(first.id(), second.id()), listed());
        assertTrue(listedAtEvent.isEmpty());
    }

    @Test
    void aListReadBeforeTheRowWentStillLeavesItOutUntilTheEvent() {
        CompletableFuture<Boolean> result = profiles.deleteProfile(player, first.id());
        mainThread = false;   // a delete can end on the storage thread, the event is then a tick away
        islandGone.complete(null);
        assertTrue(result.join());
        assertTrue(listedAtEvent.isEmpty());

        stored.addFirst(first);   // what a read that began before the delete still has
        assertEquals(List.of(second.id()), listed());
        assertTrue(profiles.isDeleting(first.id()));

        mainThread = true;
        List.copyOf(nextTick).forEach(Runnable::run);
        assertEquals(List.of(List.of(second.id())), listedAtEvent);
        assertFalse(profiles.isDeleting(first.id()));
    }

    @Test
    void aProfileIsLeftOutWhileTheClaimIsWaitingAndBackWhenItIsRefused() {
        CompletableFuture<Void> waiting = new CompletableFuture<>();
        when(plugin.islands().claimForDelete(any())).thenReturn(waiting);
        CompletableFuture<Boolean> result = profiles.deleteProfile(player, first.id());
        assertEquals(List.of(second.id()), listed());
        waiting.completeExceptionally(new IllegalStateException("on another server"));
        assertTrue(result.isCompletedExceptionally());
        assertEquals(List.of(first.id(), second.id()), listed());
    }

    @Test
    void aProfileIsLeftOutWhenItsDeleteBeginsDuringTheRead() {
        boolean[] asked = {false};
        when(storage.getProfilesByOwner(PLAYER)).thenAnswer(call -> {
            List<Profile> read = List.copyOf(stored);
            if (!asked[0]) {
                asked[0] = true;
                profiles.deleteProfile(player, first.id());
            }
            return read;
        });
        assertEquals(List.of(second.id()), listed());
    }

    @Test
    void askingTwiceDeletesOnce() {
        CompletableFuture<Boolean> result = profiles.deleteProfile(player, first.id());
        assertFalse(profiles.deleteProfile(player, first.id()).join());
        assertEquals(List.of(second.id()), listed());
        islandGone.complete(null);
        assertTrue(result.join());
        assertEquals(1, listedAtEvent.size());
        verify(plugin.islands()).deleteIsland(any());
    }

    @Test
    void aDeleteThatThrowsAtOnceIsOver() {
        when(plugin.islands().deleteIsland(any())).thenThrow(new IllegalStateException("no database"));
        assertTrue(profiles.deleteProfile(player, first.id()).isCompletedExceptionally());
        assertEquals(List.of(first.id(), second.id()), listed());
    }

    @Test
    void nobodySwitchesToAProfileThatIsBeingDeleted() {
        profiles.deleteProfile(player, first.id());
        CompletionException refused = assertThrows(CompletionException.class,
                () -> profiles.switchProfile(player, first.id()).join());
        assertEquals("profile.errors.deleting", ((ReasonException) refused.getCause()).reason().key());
        verify(storage, never()).setActiveProfile(any(), any());
    }

    private List<UUID> listed() {
        return profiles.listProfiles(PLAYER).join().stream().map(ProfileInfo::id).toList();
    }

    private static Profile profile(String name, long createdAt) {
        return new Profile(UUID.randomUUID(), PLAYER, name, Gamemode.SOLO, createdAt);
    }
}
