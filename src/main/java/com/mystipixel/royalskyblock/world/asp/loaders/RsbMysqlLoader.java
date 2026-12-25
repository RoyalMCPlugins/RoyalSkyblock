package com.mystipixel.royalskyblock.world.asp.loaders;

import com.infernalsuite.asp.api.exceptions.UnknownWorldException;
import com.infernalsuite.asp.api.loaders.SlimeLoader;
import com.mystipixel.royalskyblock.world.IslandTrash;
import com.mystipixel.royalskyblock.world.WorldArchive;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * A MySQL-backed {@link SlimeLoader} storing each island world as a blob row, so any server on a
 * network can load any island. Shipped here because the ASP fork doesn't expose its loader classes on
 * the plugin classpath. Uses its own small HikariCP pool, separate from the metadata pool.
 */
public final class RsbMysqlLoader implements SlimeLoader, WorldArchive, AutoCloseable {

    private static final String CREATE_TABLE =
            "CREATE TABLE IF NOT EXISTS rsb_slime_worlds ("
                    + "name VARCHAR(255) PRIMARY KEY, "
                    + "world LONGBLOB NOT NULL)";
    private static final String SELECT_WORLD = "SELECT world FROM rsb_slime_worlds WHERE name = ?";
    private static final String EXISTS_WORLD = "SELECT 1 FROM rsb_slime_worlds WHERE name = ?";
    private static final String LIST_WORLDS = "SELECT name FROM rsb_slime_worlds";
    private static final String UPSERT_WORLD =
            "INSERT INTO rsb_slime_worlds (name, world) VALUES (?, ?) ON DUPLICATE KEY UPDATE world = VALUES(world)";
    private static final String DELETE_WORLD = "DELETE FROM rsb_slime_worlds WHERE name = ?";

    private static final String ADD_WORLD = "INSERT IGNORE INTO rsb_slime_worlds (name, world) VALUES (?, ?)";

    // the island trash of every server: when is the database's time, in milliseconds.
    // Not from NOW(), which jumps where clocks are changed twice a year.
    private static final String CREATE_TRASH =
            "CREATE TABLE IF NOT EXISTS rsb_slime_trash ("
                    + "name VARCHAR(255) PRIMARY KEY, "
                    + "deleted_at BIGINT NOT NULL, "
                    + "world LONGBLOB NOT NULL)";
    private static final String NOW = "(CAST(UNIX_TIMESTAMP() AS SIGNED) * 1000)";
    private static final String ARCHIVE = "INSERT INTO rsb_slime_trash (name, deleted_at, world) SELECT ?, " + NOW
            + ", world FROM rsb_slime_worlds WHERE name = ?";
    private static final String LIST_TRASH = "SELECT name, LENGTH(world), deleted_at FROM rsb_slime_trash";
    private static final String READ_TRASH = "SELECT world FROM rsb_slime_trash WHERE name = ?";
    private static final String PRUNE_TRASH = "DELETE FROM rsb_slime_trash WHERE deleted_at < " + NOW + " - ?";

    private final HikariDataSource dataSource;

    public RsbMysqlLoader(String host, int port, String database, String username, String password,
                          String properties, int poolSize) throws SQLException {
        HikariConfig config = new HikariConfig();
        config.setPoolName("RoyalSkyblock-Slime");
        config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
                + (properties == null || properties.isBlank() ? "" : "?" + properties));
        config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(Math.max(1, poolSize));
        this.dataSource = new HikariDataSource(config);

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(CREATE_TABLE);
            statement.executeUpdate(CREATE_TRASH);
            widen(connection, statement);
        }
    }

    // tables from older versions hold at most 16 MiB per world; a larger island could no longer be saved
    private static void widen(Connection connection, Statement statement) throws SQLException {
        try (ResultSet column = connection.getMetaData().getColumns(connection.getCatalog(), null,
                "rsb_slime_worlds", "world")) {
            if (!column.next() || !"MEDIUMBLOB".equalsIgnoreCase(column.getString("TYPE_NAME"))) {
                return;
            }
        }
        statement.executeUpdate("ALTER TABLE rsb_slime_worlds MODIFY world LONGBLOB NOT NULL");
    }

    @Override
    public byte[] readWorld(String worldName) throws UnknownWorldException, IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(SELECT_WORLD)) {
            statement.setString(1, worldName);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new UnknownWorldException(worldName);
                }
                return rs.getBytes("world");
            }
        } catch (SQLException e) {
            throw new IOException("Could not read slime world '" + worldName + "'", e);
        }
    }

    @Override
    public boolean worldExists(String worldName) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(EXISTS_WORLD)) {
            statement.setString(1, worldName);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IOException("Could not check slime world '" + worldName + "'", e);
        }
    }

    @Override
    public List<String> listWorlds() throws IOException {
        List<String> worlds = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(LIST_WORLDS);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                worlds.add(rs.getString("name"));
            }
        } catch (SQLException e) {
            throw new IOException("Could not list slime worlds", e);
        }
        return worlds;
    }

    @Override
    public void saveWorld(String worldName, byte[] serializedWorld) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(UPSERT_WORLD)) {
            statement.setString(1, worldName);
            statement.setBytes(2, serializedWorld);
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IOException("Could not save slime world '" + worldName + "'", e);
        }
    }

    /** Only if there is no world by that name yet; returns whether it was written. */
    public boolean addWorld(String worldName, byte[] serializedWorld) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(ADD_WORLD)) {
            statement.setString(1, worldName);
            statement.setBytes(2, serializedWorld);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IOException("Could not save slime world '" + worldName + "'", e);
        }
    }

    @Override
    public void archive(String worldName, String archiveName) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(ARCHIVE)) {
            statement.setString(1, archiveName);
            statement.setString(2, worldName);
            if (statement.executeUpdate() == 0) {
                throw new IOException("no stored world '" + worldName + "'");
            }
        } catch (SQLException e) {
            throw new IOException("Could not archive slime world '" + worldName + "'", e);
        }
    }

    @Override
    public List<IslandTrash.Entry> archives() throws IOException {
        List<IslandTrash.Entry> archives = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(LIST_TRASH);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                archives.add(new IslandTrash.Entry(rs.getString(1), rs.getLong(2), rs.getLong(3)));
            }
        } catch (SQLException e) {
            throw new IOException("Could not list the island trash", e);
        }
        return archives;
    }

    @Override
    public byte @Nullable [] readArchive(String archiveName) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(READ_TRASH)) {
            statement.setString(1, archiveName);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getBytes(1) : null;
            }
        } catch (SQLException e) {
            throw new IOException("Could not read '" + archiveName + "' from the island trash", e);
        }
    }

    @Override
    public int pruneArchives(long olderThanMillis) throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(PRUNE_TRASH)) {
            statement.setLong(1, olderThanMillis);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IOException("Could not prune the island trash", e);
        }
    }

    @Override
    public void deleteWorld(String worldName) throws UnknownWorldException, IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(DELETE_WORLD)) {
            statement.setString(1, worldName);
            if (statement.executeUpdate() == 0) {
                throw new UnknownWorldException(worldName);
            }
        } catch (SQLException e) {
            throw new IOException("Could not delete slime world '" + worldName + "'", e);
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
