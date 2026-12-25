package com.mystipixel.royalskyblock.world.asp.loaders;

import com.mystipixel.royalskyblock.world.IslandTrash;
import com.mystipixel.royalskyblock.world.IslandWorldService.CopyResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Copying worlds between the stores, and the trash in the database. See MySqlSqlStorageSharedTest for the variables. */
@EnabledIfEnvironmentVariable(named = "RSB_TEST_MYSQL_PORT", matches = "[0-9]+")
class MySqlWorldStoreTest {

    @TempDir
    File folder;
    private String database;
    private RsbMysqlLoader mysql;
    private RsbFileLoader files;

    @BeforeEach
    void open() throws Exception {
        database = "sdb_rsbtest_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        run("CREATE DATABASE " + database);
        mysql = new RsbMysqlLoader("127.0.0.1", Integer.parseInt(System.getenv("RSB_TEST_MYSQL_PORT")), database,
                user(), password(), "useSSL=false&allowPublicKeyRetrieval=true", 2);
        files = new RsbFileLoader(new File(folder, "slime-worlds"));
    }

    @AfterEach
    void close() throws Exception {
        mysql.close();
        run("DROP DATABASE IF EXISTS " + database);
    }

    private static String user() {
        return System.getenv().getOrDefault("RSB_TEST_MYSQL_USER", "root");
    }

    private static String password() {
        return System.getenv().getOrDefault("RSB_TEST_MYSQL_PASSWORD", "");
    }

    private static void run(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + System.getenv("RSB_TEST_MYSQL_PORT")
                + "/?useSSL=false&allowPublicKeyRetrieval=true", user(), password()); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        }
    }

    @Test
    void copiesWhatIsMissingAndLeavesTheRest() throws Exception {
        files.saveWorld("island_a", new byte[]{1});
        files.saveWorld("garden_b", new byte[]{2});
        files.saveWorld("island_c", new byte[]{3});
        files.saveWorld("island_open", new byte[]{4});
        mysql.saveWorld("garden_b", new byte[]{2});
        mysql.saveWorld("island_c", new byte[]{9});
        CopyResult result = WorldCopy.run(files, mysql, true, false, "island_open"::equals);
        assertEquals(new CopyResult(1, 1, List.of("island_c"), List.of("island_open"), List.of()), result);
        assertArrayEquals(new byte[]{1}, mysql.readWorld("island_a"));
        assertArrayEquals(new byte[]{9}, mysql.readWorld("island_c"));
        assertArrayEquals(new byte[]{1}, files.readWorld("island_a"));
    }

    @Test
    void copiesBackAndOverwritesOnlyWhenTold() throws Exception {
        mysql.saveWorld("island_a", new byte[]{5});
        mysql.saveWorld("island_new", new byte[]{6});
        files.saveWorld("island_a", new byte[]{1});
        assertEquals(new CopyResult(1, 0, List.of("island_a"), List.of(), List.of()),
                WorldCopy.run(files, mysql, false, false, name -> false));
        assertArrayEquals(new byte[]{1}, files.readWorld("island_a"));
        assertEquals(new CopyResult(1, 1, List.of(), List.of(), List.of()),
                WorldCopy.run(files, mysql, false, true, name -> false));
        assertArrayEquals(new byte[]{5}, files.readWorld("island_a"));
    }

    @Test
    void aWorldOverwrittenInTheDatabaseIsInItsTrash() throws Exception {
        files.saveWorld("island_a", new byte[]{1});
        mysql.saveWorld("island_a", new byte[]{9});
        assertEquals(1, WorldCopy.run(files, mysql, true, true, name -> false).copied());
        assertArrayEquals(new byte[]{1}, mysql.readWorld("island_a"));
        assertArrayEquals(new byte[]{9}, mysql.readArchive(mysql.archives().getFirst().fileName()));
        assertEquals(0, WorldCopy.run(files, mysql, true, true, name -> false).copied());
        assertEquals(1, mysql.archives().size());
    }

    @Test
    void oneWorldThatFailsDoesNotStopTheOthers() throws Exception {
        files.saveWorld("island_a", new byte[]{1});
        files.saveWorld("island_" + "x".repeat(200), new byte[]{2});
        run("ALTER TABLE " + database + ".rsb_slime_worlds MODIFY name VARCHAR(100)");
        CopyResult result = WorldCopy.run(files, mysql, true, false, name -> false);
        assertEquals(1, result.copied());
        assertEquals(1, result.failed().size());
        assertArrayEquals(new byte[]{1}, mysql.readWorld("island_a"));
    }

    @Test
    void theTrashKeepsWhatWasStored() throws Exception {
        mysql.saveWorld("island_a", new byte[]{1, 2, 3});
        mysql.archive("island_a", "island_a-1.slime");
        mysql.deleteWorld("island_a");
        IslandTrash.Entry entry = mysql.archives().getFirst();
        assertEquals("island_a-1.slime", entry.fileName());
        assertEquals(3, entry.size());
        assertArrayEquals(new byte[]{1, 2, 3}, mysql.readArchive("island_a-1.slime"));
        assertNull(mysql.readArchive("island_b-1.slime"));
        assertThrows(IOException.class, () -> mysql.archive("island_a", "island_a-2.slime"));
        assertEquals(0, mysql.pruneArchives(60_000));
        Thread.sleep(1_100);                           // the trash counts in seconds
        assertEquals(1, mysql.pruneArchives(1));
        assertEquals(List.of(), mysql.archives());
    }
}
