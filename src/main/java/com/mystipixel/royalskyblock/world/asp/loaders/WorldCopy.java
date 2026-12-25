package com.mystipixel.royalskyblock.world.asp.loaders;

import com.infernalsuite.asp.api.exceptions.UnknownWorldException;
import com.infernalsuite.asp.api.loaders.SlimeLoader;
import com.mystipixel.royalskyblock.world.IslandWorldService.CopyResult;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/** Copies worlds between the files and the database, for a server that changes {@code world.slime-data-source}. */
public final class WorldCopy {

    // after this many it is the store that has the problem, not the worlds
    private static final int MAX_FAILED = 20;

    private WorldCopy() {
    }

    /** @param loaded whether a world is open on this server, so what is stored of it is out of date */
    public static CopyResult run(RsbFileLoader files, RsbMysqlLoader mysql, boolean toMysql, boolean overwrite,
                                 Predicate<String> loaded) throws IOException {
        SlimeLoader from = toMysql ? files : mysql;
        SlimeLoader to = toMysql ? mysql : files;
        int copied = 0;
        int same = 0;
        List<String> different = new ArrayList<>();
        List<String> open = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String name : from.listWorlds()) {
            if (loaded.test(name)) {
                open.add(name);
                continue;
            }
            try {
                byte[] world = from.readWorld(name);
                if (put(world, name, toMysql ? null : files, mysql, overwrite)) {
                    copied++;
                } else if (Arrays.equals(world, read(to, name))) {
                    same++;
                } else {
                    different.add(name);
                }
            } catch (UnknownWorldException deletedMeanwhile) {
                // nothing to copy any more
            } catch (IOException e) {
                // one that is too large for the database, say, doesn't keep the others back
                Throwable why = e.getCause() == null ? e : e.getCause();
                failed.add(name + " (" + why.getMessage() + ")");
                if (failed.size() == MAX_FAILED) {
                    throw new IOException(MAX_FAILED + " worlds could not be copied, the last one: " + failed.getLast(), e);
                }
            }
        }
        return new CopyResult(copied, same, different, open, failed);
    }

    // Returns whether it was written. Goes into the files if there are any given, otherwise into the database.
    private static boolean put(byte[] world, String name, @Nullable RsbFileLoader files, RsbMysqlLoader mysql,
                               boolean overwrite) throws IOException {
        SlimeLoader to = files != null ? files : mysql;
        if (to.worldExists(name)) {
            if (!overwrite || Arrays.equals(world, read(to, name))) {
                return false;
            }
            if (files == null) {
                mysql.archive(name, name + "-" + System.currentTimeMillis() + ".slime");
            }
            to.saveWorld(name, world);
        } else if (files != null) {
            files.saveWorld(name, world);
        } else if (!mysql.addWorld(name, world)) {
            return false;                              // another server was faster
        }
        if (!Arrays.equals(world, read(to, name))) {
            throw new IOException("the copy is not the same as the original");
        }
        return true;
    }

    private static byte[] read(SlimeLoader loader, String name) throws IOException {
        try {
            return loader.readWorld(name);
        } catch (UnknownWorldException gone) {
            return new byte[0];
        }
    }
}
