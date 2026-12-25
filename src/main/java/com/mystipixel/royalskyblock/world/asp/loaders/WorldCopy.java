package com.mystipixel.royalskyblock.world.asp.loaders;

import com.infernalsuite.asp.api.exceptions.UnknownWorldException;
import com.infernalsuite.asp.api.loaders.SlimeLoader;
import com.mystipixel.royalskyblock.world.IslandWorldService.CopyResult;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/** Copies worlds between the files and the database, for a server that changes {@code world.slime-data-source}. */
public final class WorldCopy {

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
        for (String name : from.listWorlds()) {
            if (loaded.test(name)) {
                open.add(name);
                continue;
            }
            byte[] world;
            try {
                world = from.readWorld(name);
            } catch (UnknownWorldException deletedMeanwhile) {
                continue;
            }
            boolean written;
            if (overwrite) {
                written = !to.worldExists(name) || !Arrays.equals(world, read(to, name));
                if (written) {
                    to.saveWorld(name, world);
                }
            } else {
                written = toMysql ? mysql.addWorld(name, world) : !files.worldExists(name);
                if (written && !toMysql) {
                    files.saveWorld(name, world);
                }
            }
            if (written && !Arrays.equals(world, read(to, name))) {
                throw new IOException("the copy of '" + name + "' is not the same as the original");
            }
            if (written) {
                copied++;
            } else if (Arrays.equals(world, read(to, name))) {
                same++;
            } else {
                different.add(name);
            }
        }
        return new CopyResult(copied, same, different, open);
    }

    private static byte[] read(SlimeLoader loader, String name) throws IOException {
        try {
            return loader.readWorld(name);
        } catch (UnknownWorldException gone) {
            return new byte[0];
        }
    }
}
