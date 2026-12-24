package com.mystipixel.royalskyblock.island;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The in-memory model of one island. An island belongs to a
 * {@link com.mystipixel.royalskyblock.profile.Profile}, which owns the roster, so membership and roles
 * resolve through the profile. Blocks live in the ASP slime data source. Home coordinates are relative
 * to the island world's origin.
 */
public final class Island {

    private final UUID id;
    private UUID profileId;
    private final String worldName;
    private final long createdAt;

    private int radius;
    private double level;
    // highest integer level whose level-up rewards have been paid out
    private int rewardLevel;
    // highest integer level whose perk unlock-commands have run
    private int perkLevel;

    // epoch millis of the last unload, or 0 while loaded; offline simulation reads it on the next load
    private long unloadedAt;

    private double homeX, homeY, homeZ;
    private float homeYaw, homePitch;

    // guest spawn (where visitors land), in island-world coordinates; unset means visitors use home
    private boolean hasGuestHome;
    private double guestX, guestY, guestZ;
    private float guestYaw, guestPitch;

    // the row's version when this copy was read; every database write raises it
    private long version;

    // upgrade tier per upgrade key (e.g. "size" -> 3)
    private final Map<String, Integer> upgrades = new ConcurrentHashMap<>();

    // explicitly set setting overrides; unset settings use their default
    private final Map<String, Boolean> settings = new ConcurrentHashMap<>();

    // players this island bans or trusts
    private final Map<UUID, Guest> guests = new ConcurrentHashMap<>();

    /** What an island remembers about someone who isn't on its roster. */
    public enum GuestStatus { BANNED, TRUSTED }

    /**
     * A banned or trusted player; the name is the one they had when they were added. Trust is for the profile they
     * were on then: on another of their own, items would cross between the two through this island.
     */
    public record Guest(UUID player, String name, GuestStatus status, @Nullable UUID profile) {
    }

    // counts changes made on this server, so a row read before one is not copied over it
    private volatile int edits;

    public Island(UUID id, UUID profileId, String worldName, long createdAt) {
        this.id = id;
        this.profileId = profileId;
        this.worldName = worldName;
        this.createdAt = createdAt;
    }

    public UUID id() {
        return id;
    }

    public UUID profileId() {
        return profileId;
    }

    public void setProfileId(UUID profileId) {
        this.profileId = profileId;
    }

    public String worldName() {
        return worldName;
    }

    public long createdAt() {
        return createdAt;
    }

    public int radius() {
        return radius;
    }

    public void setRadius(int radius) {
        this.radius = radius;
    }

    public double level() {
        return level;
    }

    public void setLevel(double level) {
        this.level = level;
    }

    public int rewardLevel() {
        return rewardLevel;
    }

    public void setRewardLevel(int rewardLevel) {
        this.rewardLevel = rewardLevel;
    }

    public int perkLevel() {
        return perkLevel;
    }

    public void setPerkLevel(int perkLevel) {
        this.perkLevel = perkLevel;
    }

    /** Epoch millis of the last unload, or 0 if the world is loaded / has never unloaded. */
    public long unloadedAt() {
        return unloadedAt;
    }

    public void setUnloadedAt(long unloadedAt) {
        this.unloadedAt = unloadedAt;
    }

    public long version() {
        return version;
    }

    public void setVersion(long version) {
        this.version = version;
    }

    /**
     * Takes every stored field from a fresh read of the same island, in place: menus and services keep
     * references to the cached object.
     */
    public void copyFrom(Island fresh) {
        this.profileId = fresh.profileId;
        this.radius = fresh.radius;
        this.level = fresh.level;
        this.rewardLevel = fresh.rewardLevel;
        this.perkLevel = fresh.perkLevel;
        this.unloadedAt = fresh.unloadedAt;
        setHome(fresh.homeX, fresh.homeY, fresh.homeZ, fresh.homeYaw, fresh.homePitch);
        loadGuestHome(fresh.serializeGuestHome());
        loadUpgrades(fresh.serializeUpgrades());
        loadSettings(fresh.serializeSettings());
        loadGuests(fresh.serializeGuests());
        this.version = fresh.version;
    }

    public int upgradeTier(String key) {
        return upgrades.getOrDefault(key, 0);
    }

    public void setUpgradeTier(String key, int tier) {
        upgrades.put(key, tier);
    }

    public Map<String, Integer> upgrades() {
        return new HashMap<>(upgrades);
    }

    /** Serialize tiers as {@code key=tier,key=tier} for the {@code upgrades} column. */
    public String serializeUpgrades() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : upgrades.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public void loadUpgrades(String serialized) {
        upgrades.clear();
        if (serialized == null || serialized.isBlank()) {
            return;
        }
        for (String pair : serialized.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    upgrades.put(pair.substring(0, eq).trim(), Integer.parseInt(pair.substring(eq + 1).trim()));
                } catch (NumberFormatException ignored) {
                    // skip malformed
                }
            }
        }
    }

    public boolean isEnabled(IslandSetting setting) {
        return settings.getOrDefault(setting.key(), setting.defaultEnabled());
    }

    public void setSetting(IslandSetting setting, boolean enabled) {
        settings.put(setting.key(), enabled);
    }

    /** Serialize overrides as {@code key=1,key=0} for the {@code settings} column. */
    public String serializeSettings() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Boolean> e : settings.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('=').append(e.getValue() ? '1' : '0');
        }
        return sb.toString();
    }

    /** A serialized settings value with one key set and the others kept. */
    public static String withSetting(String serialized, String key, boolean enabled) {
        Island merged = new Island(new UUID(0, 0), new UUID(0, 0), "", 0);
        merged.loadSettings(serialized);
        merged.settings.put(key, enabled);
        return merged.serializeSettings();
    }

    /** A serialized upgrades value with one tier set and the others kept. */
    public static String withUpgradeTier(String serialized, String key, int tier) {
        Island merged = new Island(new UUID(0, 0), new UUID(0, 0), "", 0);
        merged.loadUpgrades(serialized);
        merged.upgrades.put(key, tier);
        return merged.serializeUpgrades();
    }

    /** One tier read from a serialized upgrades value, 0 when the key is absent. */
    public static int upgradeTierIn(String serialized, String key) {
        Island parsed = new Island(new UUID(0, 0), new UUID(0, 0), "", 0);
        parsed.loadUpgrades(serialized);
        return parsed.upgradeTier(key);
    }

    /** Load overrides from the serialized {@code settings} column value. */
    public void loadSettings(String serialized) {
        settings.clear();
        if (serialized == null || serialized.isBlank()) {
            return;
        }
        for (String pair : serialized.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                settings.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim().equals("1"));
            }
        }
    }

    public boolean isBanned(UUID player) {
        Guest guest = guests.get(player);
        return guest != null && guest.status() == GuestStatus.BANNED;
    }

    /** The profile a trusted player is trusted on, or null when the island doesn't trust them. */
    public @Nullable UUID trustedProfile(UUID player) {
        Guest guest = guests.get(player);
        return guest != null && guest.status() == GuestStatus.TRUSTED ? guest.profile() : null;
    }

    int edits() {
        return edits;
    }

    // main thread
    void edited() {
        edits++;
    }

    /** Everyone with this status, by name. */
    public java.util.List<Guest> guests(GuestStatus status) {
        return guests.values().stream().filter(guest -> guest.status() == status)
                .sorted(java.util.Comparator.comparing(Guest::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** Bans or trusts a player, replacing whichever they were. */
    public void setGuest(Guest guest) {
        guests.put(guest.player(), guest);
    }

    /** False when the island had neither banned nor trusted them. */
    public boolean removeGuest(UUID player) {
        return guests.remove(player) != null;
    }

    /** Serialize as {@code uuid:B::name,uuid:T:profile:name} for the {@code guests} column. */
    public String serializeGuests() {
        StringBuilder sb = new StringBuilder();
        for (Guest guest : guests.values()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(guest.player()).append(':').append(guest.status() == GuestStatus.BANNED ? 'B' : 'T')
                    .append(':').append(guest.profile() == null ? "" : guest.profile())
                    .append(':').append(guest.name().replace(',', '_'));
        }
        return sb.toString();
    }

    public void loadGuests(@Nullable String serialized) {
        Map<UUID, Guest> read = new HashMap<>();
        if (serialized != null && !serialized.isBlank()) {
            for (String entry : serialized.split(",")) {
                String[] parts = entry.split(":", 4);
                if (parts.length < 4) {
                    continue;
                }
                try {
                    UUID player = UUID.fromString(parts[0]);
                    read.put(player, new Guest(player, parts[3],
                            parts[1].equals("B") ? GuestStatus.BANNED : GuestStatus.TRUSTED,
                            parts[2].isEmpty() ? null : UUID.fromString(parts[2])));
                } catch (IllegalArgumentException ignored) {
                    // skip malformed
                }
            }
        }
        // never empty in between: protection reads this while another server's change is copied in
        guests.keySet().retainAll(read.keySet());
        guests.putAll(read);
    }

    /** A serialized guests value with one player set (null removes them) and the others kept. */
    public static String withGuest(@Nullable String serialized, UUID player, @Nullable Guest guest) {
        Island merged = new Island(new UUID(0, 0), new UUID(0, 0), "", 0);
        merged.loadGuests(serialized);
        if (guest == null) {
            merged.removeGuest(player);
        } else {
            merged.setGuest(guest);
        }
        return merged.serializeGuests();
    }

    public void setHome(double x, double y, double z, float yaw, float pitch) {
        this.homeX = x;
        this.homeY = y;
        this.homeZ = z;
        this.homeYaw = yaw;
        this.homePitch = pitch;
    }

    public double homeX() { return homeX; }
    public double homeY() { return homeY; }
    public double homeZ() { return homeZ; }
    public float homeYaw() { return homeYaw; }
    public float homePitch() { return homePitch; }

    /** Resolve the home as a live Bukkit {@link Location}, or {@code null} if the world isn't loaded. */
    public @Nullable Location homeLocation() {
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, homeX, homeY, homeZ, homeYaw, homePitch);
    }

    public boolean hasGuestHome() {
        return hasGuestHome;
    }

    public void setGuestHome(double x, double y, double z, float yaw, float pitch) {
        this.hasGuestHome = true;
        this.guestX = x;
        this.guestY = y;
        this.guestZ = z;
        this.guestYaw = yaw;
        this.guestPitch = pitch;
    }

    /** Where a visitor should land: the guest spawn if set, otherwise the island home. */
    public @Nullable Location guestOrHomeLocation() {
        if (!hasGuestHome) {
            return homeLocation();
        }
        World world = Bukkit.getWorld(worldName);
        return world == null ? null : new Location(world, guestX, guestY, guestZ, guestYaw, guestPitch);
    }

    public String serializeGuestHome() {
        return hasGuestHome ? guestX + "," + guestY + "," + guestZ + "," + guestYaw + "," + guestPitch : "";
    }

    public void loadGuestHome(String serialized) {
        hasGuestHome = false;
        if (serialized == null || serialized.isBlank()) {
            return;
        }
        String[] p = serialized.split(",");
        if (p.length == 5) {
            try {
                setGuestHome(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                        Float.parseFloat(p[3]), Float.parseFloat(p[4]));
            } catch (NumberFormatException ignored) {
                hasGuestHome = false;
            }
        }
    }
}
