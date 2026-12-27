package com.mystipixel.royalskyblock.data;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlPropertiesTest {

    private static String url(String properties) {
        YamlConfiguration storage = new YamlConfiguration();
        storage.set("type", "mysql");
        storage.set("mysql.properties", properties);
        return SqlSettings.fromConfig(storage, "test", new File(".")).jdbcUrl();
    }

    @Test
    void theShippedLineLogsInOnMySql84() throws Exception {
        try (var in = new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            String shipped = YamlConfiguration.loadConfiguration(in).getString("storage.mysql.properties");
            assertTrue(shipped.contains("allowPublicKeyRetrieval=true"), shipped);
            assertTrue(url(shipped).endsWith("?" + shipped));
            assertEquals(url(shipped), url("useSSL=false&characterEncoding=utf8"), "the line older versions shipped");
            assertEquals(url(shipped), url(null), "no line at all");
        }
    }

    @Test
    void mariadbIsTheSameAsMysql() {
        for (String type : new String[]{"mysql", "MariaDB", " mariadb "}) {
            YamlConfiguration storage = new YamlConfiguration();
            storage.set("type", type);
            assertEquals(SqlStorage.Type.MYSQL, SqlSettings.fromConfig(storage, "test", new File(".")).type(), type);
        }
        assertEquals(SqlStorage.Type.SQLITE,
                SqlSettings.fromConfig(new YamlConfiguration(), "test", new File(".")).type());
    }

    @Test
    void aLineSomeoneChangedStaysAsItIs() {
        assertTrue(url("useSSL=true").endsWith("?useSSL=true"));
        assertTrue(url("").endsWith("?"));
    }
}
