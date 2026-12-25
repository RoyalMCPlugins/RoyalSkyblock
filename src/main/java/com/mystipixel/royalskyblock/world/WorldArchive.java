package com.mystipixel.royalskyblock.world;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;

/** Copies of deleted worlds next to the worlds themselves, for a store that several servers share. Blocking. */
public interface WorldArchive {

    /** Keeps what is stored of {@code worldName} now, as {@code archiveName}. */
    void archive(String worldName, String archiveName) throws IOException;

    /** In no particular order. */
    List<IslandTrash.Entry> archives() throws IOException;

    /** Null if there is no such copy. */
    byte @Nullable [] readArchive(String archiveName) throws IOException;

    /** Removes copies made longer ago than this; returns how many. */
    int pruneArchives(long olderThanMillis) throws IOException;
}
