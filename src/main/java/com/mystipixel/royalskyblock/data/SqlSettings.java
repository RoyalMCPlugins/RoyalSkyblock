package com.mystipixel.royalskyblock.data;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.Properties;

/**
 * How {@link SqlStorage} connects, read from the {@code storage} section of config.yml. A record so tests
 * can open storages without a plugin.
 *
 * @param dataSourceProps extra Hikari data source properties (the SQLite pragmas), possibly empty
 * @param serverId this server's name in leases and hand-off rows ({@code ServerId.resolve})
 */
public record SqlSettings(SqlStorage.Type type, String jdbcUrl, String driver, String username, String password,
                          int poolSize, Properties dataSourceProps, String serverId, File dataFolder) {

    public static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    public static final String SQLITE_DRIVER = "org.sqlite.JDBC";

    private static final String DEFAULT_PROPERTIES = "useSSL=false&characterEncoding=utf8&allowPublicKeyRetrieval=true";
    // what config.yml shipped with before: without the key option MySQL 8.4 refuses a login by password
    private static final String OLD_DEFAULT_PROPERTIES = "useSSL=false&characterEncoding=utf8";

    /** The connection options of {@code storage.mysql}. The old shipped line counts as the new one; the file is left alone. */
    public static String mysqlProperties(ConfigurationSection mysql) {
        String configured = mysql.getString("properties", DEFAULT_PROPERTIES).trim();
        return configured.equals(OLD_DEFAULT_PROPERTIES) ? DEFAULT_PROPERTIES : configured;
    }

    /** Whether a {@code storage.type} or {@code world.slime-data-source} names the database; mariadb is the same thing. */
    public static boolean isMysql(String configured) {
        String value = configured.trim();
        return value.equalsIgnoreCase("mysql") || value.equalsIgnoreCase("mariadb");
    }

    public static SqlSettings fromConfig(ConfigurationSection storage, String serverId, File dataFolder) {
        if (storage == null) {
            storage = new YamlConfiguration();
        }
        if (isMysql(storage.getString("type", "SQLITE"))) {
            ConfigurationSection my = storage.getConfigurationSection("mysql");
            if (my == null) {
                my = storage.createSection("mysql");
            }
            String url = "jdbc:mysql://" + my.getString("host", "localhost") + ":" + my.getInt("port", 3306)
                    + "/" + my.getString("database", "royalskyblock") + "?" + mysqlProperties(my);
            return new SqlSettings(SqlStorage.Type.MYSQL, url, MYSQL_DRIVER, my.getString("username", "root"),
                    my.getString("password", ""), Math.max(1, my.getInt("pool-size", 10)), new Properties(),
                    serverId, dataFolder);
        }
        File databaseFile = new File(dataFolder, storage.getString("sqlite-file", "islands.db"));
        return new SqlSettings(SqlStorage.Type.SQLITE, "jdbc:sqlite:" + databaseFile.getAbsolutePath(),
                SQLITE_DRIVER, null, null, SqliteSettings.POOL_SIZE, SqliteSettings.properties(), serverId, dataFolder);
    }
}
