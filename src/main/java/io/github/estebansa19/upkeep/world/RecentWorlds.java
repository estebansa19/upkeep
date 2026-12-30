package io.github.estebansa19.upkeep.world;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The worlds opened last, so one outside the launcher folders has to be typed only once. */
public final class RecentWorlds {
    private static final int LONGEST = 30;

    private final Path file;

    public RecentWorlds(Path file) { this.file = file; }

    /** Worlds that are still there, the last opened first. */
    public synchronized List<Path> list() {
        List<Path> out = new ArrayList<>();
        try {
            for (String line : Files.exists(file) ? Files.readAllLines(file) : List.<String>of()) {
                Path world = Path.of(line);
                if (World.isWorld(world) && !World.isUnfinished(world)) out.add(world);
            }
        } catch (IOException | InvalidPathException e) {
            // a damaged list is started again
        }
        return out;
    }

    public synchronized void add(Path world) throws IOException {
        List<Path> worlds = list();
        worlds.remove(world);
        worlds.add(0, world);
        Files.createDirectories(file.getParent());
        Files.write(file, worlds.stream().limit(LONGEST).map(Path::toString).toList());
    }
}
