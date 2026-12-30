package io.github.estebansa19.upkeep.create;

import io.github.estebansa19.upkeep.game.ServerJars;
import io.github.estebansa19.upkeep.game.ServerUpgrade;
import io.github.estebansa19.upkeep.job.Job;
import io.github.estebansa19.upkeep.job.Parallel;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.region.RegionWriter;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.LevelSettings;
import io.github.estebansa19.upkeep.world.World;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keeps new land from being blended into kept chunks that are older than the version the world is played in: that version's own
 * server re-saves them once (so it never marks them old again), then the marks are removed.
 */
final class SharpBorders {
    static final String OLD_CHUNK_MARK = "blending_data";

    private final Path folder;
    private final Map<String, ChunkSet> keep, damaged;
    private final ServerJars.Ready server;
    private final Job job;

    /** {@code damaged}: kept chunks that could not be copied, so they are not expected. */
    SharpBorders(Path folder, Map<String, ChunkSet> keep, Map<String, ChunkSet> damaged, ServerJars.Ready server, Job job) {
        this.folder = folder;
        this.keep = keep;
        this.damaged = damaged;
        this.server = server;
        this.job = job;
    }

    /** Returns how many marks were removed, and adds what went wrong to {@code problems}. */
    int run(List<String> problems) throws IOException {
        LevelSettings settings = LevelSettings.read(folder);
        job.startPhase("Re-saving the chunks you keep with Minecraft " + server.version(), 0);
        try {
            ServerUpgrade.run(server, folder, settings.asServerProperties(), job);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        settings.restore(folder); // a server drops the data packs of mods it doesn't have
        for (String left : List.of("level.dat_old", "session.lock")) Files.deleteIfExists(folder.resolve(left)); // the old one still has the server's settings
        return finish(folder, keep, damaged, server.dataVersion(), job, problems);
    }

    /**
     * After the server ran: removes the marks, drops chunks the server generated around the spawn (older versions do that), and
     * checks that every kept chunk is there and was saved at {@code dataVersion} or newer.
     */
    static int finish(Path folder, Map<String, ChunkSet> keep, Map<String, ChunkSet> damaged, int dataVersion, Job job, List<String> problems) throws IOException {
        World world = World.open(folder); // a server also moves the files of older worlds to the new layout
        record Task(Dimension dimension, String kind, Path file, ChunkSet keep, ChunkSet found) {}
        List<Task> tasks = new ArrayList<>();
        AtomicInteger marks = new AtomicInteger();
        for (String key : keep.keySet()) {
            Dimension d = world.dimension(key);
            if (d == null) { problems.add(key + " is missing after the upgrade"); continue; }
            ChunkSet found = new ChunkSet();
            for (String kind : Dimension.KINDS)
                for (Path file : RegionFile.list(d.folder(kind))) tasks.add(new Task(d, kind, file, keep.get(key), found));
        }
        job.startPhase("Making the borders sharp", tasks.size());
        Parallel.forEach(tasks, t -> {
            boolean terrain = t.kind().equals("region"), changed = false;
            List<RegionWriter.Entry> entries = new ArrayList<>();
            int rx, rz;
            try (RegionFile region = RegionFile.open(t.file())) {
                rx = region.rx();
                rz = region.rz();
                for (int i = 0; i < 1024; i++) {
                    if (!region.has(i)) continue;
                    if (!t.keep().contains(region.cx(i), region.cz(i))) { changed = true; continue; }
                    RawChunk raw = region.raw(i);
                    if (terrain) {
                        synchronized (t.found()) { t.found().add(region.cx(i), region.cz(i)); }
                        Map<String, Object> chunk = Nbt.read(RegionFile.decompress(raw));
                        if (Nbt.number(chunk, "DataVersion", 0) < dataVersion)
                            addProblem(problems, t.dimension().label() + " chunk " + region.cx(i) + ", " + region.cz(i) + " was not re-saved by the server");
                        if (chunk.remove(OLD_CHUNK_MARK) != null) {
                            raw = RegionFile.compress(chunk);
                            marks.incrementAndGet();
                            changed = true;
                        }
                    }
                    entries.add(new RegionWriter.Entry(i, raw, region.timestamp(i)));
                }
            }
            if (changed) RegionWriter.replace(t.file(), rx, rz, entries);
            job.step();
        });
        for (Task t : tasks) {
            if (!t.kind().equals("region")) continue;
            ChunkSet missing = t.keep().copy().removeAll(t.found()).removeAll(damaged.getOrDefault(t.dimension().key(), new ChunkSet()));
            if (!missing.isEmpty()) addProblem(problems, t.dimension().label() + ": " + missing.size() + " kept chunks are missing after the upgrade");
            t.found().addAll(missing); // said once per dimension
        }
        return marks.get();
    }

    private static void addProblem(List<String> problems, String problem) { synchronized (problems) { problems.add(problem); } }
}
