package io.github.estebansa19.upkeep.create;

import io.github.estebansa19.upkeep.game.ServerJars;
import io.github.estebansa19.upkeep.job.Job;
import io.github.estebansa19.upkeep.job.Moves;
import io.github.estebansa19.upkeep.job.Parallel;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.region.RegionWriter;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Writes the new world: everything is copied, except that in each regenerated dimension only the kept chunks are written,
 * so the game generates the rest again. The source world is only read. Until everything is written and checked, the new world is a
 * folder marked with {@link World#UNFINISHED}; only folders with that mark are ever deleted.
 */
public final class WorldCopy {
    /**
     * {@code keep}: chunks to keep per regenerated dimension. {@code sharp}: remove old-chunk marks so new land isn't blended;
     * {@code server}: first re-save the copy with this Minecraft server, so the marks don't come back (null: not needed).
     */
    public record Options(Path output, String name, Map<String, ChunkSet> keep, boolean sharp, ServerJars.Ready server) {}

    /** {@code problems} is empty when every kept chunk was read back and matches. {@code notes}: things worth knowing. */
    public record Result(Path output, long bytes, int keptChunks, int removedChunks, List<String> problems, List<String> notes) {
        public boolean verified() { return problems.isEmpty(); }
    }

    private final World world;
    private final Options options;
    private final Job job;
    private final Path target, work;
    private final List<Dimension> regenerated = new ArrayList<>();
    private final Map<String, ChunkSet> skippedAsDamaged = new HashMap<>();
    private final AtomicInteger kept = new AtomicInteger(), removed = new AtomicInteger(), marksRemoved = new AtomicInteger();
    private final AtomicLong cachesDropped = new AtomicLong();

    private WorldCopy(World world, Options options, Job job) {
        this.world = world;
        this.options = options;
        this.job = job;
        this.target = options.output().toAbsolutePath().normalize();
        this.work = target.resolveSibling(target.getFileName() + " (unfinished)");
        for (Dimension d : world.dimensions)
            if (options.keep().containsKey(d.key())) {
                regenerated.add(d);
                skippedAsDamaged.put(d.key(), new ChunkSet());
            }
    }

    /** "World (regenerated)", or "World (regenerated 2)" and so on when {@code parent} already has that. */
    public static String freeName(Path parent, String worldName) {
        String base = worldName.replaceAll(" \\(regenerated( \\d+)?\\)$", ""), name = base + " (regenerated)";
        for (int i = 2; Files.exists(parent.resolve(folderName(name))); i++) name = base + " (regenerated " + i + ")";
        return name;
    }

    /** A world's name as a folder name: without the characters Windows doesn't allow. */
    public static String folderName(String worldName) {
        String safe = worldName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("[. ]+$", "").trim();
        return safe.isEmpty() ? "World" : safe;
    }

    /** Writes the world. When it fails or is cancelled, nothing is left behind. */
    public static Result run(World world, Options options, Job job) throws IOException {
        WorldCopy copy = new WorldCopy(world, options, job);
        copy.checkOutput();
        try {
            Result result = copy.write();
            copy.moveInPlace();
            return result;
        } catch (IOException | RuntimeException e) {
            copy.deleteUnfinished(e);
            throw e;
        }
    }

    private void checkOutput() throws IOException {
        if (world.isLocked()) throw new IOException("This world is open in Minecraft. Close the game first.");
        if (target.startsWith(world.dir) || world.dir.startsWith(target)) throw new IOException("The new world can't be inside the original world's folder.");
        if (Files.exists(target)) {
            try (var children = Files.list(target)) {
                if (children.findAny().isPresent()) throw new IOException("There is already something in " + target);
            }
        }
        if (Files.exists(work)) {
            if (!Files.exists(work.resolve(World.UNFINISHED))) throw new IOException("There is already something in " + work);
            deleteTree(work); // left by a copy that was interrupted
        }
        Files.createDirectories(work);
        Files.writeString(work.resolve(World.UNFINISHED), "Upkeep is writing this world. If Upkeep isn't running, this folder can be deleted.\n");
    }

    private Result write() throws IOException {
        List<Path[]> plainFiles = new ArrayList<>();
        long plainBytes = listPlainFiles(plainFiles);
        List<RegionTask> tasks = listRegionFiles();
        checkSpace(plainBytes, tasks);

        job.startPhase("Copying world files", plainFiles.size());
        Parallel.forEach(plainFiles, f -> {
            Files.copy(f[0], f[1], StandardCopyOption.COPY_ATTRIBUTES);
            job.step();
        });
        job.startPhase("Writing the chunks you keep", tasks.size());
        Parallel.forEach(tasks, t -> { writeRegion(t); job.step(); });
        rename();
        job.startPhase("Checking every chunk", tasks.size());
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        Parallel.forEach(tasks, t -> { verifyRegion(t, problems); job.step(); });

        if (options.server() != null && problems.isEmpty())
            marksRemoved.set(new SharpBorders(work, options.keep(), skippedAsDamaged, options.server(), job).run(problems));
        return new Result(target, sizeOf(work), kept.get(), removed.get(), List.copyOf(problems), notes());
    }

    // ------------------------------------------------------------------ files that are copied as they are

    /** Collects {from, to} for everything but regenerated chunks and stale caches, creating the folders; returns the bytes. */
    private long listPlainFiles(List<Path[]> out) throws IOException {
        List<Path> chunkFolders = new ArrayList<>();
        for (Dimension d : regenerated) for (String kind : Dimension.KINDS) chunkFolders.add(d.folder(kind).toAbsolutePath().normalize());
        long[] bytes = { 0 };
        Files.walkFileTree(world.dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                if (chunkFolders.contains(dir.toAbsolutePath().normalize())) return FileVisitResult.SKIP_SUBTREE;
                if (isVoxyCache(dir)) { cachesDropped.addAndGet(sizeOf(dir)); return FileVisitResult.SKIP_SUBTREE; }
                Files.createDirectories(inCopy(dir));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (file.getFileName().toString().equals("session.lock")) return FileVisitResult.CONTINUE;
                if (isDistantHorizonsCache(file)) { cachesDropped.addAndGet(a.size()); return FileVisitResult.CONTINUE; }
                out.add(new Path[] { file, inCopy(file) });
                bytes[0] += a.size();
                return FileVisitResult.CONTINUE;
            }
        });
        return bytes[0];
    }

    private Path inCopy(Path p) { return work.resolve(world.dir.relativize(p).toString()); }

    // Mods that draw far-away land keep their own copy of the terrain in the world folder. It would show the old land, so it
    // stays behind, and the mods build it again.

    private boolean isVoxyCache(Path dir) { return dir.equals(world.dir.resolve("voxy")); }

    private boolean isDistantHorizonsCache(Path file) {
        if (!file.getFileName().toString().startsWith("DistantHorizons.sqlite")) return false;
        for (Dimension d : regenerated) if (file.getParent().equals(d.dir.resolve("data"))) return true;
        return file.getParent().equals(world.dir.resolve("data")) && options.keep().containsKey("overworld");
    }

    private void rename() throws IOException {
        if (options.name() == null || options.name().isBlank()) return;
        Path levelDat = work.resolve("level.dat");
        Map<String, Object> root = Nbt.readFile(levelDat), data = Nbt.compound(root, "Data");
        (data == null ? root : data).put("LevelName", options.name().trim());
        Nbt.writeFileGzip(levelDat, root);
    }

    // ------------------------------------------------------------------ chunks

    private record RegionTask(Dimension dimension, String kind, Path source, Path copy) {
        boolean terrain() { return kind.equals("region"); }
    }

    private List<RegionTask> listRegionFiles() throws IOException {
        List<RegionTask> out = new ArrayList<>();
        for (Dimension d : regenerated)
            for (String kind : Dimension.KINDS) {
                if (!Files.isDirectory(d.folder(kind))) continue;
                Files.createDirectories(inCopy(d.folder(kind)));
                for (Path file : RegionFile.list(d.folder(kind))) out.add(new RegionTask(d, kind, file, inCopy(file)));
            }
        return out;
    }

    private void writeRegion(RegionTask t) throws IOException {
        ChunkSet keep = options.keep().get(t.dimension().key());
        List<RegionWriter.Entry> entries = new ArrayList<>();
        try (RegionFile region = RegionFile.open(t.source())) {
            for (int i = 0; i < 1024; i++) {
                if (!region.has(i)) continue;
                int cx = region.cx(i), cz = region.cz(i);
                if (!keep.contains(cx, cz)) {
                    if (t.terrain()) removed.incrementAndGet();
                    continue;
                }
                RawChunk raw;
                try {
                    raw = region.raw(i);
                } catch (IOException damaged) { // the game can't read it either and generates it again
                    if (t.terrain()) synchronized (skippedAsDamaged) { skippedAsDamaged.get(t.dimension().key()).add(cx, cz); }
                    continue;
                }
                if (t.terrain()) {
                    kept.incrementAndGet();
                    if (options.sharp() && options.server() == null) raw = withoutMark(raw);
                }
                entries.add(new RegionWriter.Entry(i, raw, region.timestamp(i)));
            }
            if (!entries.isEmpty()) RegionWriter.write(t.copy(), region.rx(), region.rz(), entries);
        }
    }

    private RawChunk withoutMark(RawChunk raw) {
        try {
            Map<String, Object> chunk = Nbt.read(RegionFile.decompress(raw));
            if (chunk.remove(SharpBorders.OLD_CHUNK_MARK) == null) return raw;
            marksRemoved.incrementAndGet();
            return RegionFile.compress(chunk);
        } catch (IOException damaged) {
            return raw; // copied as it is; the game decides what to do with it
        }
    }

    /** Reads the written region back: kept chunks are there and identical (but for old-chunk marks), nothing else is. */
    private void verifyRegion(RegionTask t, List<String> problems) throws IOException {
        ChunkSet keep = options.keep().get(t.dimension().key());
        try (RegionFile source = RegionFile.open(t.source()); RegionFile copy = Files.exists(t.copy()) ? RegionFile.open(t.copy()) : null) {
            for (int i = 0; i < 1024; i++) {
                boolean there = copy != null && copy.has(i);
                String chunk = t.dimension().label() + " " + t.kind() + " chunk " + source.cx(i) + ", " + source.cz(i);
                if (!source.has(i) || !keep.contains(source.cx(i), source.cz(i))) {
                    if (there) problems.add(chunk + " should be gone");
                    continue;
                }
                RawChunk original;
                try { original = source.raw(i); } catch (IOException damaged) { continue; }
                if (!there) problems.add(chunk + " is missing");
                else if (!sameChunk(original, copy.raw(i))) problems.add(chunk + " differs from the original");
            }
        }
    }

    private static boolean sameChunk(RawChunk a, RawChunk b) throws IOException {
        if (a.compression() == b.compression() && Arrays.equals(a.data(), b.data())) return true;
        Map<String, Object> original = Nbt.read(RegionFile.decompress(a));
        original.remove(SharpBorders.OLD_CHUNK_MARK);
        return Arrays.equals(Nbt.write(original), RegionFile.decompress(b));
    }

    // ------------------------------------------------------------------ before and after

    private void checkSpace(long plainBytes, List<RegionTask> tasks) throws IOException {
        long needed = plainBytes;
        for (RegionTask t : tasks) {
            ChunkSet keep = options.keep().get(t.dimension().key());
            try (RegionFile region = RegionFile.open(t.source())) {
                for (int i = 0; i < 1024; i++) if (region.has(i) && keep.contains(region.cx(i), region.cz(i))) needed += region.kilobytes(i) * 1024L;
            }
        }
        FileStore store = Files.getFileStore(work);
        long free = store.getUsableSpace(), spare = 200L << 20;
        if (free < needed + spare) throw new IOException("Not enough disk space: the new world needs " + megabytes(needed) + " and " + megabytes(free) + " is free.");
    }

    private List<String> notes() {
        List<String> notes = new ArrayList<>();
        int damaged = skippedAsDamaged.values().stream().mapToInt(ChunkSet::size).sum();
        if (damaged > 0) notes.add(damaged + (damaged == 1 ? " kept chunk was" : " kept chunks were") + " damaged beyond reading. Minecraft generates that land again.");
        if (options.server() != null) notes.add("Kept chunks were re-saved by Minecraft " + options.server().version() + " so the borders stay sharp.");
        else if (marksRemoved.get() > 0) notes.add("Borders are sharp: old-chunk marks were removed from " + marksRemoved.get() + " kept chunks.");
        if (cachesDropped.get() > 0) notes.add(megabytes(cachesDropped.get()) + " of Distant Horizons or Voxy cache was left out: it still showed the old land. The mod builds it again.");
        return notes;
    }

    private void moveInPlace() throws IOException {
        Files.delete(work.resolve(World.UNFINISHED));
        Files.deleteIfExists(target); // an empty folder somebody picked
        for (int attempt = 1; ; attempt++) {
            try {
                Moves.move(work, target);
                return;
            } catch (IOException e) { // a virus scanner may still hold a file it just checked
                if (attempt == 20) throw new IOException("The new world is ready, but it could not be renamed. It is in " + work, e);
                try { Thread.sleep(250); } catch (InterruptedException i) { Thread.currentThread().interrupt(); throw new IOException("interrupted", i); }
            }
        }
    }

    private void deleteUnfinished(Exception because) {
        try {
            if (Files.exists(work.resolve(World.UNFINISHED))) deleteTree(work);
        } catch (IOException e) {
            because.addSuppressed(e);
        }
    }

    private static void deleteTree(Path folder) throws IOException {
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                file.toFile().setWritable(true); // copies of read-only files can't be deleted on Windows otherwise
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) throw e;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static long sizeOf(Path folder) throws IOException {
        long[] sum = { 0 };
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                sum[0] += a.size();
                return FileVisitResult.CONTINUE;
            }
        });
        return sum[0];
    }

    private static String megabytes(long bytes) {
        long mb = Math.max(1, bytes >> 20);
        return mb >= 1024 ? String.format(Locale.ENGLISH, "%.1f GB", mb / 1024.0) : mb + " MB";
    }
}
