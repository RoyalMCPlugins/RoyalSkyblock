package com.mystipixel.royalskyblock.data;

import com.mystipixel.royalcommon.storage.Dialect;
import com.mystipixel.royalcommon.storage.Tx;
import com.mystipixel.royalcommon.storage.TxRunner;
import com.mystipixel.royalskyblock.profile.ProfileData;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Which server may load and save a player, for servers behind a proxy ({@code network.enabled}). The row in
 * {@code rsb_player_session} decides: whoever holds it ACTIVE. Its {@code epoch} goes up each time the player is
 * taken over, and every save names the epoch it belongs to, so a server that was paused or cut off can't write
 * over what happened since.
 *
 * <p>A proxy logs a player in on the new server before it leaves the old one, so the new server asks for the
 * player ({@link #request}) and the old one saves and lets go in one transaction ({@link #grant}).
 *
 * <p>All methods block. Times are the database's.
 */
public final class PlayerSessions {

    public static final String TABLE = "rsb_player_session";
    static final String REQUESTS = "rsb_handoff_requests";
    static final String ARRIVALS = "rsb_arrivals";

    /**
     * @param fresh  a new session began: anything of the player still in memory here may be out of date
     * @param holder the server that has the player, when the claim failed
     */
    public record Claim(boolean granted, boolean fresh, long epoch, @Nullable String holder) {
    }

    public enum Grant {
        /** Saved and let go. */
        DONE,
        /** The other server no longer wants the player: nothing was written, they are still held here. */
        WITHDRAWN,
        /** This server doesn't hold the player any more: nothing was written. */
        NOT_HELD
    }

    /** Another server is waiting for a player held here. */
    public record Request(UUID player, String server) {
    }

    /** Where a player is going once they are on the other server. */
    public record Arrival(boolean home, @Nullable UUID profile, String name) {
    }

    private record Row(String server, String run, boolean active, long epoch, long age) {
        boolean heldBy(String id, long atEpoch) {
            return active && server.equals(id) && epoch == atEpoch;
        }
    }

    private final TxRunner db;
    private final String serverId;
    private final Duration staleAfter;
    // tells this server from an earlier run of it, and from another one given the same id by mistake
    private final String run = UUID.randomUUID().toString();

    public PlayerSessions(TxRunner db, String serverId, Duration staleAfter) {
        this.db = db;
        this.serverId = serverId;
        this.staleAfter = staleAfter;
    }

    public String serverId() {
        return serverId;
    }

    // waits for a running takeover or save of the same player; every transaction here starts with this
    private @Nullable Row lock(Tx tx, UUID player) throws SQLException {
        String now = db.dialect().nowMillis();
        String sql = "SELECT server_id, run_id, state, epoch, " + now + " - updated_at FROM " + TABLE + " WHERE uuid = ?"
                + (db.dialect() == Dialect.MYSQL ? " FOR UPDATE" : "");
        try (PreparedStatement st = tx.connection().prepareStatement(sql)) {
            st.setString(1, player.toString());
            try (ResultSet row = st.executeQuery()) {
                return row.next() ? new Row(row.getString(1), row.getString(2), "ACTIVE".equals(row.getString(3)),
                        row.getLong(4), row.getLong(5)) : null;
            }
        }
    }

    private static int update(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                if (params[i] instanceof Long number) {
                    st.setLong(i + 1, number);
                } else {
                    st.setString(i + 1, params[i] == null ? null : params[i].toString());
                }
            }
            return st.executeUpdate();
        }
    }

    /** Takes the player if no other server has them, or the one that does has stopped. */
    public Claim claim(UUID player) throws SQLException {
        String now = db.dialect().nowMillis();
        return db.inTransaction(tx -> {
            update(tx.connection(), db.dialect().insertIgnore() + " INTO " + TABLE
                    + " (uuid, server_id, state, updated_at, epoch) VALUES (?, '', 'SAVED', 0, 0)", player);
            Row row = lock(tx, player);
            if (row == null) {
                throw new SQLException("no session row for " + player);
            }
            boolean here = row.server().equals(serverId);
            boolean ours = row.active() && here && run.equals(row.run());
            // left by this server when it crashed: nobody refreshes it, so half the time is enough to be sure
            long stale = here ? staleAfter.toMillis() / 2 : staleAfter.toMillis();
            if (row.active() && !ours && row.age() <= stale) {
                return new Claim(false, false, 0, row.server());
            }
            // the same session when it is ours already: a relog here, whose last save must still land
            long epoch = ours ? row.epoch() : row.epoch() + 1;
            update(tx.connection(), "UPDATE " + TABLE + " SET server_id = ?, run_id = ?, state = 'ACTIVE', epoch = ?, updated_at = "
                    + now + " WHERE uuid = ?", serverId, run, epoch, player);
            update(tx.connection(), "DELETE FROM " + REQUESTS + " WHERE uuid = ? AND server_id = ?", player, serverId);
            return new Claim(true, !ours, epoch, null);
        });
    }

    /** Whether the player is held here in that session. Waits for a running transaction on them to end. */
    public boolean holds(UUID player, long epoch) throws SQLException {
        return db.inTransaction(tx -> {
            Row row = lock(tx, player);
            return row != null && row.heldBy(serverId, epoch);
        });
    }

    /** One look, without waiting: the server that holds the player now, or null when they are free. */
    public @Nullable String holder(UUID player) throws SQLException {
        String sql = "SELECT server_id FROM " + TABLE + " WHERE uuid = ? AND state = 'ACTIVE' AND "
                + db.dialect().nowMillis() + " - updated_at <= ?";
        try (Connection c = db.dataSource().getConnection(); PreparedStatement st = c.prepareStatement(sql)) {
            st.setString(1, player.toString());
            st.setLong(2, staleAfter.toMillis());
            try (ResultSet row = st.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    /** Writes a save of that session. False, and nothing written, when the player isn't held in it any more. */
    public boolean save(UUID player, long epoch, UUID profile, ProfileData data) throws SQLException {
        return db.inTransaction(tx -> {
            Row row = lock(tx, player);
            if (row == null || !row.heldBy(serverId, epoch)) {
                return false;
            }
            SqlStorage.writeProfileData(tx.connection(), db.dialect(), profile, player, data);
            return true;
        });
    }

    /** As {@link #save}, for the active profile. */
    public boolean setActiveProfile(UUID player, long epoch, UUID profile) throws SQLException {
        return db.inTransaction(tx -> {
            Row row = lock(tx, player);
            if (row == null || !row.heldBy(serverId, epoch)) {
                return false;
            }
            SqlStorage.writeActiveProfile(tx.connection(), db.dialect(), player, profile);
            return true;
        });
    }

    /**
     * Ends the session, with its last save when there is one. False, and nothing written, when it had ended
     * already; so it can be repeated after a lost answer.
     */
    public boolean end(UUID player, long epoch, @Nullable UUID profile, @Nullable ProfileData data) throws SQLException {
        return db.inTransaction(tx -> {
            Row row = lock(tx, player);
            if (row == null || !row.heldBy(serverId, epoch)) {
                return false;
            }
            finish(tx, player, profile, data);
            return true;
        });
    }

    /** As {@link #end}, but only while {@code server} still waits for the player. */
    public Grant grant(UUID player, long epoch, UUID profile, ProfileData data, String server) throws SQLException {
        return db.inTransaction(tx -> {
            Row row = lock(tx, player);
            if (row == null || !row.heldBy(serverId, epoch)) {
                return Grant.NOT_HELD;
            }
            // deleted, so the server withdrawing at the same moment has to wait and then sees who has the player
            if (update(tx.connection(), "DELETE FROM " + REQUESTS + " WHERE uuid = ? AND server_id = ?"
                    + " AND state = 'WANTED' AND expires_at >= " + db.dialect().nowMillis(), player, server) == 0) {
                return Grant.WITHDRAWN;
            }
            finish(tx, player, profile, data);
            return Grant.DONE;
        });
    }

    private void finish(Tx tx, UUID player, @Nullable UUID profile, @Nullable ProfileData data) throws SQLException {
        if (profile != null && data != null) {
            SqlStorage.writeProfileData(tx.connection(), db.dialect(), profile, player, data);
        }
        update(tx.connection(), "UPDATE " + TABLE + " SET state = 'SAVED', updated_at = " + db.dialect().nowMillis()
                + " WHERE uuid = ?", player);
    }

    /**
     * Tells the other servers that these sessions are alive.
     *
     * @param sessions the epoch each player is held in
     * @return the players this server doesn't hold any more
     */
    public Set<UUID> heartbeat(Map<UUID, Long> sessions) throws SQLException {
        Set<UUID> lost = new HashSet<>(sessions.keySet());
        List<UUID> players = new ArrayList<>(sessions.keySet());
        for (int from = 0; from < players.size(); from += 500) {
            List<UUID> chunk = players.subList(from, Math.min(players.size(), from + 500));
            String mine = " WHERE server_id = ? AND state = 'ACTIVE' AND uuid IN ("
                    + String.join(", ", Collections.nCopies(chunk.size(), "?")) + ")";
            Object[] params = new Object[chunk.size() + 1];
            params[0] = serverId;
            for (int i = 0; i < chunk.size(); i++) {
                params[i + 1] = chunk.get(i);
            }
            try (Connection c = db.dataSource().getConnection()) {
                update(c, "UPDATE " + TABLE + " SET updated_at = " + db.dialect().nowMillis() + mine, params);
                try (PreparedStatement st = c.prepareStatement("SELECT uuid, epoch FROM " + TABLE + mine)) {
                    for (int i = 0; i < params.length; i++) {
                        st.setString(i + 1, params[i].toString());
                    }
                    try (ResultSet row = st.executeQuery()) {
                        while (row.next()) {
                            UUID player = UUID.fromString(row.getString(1));
                            if (sessions.get(player) == row.getLong(2)) {
                                lost.remove(player);
                            }
                        }
                    }
                }
            }
        }
        return lost;
    }

    /** Every session the database says this run of the server has. */
    public Map<UUID, Long> held() throws SQLException {
        Map<UUID, Long> out = new java.util.HashMap<>();
        try (Connection c = db.dataSource().getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT uuid, epoch FROM " + TABLE + " WHERE server_id = ? AND run_id = ? AND state = 'ACTIVE'")) {
            st.setString(1, serverId);
            st.setString(2, run);
            try (ResultSet row = st.executeQuery()) {
                while (row.next()) {
                    out.put(UUID.fromString(row.getString(1)), row.getLong(2));
                }
            }
        }
        return out;
    }

    /** Asks the server that has the player to let them go to this one. */
    public void request(UUID player, Duration valid) throws SQLException {
        String until = db.dialect().nowMillis() + " + ?";
        db.inTransaction(tx -> {
            update(tx.connection(), "DELETE FROM " + REQUESTS + " WHERE uuid = ? AND server_id = ?", player, serverId);
            return update(tx.connection(), "INSERT INTO " + REQUESTS + " (uuid, server_id, state, expires_at)"
                    + " VALUES (?, ?, 'WANTED', " + until + ")", player, serverId, valid.toMillis());
        });
    }

    /** Why the player can't come, or null while there is no answer. */
    public @Nullable String refusal(UUID player) throws SQLException {
        try (Connection c = db.dataSource().getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT reason FROM " + REQUESTS + " WHERE uuid = ? AND server_id = ? AND state = 'REFUSED'")) {
            st.setString(1, player.toString());
            st.setString(2, serverId);
            try (ResultSet row = st.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    /** Takes this server's request back. After it, {@link #claim} tells for certain whether it was granted. */
    public void withdraw(UUID player) throws SQLException {
        db.inTransaction(tx -> update(tx.connection(),
                "DELETE FROM " + REQUESTS + " WHERE uuid = ? AND server_id = ?", player, serverId));
    }

    /** The requests of other servers for players held here. */
    public List<Request> requests() throws SQLException {
        List<Request> out = new ArrayList<>();
        try (Connection c = db.dataSource().getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT r.uuid, r.server_id FROM " + REQUESTS + " r JOIN " + TABLE + " s ON s.uuid = r.uuid"
                        + " WHERE s.server_id = ? AND s.state = 'ACTIVE' AND r.state = 'WANTED' AND r.server_id <> ?"
                        + " AND r.expires_at >= " + db.dialect().nowMillis())) {
            st.setString(1, serverId);
            st.setString(2, serverId);
            try (ResultSet row = st.executeQuery()) {
                while (row.next()) {
                    out.add(new Request(UUID.fromString(row.getString(1)), row.getString(2)));
                }
            }
        }
        return out;
    }

    public void refuse(Request request, String reason) throws SQLException {
        String text = reason.length() > 250 ? reason.substring(0, 250) : reason;
        db.inTransaction(tx -> update(tx.connection(), "UPDATE " + REQUESTS + " SET state = 'REFUSED', reason = ?"
                + " WHERE uuid = ? AND server_id = ? AND state = 'WANTED'", text, request.player(), request.server()));
    }

    /** Remembers where the player goes once they are on {@code server}. */
    public void sendTo(UUID player, String server, Arrival arrival, Duration valid) throws SQLException {
        String until = db.dialect().nowMillis() + " + ?";
        db.inTransaction(tx -> {
            update(tx.connection(), "DELETE FROM " + ARRIVALS + " WHERE uuid = ?", player);
            return update(tx.connection(), "INSERT INTO " + ARRIVALS + " (uuid, server_id, kind, profile_id, name,"
                            + " expires_at) VALUES (?, ?, ?, ?, ?, " + until + ")", player, server,
                    arrival.home() ? "HOME" : "VISIT", arrival.profile(), arrival.name(), valid.toMillis());
        });
    }

    /** Where the player who just came here is going, once; null when nowhere in particular. */
    public @Nullable Arrival arrival(UUID player) throws SQLException {
        return db.inTransaction(tx -> {
            Arrival arrival = null;
            try (PreparedStatement st = tx.connection().prepareStatement("SELECT kind, profile_id, name FROM " + ARRIVALS
                    + " WHERE uuid = ? AND server_id = ? AND expires_at >= " + db.dialect().nowMillis())) {
                st.setString(1, player.toString());
                st.setString(2, serverId);
                try (ResultSet row = st.executeQuery()) {
                    if (row.next()) {
                        String profile = row.getString(2);
                        arrival = new Arrival("HOME".equals(row.getString(1)),
                                profile == null ? null : UUID.fromString(profile), row.getString(3));
                    }
                }
            }
            update(tx.connection(), "DELETE FROM " + ARRIVALS + " WHERE uuid = ?", player);
            return arrival;
        });
    }

    public void forgetArrival(UUID player) throws SQLException {
        db.inTransaction(tx -> update(tx.connection(), "DELETE FROM " + ARRIVALS + " WHERE uuid = ?", player));
    }
}
