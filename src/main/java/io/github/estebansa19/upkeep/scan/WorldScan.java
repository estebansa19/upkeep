package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.job.Moves;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.render.Png;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Reads a world region by region, in parallel, and keeps map tiles and facts in a cache on disk. */
public final class WorldScan implements Closeable {
    public static final int[] TILE_SIZES = { RegionScanner.TILE, 128, 32 };

    /** {@code round} changes when a dimension is read again: what was fetched before is outdated then. */
    public record Progress(int round, int done, int total, boolean ready) {}

    /** One pass over a dimension. {@code facts} completes when its last region is read. */
    private static final class Pass {
        final List<RegionData> finished = Collections.synchronizedList(new ArrayList<>());
        final CompletableFuture<DimensionFacts> facts = new CompletableFuture<>();
        final StructureIndex structures;
        final int round;
        volatile int total;

        Pass(Dimension d, int round) {
            this.structures = new StructureIndex(d);
            this.round = round;
        }
    }

    public final World world;
    private final Path cacheDir;
    private final BlockColors colors;
    private final ExecutorService pool;
    private final Map<String, RegionData> memory = new ConcurrentHashMap<>();
    private final Map<String, Pass> passes = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<RegionData>> beingRead = new ConcurrentHashMap<>();
    private final AtomicInteger rounds = new AtomicInteger();

    public WorldScan(World world, Path cacheDir, BlockColors colors) {
        this.world = world;
        this.cacheDir = cacheDir;
        this.colors = colors;
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 1), task -> {
            Thread t = new Thread(task, "scan-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Starts reading every dimension. */
    public void start() { for (Dimension d : world.dimensions) pass(d); }

    /** Reads everything again if files changed since the last pass (unchanged regions come from memory). True when it did. */
    public synchronized boolean refresh() throws IOException {
        boolean changed = false;
        for (Dimension d : world.dimensions) {
            Pass pass = passes.get(d.key());
            if (pass == null || !pass.facts.isDone()) continue;
            if (isCurrent(d)) continue;
            passes.remove(d.key());
            pass(d);
            changed = true;
        }
        return changed;
    }

    private boolean isCurrent(Dimension d) throws IOException {
        List<int[]> now = d.regions();
        if (now.size() != passes.get(d.key()).total) return false;
        for (int[] r : now) {
            RegionData known = memory.get(memoryKey(d, r[0], r[1]));
            if (known == null || known.stamp != stamp(d, r[0], r[1])) return false;
        }
        return true;
    }

    private Pass pass(Dimension d) {
        Pass fresh = new Pass(d, rounds.incrementAndGet()), running = passes.putIfAbsent(d.key(), fresh);
        if (running != null) return running;
        List<int[]> regions;
        try {
            regions = d.regions();
        } catch (IOException e) {
            fresh.facts.completeExceptionally(e);
            return fresh;
        }
        regions.sort(Comparator.comparingLong(r -> (long) r[0] * r[0] + (long) r[1] * r[1])); // the middle of the world first
        fresh.total = regions.size();
        AtomicInteger left = new AtomicInteger(regions.size());
        Runnable complete = () -> {
            try {
                fresh.facts.complete(new DimensionFacts(d, List.copyOf(fresh.finished), world.landmarks()));
            } catch (RuntimeException e) {
                fresh.facts.completeExceptionally(e);
            }
        };
        if (regions.isEmpty()) complete.run();
        for (int[] r : regions)
            pool.submit(() -> {
                try {
                    fresh.finished.add(region(d, r[0], r[1]));
                } catch (IOException | RuntimeException e) {
                    fresh.finished.add(unreadable(d, r[0], r[1]));
                }
                if (left.decrementAndGet() == 0) complete.run();
            });
        return fresh;
    }

    /** A region file that can't be opened at all: every chunk it may hold counts as damaged. */
    private static RegionData unreadable(Dimension d, int rx, int rz) {
        RegionData data = new RegionData(rx, rz);
        java.util.Arrays.fill(data.state, RegionData.DAMAGED);
        return data;
    }

    public Progress progress(Dimension d) {
        Pass pass = pass(d);
        return new Progress(pass.round, pass.finished.size(), pass.total, pass.facts.isDone());
    }

    /** The regions read so far, in the order they finished, skipping the first {@code from}. */
    public List<RegionData> finishedSince(Dimension d, int from) {
        List<RegionData> finished = pass(d).finished;
        synchronized (finished) { return List.copyOf(finished.subList(Math.min(from, finished.size()), finished.size())); }
    }

    /** Everything about a dimension. Waits until all of it has been read. */
    public DimensionFacts facts(Dimension d) throws IOException {
        try {
            return pass(d).facts.join();
        } catch (CompletionException e) {
            throw new IOException("Could not read " + d.label() + ": " + e.getCause().getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ one region

    /** Facts for one region, from memory, the disk cache, or a fresh scan. */
    private RegionData region(Dimension d, int rx, int rz) throws IOException {
        String key = memoryKey(d, rx, rz);
        long stamp = stamp(d, rx, rz);
        RegionData known = memory.get(key);
        if (known != null && known.stamp == stamp) return known;
        CompletableFuture<RegionData> mine = new CompletableFuture<>(), other = beingRead.putIfAbsent(key, mine);
        if (other != null) {
            try { return other.join(); } catch (CompletionException e) { throw new IOException(e.getCause()); }
        }
        try {
            RegionData data = loadCached(d, rx, rz, stamp);
            if (data == null) data = scanAndCache(d, rx, rz, stamp);
            memory.put(key, data);
            mine.complete(data);
            return data;
        } catch (IOException | RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            beingRead.remove(key);
        }
    }

    /** The region's map as a PNG file: level 0 is 512 px, 1 is 128 px, 2 is 32 px. */
    public Path tile(Dimension d, int rx, int rz, int level) throws IOException {
        region(d, rx, rz);
        return tilePath(d, rx, rz, level);
    }

    private static String memoryKey(Dimension d, int rx, int rz) { return d.key() + "/" + rx + "/" + rz; }

    private Path cached(Dimension d, int rx, int rz, String suffix) { return cacheDir.resolve(d.key()).resolve("r." + rx + "." + rz + suffix); }

    private Path tilePath(Dimension d, int rx, int rz, int level) { return cached(d, rx, rz, "." + level + ".png"); }

    /** Changes whenever the region's files, the map colors or the cache format do. */
    private long stamp(Dimension d, int rx, int rz) throws IOException {
        long h = RegionData.FORMAT * 31L + colors.source.hashCode();
        for (String kind : Dimension.KINDS) {
            Path p = d.regionPath(kind, rx, rz);
            h = h * 1_000_003L + (Files.exists(p) ? Files.size(p) * 31 + Files.getLastModifiedTime(p).toMillis() : 7);
        }
        return h;
    }

    private RegionData loadCached(Dimension d, int rx, int rz, long stamp) {
        Path file = cached(d, rx, rz, ".dat");
        if (!Files.exists(file) || !Files.exists(tilePath(d, rx, rz, 0))) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            RegionData data = RegionData.read(in);
            return data != null && data.stamp == stamp ? data : null;
        } catch (IOException e) {
            return null; // damaged cache: read the region again
        }
    }

    private RegionData scanAndCache(Dimension d, int rx, int rz, long stamp) throws IOException {
        RegionScanner.Result result = RegionScanner.scan(d, rx, rz, colors, pass(d).structures);
        RegionData data = result.data();
        data.stamp = stamp;
        Files.createDirectories(cacheDir.resolve(d.key()));
        int[] argb = result.argb();
        int size = RegionScanner.TILE;
        for (int level = 0; level < TILE_SIZES.length; level++) {
            while (size > TILE_SIZES[level]) { argb = halved(argb, size); size /= 2; }
            byte[] png = Png.encode(new Png.Image(size, size, argb));
            replace(tilePath(d, rx, rz, level), tmp -> Files.write(tmp, png));
        }
        replace(cached(d, rx, rz, ".dat"), tmp -> {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) { data.write(out); }
        });
        return data;
    }

    private interface Writer { void write(Path tmp) throws IOException; }

    /** Writes next to the target and moves it in place, so a crash never leaves half a file. */
    private static void replace(Path target, Writer writer) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp" + Thread.currentThread().threadId());
        writer.write(tmp);
        Moves.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /** The image at half its size; each pixel is the average of the visible ones among four. */
    private static int[] halved(int[] argb, int size) {
        int half = size / 2;
        int[] out = new int[half * half];
        for (int y = 0; y < half; y++)
            for (int x = 0; x < half; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int k = 0; k < 4; k++) {
                    int p = argb[(y * 2 + (k >> 1)) * size + x * 2 + (k & 1)];
                    if (p >>> 24 == 0) continue;
                    r += p >> 16 & 255;
                    g += p >> 8 & 255;
                    b += p & 255;
                    n++;
                }
                if (n > 0) out[y * half + x] = 0xFF000000 | r / n << 16 | g / n << 8 | b / n;
            }
        return out;
    }

    @Override
    public void close() { pool.shutdownNow(); }
}
