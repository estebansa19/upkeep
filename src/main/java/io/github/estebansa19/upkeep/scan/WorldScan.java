package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.render.Png;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.Dimension.Region;
import io.github.estebansa19.upkeep.world.World;
import io.github.estebansa19.upkeep.world.World.Landmark;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Reads a world region by region, in parallel, and remembers what it found in memory and on disk. */
public final class WorldScan implements Closeable {
    /** How wide the pictures of a region are, per level. A third one, with one pixel per chunk, is part of {@link RegionData}. */
    public static final int[] TILE_SIZES = { RegionScanner.TILE, 128 };

    /** {@code round} changes when a dimension is read again: what was fetched before is outdated then. */
    public record Progress(int round, int done, int total, boolean ready) {}

    /** One pass over a dimension. {@code facts} completes when its last region is read. */
    private final class Pass {
        final Dimension dimension;
        final int round = rounds.incrementAndGet();
        final CompletableFuture<List<Region>> regions = new CompletableFuture<>(); // all there are
        final CompletableFuture<Void> begun = new CompletableFuture<>(); // what is known from last time is there
        final CompletableFuture<DimensionFacts> facts = new CompletableFuture<>();
        final StructureIndex structures;
        final Blocks blocks;
        private final List<RegionData> finished = new ArrayList<>();
        private int total;
        private List<Landmark> landmarks = List.of();

        Pass(Dimension d) {
            this.dimension = d;
            this.structures = new StructureIndex(d);
            this.blocks = new Blocks(colors, d.id.equals("minecraft:overworld"));
        }

        /** Takes what is known already and starts reading the rest: where players are first, because that is where builds are. */
        void run() {
            try {
                List<Region> all = dimension.regions(), unknown = new ArrayList<>();
                regions.complete(all);
                List<RegionData> known = new ArrayList<>();
                Map<Long, RegionData> remembered = remembered(dimension);
                synchronized (remembered) {
                    for (Region r : all) {
                        RegionData data = remembered.get(ChunkSet.key(r.rx(), r.rz()));
                        if (data != null && data.stamp == r.version()) known.add(data);
                        else unknown.add(r);
                    }
                }
                List<Landmark> landmarks = landmarks();
                synchronized (this) {
                    this.landmarks = landmarks;
                    total = all.size();
                    finished.addAll(known);
                }
                begun.complete(null);
                changed.ring();
                if (unknown.isEmpty()) { complete(); return; }
                unknown.sort(Comparator.comparingLong((Region r) -> distance(r, landmarks)).thenComparingLong(r -> (long) r.rx() * r.rx() + (long) r.rz() * r.rz()));
                for (Region r : unknown) read(r).whenComplete((data, e) -> finish(data == null ? unreadable(r) : data));
            } catch (IOException | RuntimeException e) {
                fail(e);
            }
        }

        void fail(Exception e) {
            regions.completeExceptionally(e);
            begun.complete(null);
            facts.completeExceptionally(e);
        }

        private long distance(Region r, List<Landmark> landmarks) {
            long nearest = Long.MAX_VALUE;
            for (Landmark l : landmarks) {
                if (!l.dimension().equals(dimension.id)) continue;
                long x = (l.x() >> 9) - r.rx(), z = (l.z() >> 9) - r.rz();
                nearest = Math.min(nearest, x * x + z * z);
            }
            return nearest;
        }

        /** Reads one region with several threads, so the first ones are there quickly. */
        CompletableFuture<RegionData> read(Region r) {
            CompletableFuture<RegionData> read = new CompletableFuture<>();
            RegionScanner scanner = new RegionScanner(dimension, r.rx(), r.rz(), blocks, structures);
            AtomicInteger left = new AtomicInteger(RegionScanner.PARTS);
            for (int i = 0; i < RegionScanner.PARTS; i++) {
                int part = i;
                pool.execute(() -> {
                    try {
                        scanner.scan(part);
                        if (left.decrementAndGet() == 0) read.complete(remember(dimension, r, scanner.finish()));
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        read.completeExceptionally(e);
                        scanner.close();
                    }
                });
            }
            return read;
        }

        private void finish(RegionData data) {
            boolean last;
            synchronized (this) {
                finished.add(data);
                last = finished.size() == total;
            }
            if (last) complete();
            else changed.ring();
        }

        private void complete() {
            try {
                facts.complete(factsSoFar());
            } catch (RuntimeException e) {
                facts.completeExceptionally(e);
            }
            changed.ring();
        }

        DimensionFacts factsSoFar() {
            List<RegionData> regions;
            List<Landmark> landmarks;
            synchronized (this) {
                regions = new ArrayList<>(finished);
                landmarks = this.landmarks;
            }
            regions.sort(Comparator.comparingInt((RegionData r) -> r.rx).thenComparingInt(r -> r.rz)); // the same answer however the threads ran
            return new DimensionFacts(dimension, regions, landmarks);
        }

        synchronized Progress progress() { return new Progress(round, finished.size(), total, facts.isDone()); }

        synchronized List<RegionData> finishedSince(int from) { return List.copyOf(finished.subList(Math.clamp(from, 0, finished.size()), finished.size())); }
    }

    public final World world;
    private final Path cacheDir;
    private final BlockColors colors;
    private final Signal changed;
    private final ExecutorService pool;
    private final Map<String, Pass> passes = new HashMap<>();
    private final Map<String, ScanCache> caches = new HashMap<>();
    private final Map<String, Map<Long, RegionData>> memory = new ConcurrentHashMap<>();
    private final AtomicInteger rounds = new AtomicInteger();
    private final AtomicReference<List<Landmark>> landmarks = new AtomicReference<>();
    private boolean closed;

    public WorldScan(World world, Path cacheDir, BlockColors colors) { this(world, cacheDir, colors, new Signal()); }

    /** {@code changed} rings whenever the progress does. */
    public WorldScan(World world, Path cacheDir, BlockColors colors, Signal changed) {
        this.changed = changed;
        this.world = world;
        this.cacheDir = cacheDir;
        this.colors = colors;
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors(), task -> {
            Thread t = new Thread(task, "scan-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1); // answering the page comes first
            return t;
        });
        for (Dimension d : world.dimensions) caches.put(d.key(), new ScanCache(cacheDir.resolve(d.key()), colors.source.hashCode()));
    }

    /** Starts reading every dimension. */
    public void start() { for (Dimension d : world.dimensions) pass(d); }

    /** Reads what changed since the last pass, if anything did. True when it did. */
    public synchronized boolean refresh() throws IOException {
        boolean changed = false;
        for (Dimension d : world.dimensions) {
            Pass pass = passes.get(d.key());
            if (pass == null || !pass.facts.isDone() || isCurrent(d, pass)) continue;
            passes.remove(d.key());
            landmarks.set(null); // players moved too
            pass(d);
            changed = true;
        }
        return changed;
    }

    private List<Landmark> landmarks() {
        List<Landmark> known = landmarks.get();
        if (known == null) landmarks.set(known = world.landmarks());
        return known;
    }

    private static boolean isCurrent(Dimension d, Pass pass) throws IOException {
        Map<Long, Long> known = new HashMap<>();
        for (RegionData data : pass.finishedSince(0)) known.put(ChunkSet.key(data.rx, data.rz), data.stamp);
        List<Region> now = d.regions();
        for (Region r : now) if (!Long.valueOf(r.version()).equals(known.get(ChunkSet.key(r.rx(), r.rz())))) return false;
        return now.size() == known.size();
    }

    private synchronized Pass pass(Dimension d) {
        Pass running = passes.get(d.key());
        if (running != null) return running;
        Pass fresh = new Pass(d);
        passes.put(d.key(), fresh);
        if (closed) fresh.fail(new IOException("the world was closed"));
        else pool.execute(fresh::run);
        return fresh;
    }

    /** A region file that can't be opened at all: every chunk it may hold counts as damaged. */
    private static RegionData unreadable(Region r) {
        RegionData data = new RegionData(r.rx(), r.rz());
        Arrays.fill(data.state, RegionData.DAMAGED);
        return data;
    }

    public Progress progress(Dimension d) { return pass(d).progress(); }

    /** The regions read so far, in the order they finished, skipping the first {@code from}. The round tells what they are part of. */
    public record Finished(int round, List<RegionData> regions) {}

    /** Waits until everything that is known from last time is there. */
    public Finished finishedSince(Dimension d, int from) {
        Pass pass = pass(d);
        pass.begun.join();
        return new Finished(pass.round, pass.finishedSince(from));
    }

    /** What the regions read so far say about a dimension; more of them can still change it. */
    public DimensionFacts factsSoFar(Dimension d) { return pass(d).factsSoFar(); }

    /** Everything about a dimension. Waits until all of it has been read. */
    public DimensionFacts facts(Dimension d) throws IOException { return waitFor(d, pass(d).facts); }

    /** All regions there are, read or not. */
    public List<Region> regions(Dimension d) throws IOException { return waitFor(d, pass(d).regions); }

    private static <T> T waitFor(Dimension d, CompletableFuture<T> answer) throws IOException {
        try {
            return answer.join();
        } catch (CompletionException e) {
            throw new IOException("Could not read " + d.label() + ": " + e.getCause().getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ what is remembered

    /** Everything known about a dimension's regions, by region. Changes to it are synchronized. */
    private Map<Long, RegionData> remembered(Dimension d) {
        return memory.computeIfAbsent(d.key(), key -> {
            try {
                return caches.get(key).load();
            } catch (IOException | RuntimeException e) {
                return new HashMap<>(); // no cache: everything is read again
            }
        });
    }

    private RegionData remember(Dimension d, Region r, RegionScanner.Result result) {
        RegionData data = result.data();
        data.stamp = r.version();
        List<Png.Image> pictures = new ArrayList<>();
        int[] argb = result.argb();
        for (int size = RegionScanner.TILE; size > 32; argb = halved(argb, size), size /= 2)
            for (int wanted : TILE_SIZES) if (size == wanted) pictures.add(new Png.Image(size, size, argb));
        for (int i = 0; i < 1024; i++) data.colors[i] = argb[i] << 8 | argb[i] >>> 24;
        try {
            ScanCache cache = caches.get(d.key());
            for (int level = 0; level < pictures.size(); level++) cache.writePicture(r.rx(), r.rz(), level, Png.encode(pictures.get(level)));
            cache.add(data);
        } catch (IOException e) {
            // a full disk, for example: it is read again next time
        }
        Map<Long, RegionData> remembered = remembered(d);
        synchronized (remembered) { remembered.put(ChunkSet.key(r.rx(), r.rz()), data); }
        return data;
    }

    /** A region's map as a PNG file, for a region that was read already. */
    public Path tile(Dimension d, int rx, int rz, int level) throws IOException {
        Path picture = caches.get(d.key()).picture(rx, rz, level);
        if (!Files.exists(picture)) { // somebody cleaned up
            Region region = d.regions().stream().filter(r -> r.rx() == rx && r.rz() == rz).findFirst().orElseThrow(() -> new IllegalArgumentException("There is no region " + rx + ", " + rz));
            try { pass(d).read(region).join(); } catch (CompletionException e) { throw new IOException(e.getCause()); }
        }
        return picture;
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

    /** Whoever still waits for something gets an error. */
    @Override
    public synchronized void close() {
        closed = true;
        pool.shutdownNow();
        for (Pass pass : passes.values()) pass.fail(new IOException("the world was closed"));
    }
}
