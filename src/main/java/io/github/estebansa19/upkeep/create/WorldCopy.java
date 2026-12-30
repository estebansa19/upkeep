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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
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
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            copy.deleteUnfinished(e);
            throw e;
        }
    }

    private void checkNotOpen() throws IOException {
        if (world.isLocked()) throw new IOException("This world is open in Minecraft. Close the game first.");
    }

    private void checkOutput() throws IOException {
        checkNotOpen();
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
        checkSpace(plainBytes + tasks.stream().mapToLong(RegionTask::bytes).sum());

        job.startPhase("Copying world files", plainFiles.size());
        Parallel.forEach(plainFiles, f -> {
            Files.copy(f[0], f[1], StandardCopyOption.COPY_ATTRIBUTES);
            job.step();
        });
        rename();
        job.startPhase("Writing and checking the chunks you keep", tasks.size());
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        ThreadLocal<Memory> memory = ThreadLocal.withInitial(Memory::new);
        Parallel.forEach(tasks, t -> {
            if (options.sharp() && options.server() == null && t.terrain()) writeWithoutMarks(t);
            else if (copyRegion(t, memory.get())) { job.step(); return; }
            verifyRegion(t, problems);
            job.step();
        });
        checkNotOpen(); // the game may have saved while this was reading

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

    /** A region file with chunks to keep: which ones, and the space they take. */
    private record RegionTask(Dimension dimension, String kind, Path source, Path copy, BitSet chunks, long bytes) {
        boolean terrain() { return kind.equals("region"); }
    }

    /** What one thread uses for one region after the other. */
    private static final class Memory {
        ByteBuffer original;
        final ByteBuffer copy = ByteBuffer.allocateDirect(1 << 18);
    }

    /** The region files with something to keep. The others aren't needed again. */
    private List<RegionTask> listRegionFiles() throws IOException {
        record Source(Dimension dimension, String kind, Path file) {}
        List<Source> sources = new ArrayList<>();
        for (Dimension d : regenerated)
            for (String kind : Dimension.KINDS) {
                if (!Files.isDirectory(d.folder(kind))) continue;
                Files.createDirectories(inCopy(d.folder(kind)));
                for (Path file : RegionFile.list(d.folder(kind))) sources.add(new Source(d, kind, file));
            }
        List<RegionTask> out = Collections.synchronizedList(new ArrayList<>());
        Parallel.forEach(sources, s -> {
            ChunkSet keep = options.keep().get(s.dimension().key());
            BitSet chunks = new BitSet(1024);
            long bytes = 0;
            int others = 0;
            try (RegionFile region = RegionFile.open(s.file())) {
                for (int i = 0; i < 1024; i++) {
                    if (!region.has(i)) continue;
                    if (!keep.contains(region.cx(i), region.cz(i))) { others++; continue; }
                    chunks.set(i);
                    bytes += region.kilobytes(i) * 1024L;
                }
            }
            if (s.kind().equals("region")) removed.addAndGet(others);
            if (!chunks.isEmpty()) out.add(new RegionTask(s.dimension(), s.kind(), s.file(), inCopy(s.file()), chunks, bytes));
        });
        return out;
    }

    /**
     * Copies the chunks as they are stored. Then collects them from the original once more, and compares that with every byte that is
     * in the copy now. Returns false when that has to be looked at chunk by chunk.
     */
    private boolean copyRegion(RegionTask t, Memory memory) throws IOException {
        BitSet written;
        try (RegionFile source = RegionFile.open(t.source())) {
            RegionFile.Packed packed = source.pack(t.chunks(), memory.original);
            memory.original = packed.file();
            written = packed.chunks();
            BitSet damaged = (BitSet) t.chunks().clone(); // the game can't read these either and generates them again
            damaged.andNot(written);
            if (t.terrain()) {
                kept.addAndGet(written.cardinality());
                synchronized (skippedAsDamaged) { damaged.stream().forEach(i -> skippedAsDamaged.get(t.dimension().key()).add(source.cx(i), source.cz(i))); }
            }
            if (written.isEmpty()) return true;
            if (packed.external())
                for (int i : written.stream().toArray())
                    if (source.isExternal(i)) Files.copy(source.externalFile(i), t.copy().resolveSibling(source.externalFile(i).getFileName()));
            try (FileChannel out = FileChannel.open(t.copy(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) { while (packed.file().hasRemaining()) out.write(packed.file()); }
            if (packed.external()) return false;
        }
        try (RegionFile source = RegionFile.open(t.source()); FileChannel in = FileChannel.open(t.copy())) {
            ByteBuffer original = source.pack(t.chunks(), memory.original).file();
            memory.original = original;
            if (in.size() != original.remaining()) return false;
            for (int at = 0, n; at < original.limit(); at += n) {
                n = in.read(memory.copy.clear());
                if (n <= 0 || !memory.copy.flip().equals(original.slice(at, Math.min(n, original.limit() - at)))) return false;
            }
            return true;
        }
    }

    private void writeWithoutMarks(RegionTask t) throws IOException {
        List<RegionWriter.Entry> entries = new ArrayList<>();
        try (RegionFile region = RegionFile.open(t.source())) {
            for (int i : t.chunks().stream().toArray()) {
                try {
                    entries.add(new RegionWriter.Entry(i, withoutMark(region.raw(i)), region.timestamp(i)));
                    kept.incrementAndGet();
                } catch (IOException damaged) { // the game can't read it either and generates it again
                    synchronized (skippedAsDamaged) { skippedAsDamaged.get(t.dimension().key()).add(region.cx(i), region.cz(i)); }
                }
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
        try (RegionFile source = RegionFile.open(t.source()); RegionFile copy = Files.exists(t.copy()) ? RegionFile.open(t.copy()) : null) {
            for (int i = 0; i < 1024; i++) {
                boolean there = copy != null && copy.has(i);
                String chunk = t.dimension().label() + " " + t.kind() + " chunk " + source.cx(i) + ", " + source.cz(i);
                if (!t.chunks().get(i)) {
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

    private void checkSpace(long needed) throws IOException {
        FileStore store = Files.getFileStore(work);
        long free = store.getUsableSpace(), spare = 200L << 20;
        if (free < needed + spare) throw new IOException("Not enough disk space: the new world needs " + megabytes(needed) + " and " + megabytes(free) + " is free.");
    }

    private List<String> notes() {
        List<String> notes = new ArrayList<>();
        int damaged = skippedAsDamaged.values().stream().mapToInt(ChunkSet::size).sum();
        if (damaged > 0) notes.add(damaged + (damaged == 1 ? " kept chunk was" : " kept chunks were") + " damaged beyond reading. Minecraft generates that land again.");
        if (options.server() != null) notes.add("Kept chunks were re-saved by Minecraft " + options.server().version() + " so the borders stay exact.");
        else if (marksRemoved.get() > 0) notes.add("Borders are exact: old-chunk marks were removed from " + marksRemoved.get() + " kept chunks.");
        if (cachesDropped.get() > 0) notes.add(megabytes(cachesDropped.get()) + " of Distant Horizons or Voxy cache was left out: it still showed the old land. The mod builds it again.");
        return notes;
    }

    private void moveInPlace() throws IOException {
        Files.delete(work.resolve(World.UNFINISHED));
        Files.deleteIfExists(target); // an empty folder somebody picked
        try {
            Moves.move(work, target);
        } catch (IOException e) {
            throw new IOException("The new world is ready, but it could not be renamed. It is in " + work, e);
        }
    }

    private void deleteUnfinished(Throwable because) {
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
