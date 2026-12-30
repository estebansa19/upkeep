package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.scan.RegionData.StructureRef;
import io.github.estebansa19.upkeep.scan.RegionData.UnknownBlock;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World.Landmark;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.LongStream;

/** Everything known about one fully scanned dimension, including what only shows when all regions are looked at together. */
public final class DimensionFacts {
    /** Fewer placed blocks than this are leftovers of somebody passing by: a few torches, a pillar. */
    private static final int BUILD_MIN_BLOCKS = 6;
    private static final int MAIN_END_ISLAND_CHUNKS = 13;
    private static final Set<String> FARMED_STRUCTURES = Set.of("minecraft:fortress", "minecraft:monument", "minecraft:swamp_hut",
        "minecraft:pillager_outpost");

    @FunctionalInterface
    public interface ChunkVisitor { void visit(RegionData region, int index); }

    public final Dimension dimension;
    public final List<RegionData> regions;
    public final List<Landmark> landmarks;
    public final ChunkSet existing = new ChunkSet();
    private final Map<Long, RegionData> byRegion = new HashMap<>();
    private final Map<Long, int[]> reasons = new HashMap<>(); // region -> bits per chunk
    private final Map<String, long[]> answers = new ConcurrentHashMap<>();
    private volatile long kilobytes = -1;

    @FunctionalInterface
    private interface ChunkFilter { boolean test(RegionData region, int index); }

    DimensionFacts(Dimension dimension, List<RegionData> regions, List<Landmark> worldLandmarks) {
        this.dimension = dimension;
        this.regions = List.copyOf(regions);
        this.landmarks = worldLandmarks.stream().filter(l -> l.dimension().equals(dimension.id)).toList();
        for (RegionData r : regions) byRegion.put(ChunkSet.key(r.rx, r.rz), r);
        for (RegionData r : regions) existing.addRegion(r.rx, r.rz, mask(r.state));
        findWork();
        findPlacedUnknownBlocks();
        for (Landmark l : landmarks) addAround(l.x() >> 4, l.z() >> 4, RegionData.PLAYER);
        if (dimension.id.equals("minecraft:the_end")) findUsedEnd();
        findFarmedStructures();
    }

    private static long[] mask(byte[] state) {
        long[] mask = new long[16];
        for (int i = 0; i < 1024; i++) if (state[i] != RegionData.NONE) mask[i >> 6] |= 1L << (i & 63);
        return mask;
    }

    public void forEachChunk(ChunkVisitor visitor) {
        for (RegionData r : regions) for (int i = 0; i < 1024; i++) if (r.state[i] != RegionData.NONE) visitor.visit(r, i);
    }

    /** The region holding a chunk, or null when it was never generated. */
    public RegionData region(int cx, int cz) { return byRegion.get(ChunkSet.key(cx >> 5, cz >> 5)); }

    /** Why a chunk looks like somebody's work (RegionData bits); 0 when it doesn't. */
    public int reasons(int cx, int cz) {
        int[] region = reasons.get(ChunkSet.key(cx >> 5, cz >> 5));
        return region == null ? 0 : region[ChunkSet.index(cx, cz)];
    }

    /** Every chunk that looks like somebody's work. */
    public ChunkSet work() {
        ChunkSet out = new ChunkSet();
        reasons.forEach((k, why) -> {
            long[] mask = new long[16];
            for (int i = 0; i < 1024; i++) if (why[i] != 0) mask[i >> 6] |= 1L << (i & 63);
            out.addRegion(ChunkSet.keyX(k), ChunkSet.keyZ(k), mask);
        });
        return out;
    }

    private void add(int cx, int cz, int reason) {
        if (reason != 0 && existing.contains(cx, cz)) reasons.computeIfAbsent(ChunkSet.key(cx >> 5, cz >> 5), k -> new int[1024])[ChunkSet.index(cx, cz)] |= reason;
    }

    private void addAround(int cx, int cz, int reason) {
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) add(x, z, reason);
    }

    private void findWork() {
        for (RegionData r : regions) {
            if (r.untouched()) continue;
            for (int i = 0; i < 1024; i++) {
                int why = 0;
                if (r.placedBlocks[i] >= BUILD_MIN_BLOCKS) why |= RegionData.BUILD;
                if (r.workstations[i] > 0) why |= RegionData.STORAGE;
                if (r.ownedMobs[i] + r.traders[i] + r.placedObjects[i] > 0) why |= RegionData.MOBS;
                if (r.portalBlocks[i] > 0) why |= RegionData.PORTAL;
                add(r.cx(i), r.cz(i), why);
            }
        }
    }

    /**
     * A block Upkeep doesn't know (a mod's, or a newer game's) is natural when it turns up in land nobody visited, and
     * somebody's work otherwise.
     */
    private void findPlacedUnknownBlocks() {
        Map<String, int[]> chunksOf = new HashMap<>(); // id -> {in untouched chunks, in all chunks}
        for (RegionData r : regions)
            for (UnknownBlock b : r.unknownBlocks) {
                int[] n = chunksOf.computeIfAbsent(b.id(), k -> new int[2]);
                if (r.seconds[b.index()] < 60) n[0]++;
                n[1]++;
            }
        Map<Long, Integer> placed = new HashMap<>();
        for (RegionData r : regions)
            for (UnknownBlock b : r.unknownBlocks) {
                int[] n = chunksOf.get(b.id());
                boolean natural = n[0] >= 5 && n[0] * 3 >= n[1];
                if (!natural) placed.merge(r.key(b.index()), b.count(), Integer::sum);
            }
        placed.forEach((k, count) -> {
            int cx = ChunkSet.keyX(k), cz = ChunkSet.keyZ(k);
            int known = region(cx, cz).placedBlocks[ChunkSet.index(cx, cz)];
            if (known + count >= BUILD_MIN_BLOCKS) add(cx, cz, RegionData.BUILD);
        });
    }

    /** The main island holds the exit portal, the pillars and the dragon fight; used gateways need their exits. */
    private void findUsedEnd() {
        for (int cx = -MAIN_END_ISLAND_CHUNKS; cx <= MAIN_END_ISLAND_CHUNKS; cx++)
            for (int cz = -MAIN_END_ISLAND_CHUNKS; cz <= MAIN_END_ISLAND_CHUNKS; cz++)
                if (cx * cx + cz * cz <= MAIN_END_ISLAND_CHUNKS * MAIN_END_ISLAND_CHUNKS) add(cx, cz, RegionData.END);
        for (RegionData r : regions) for (int[] exit : r.gatewayExits) addAround(exit[0] >> 4, exit[2] >> 4, RegionData.END);
    }

    /** A farm built inside a fortress, monument, witch hut or outpost only works while the structure's start chunk stays. */
    private void findFarmedStructures() {
        Set<StructureRef> farmed = new HashSet<>();
        int work = RegionData.BUILD | RegionData.STORAGE | RegionData.MOBS;
        for (RegionData r : regions)
            r.structures.forEach((i, refs) -> {
                if ((reasons(r.cx(i), r.cz(i)) & work) != 0) for (StructureRef ref : refs) if (FARMED_STRUCTURES.contains(ref.structure())) farmed.add(ref);
            });
        for (StructureRef ref : farmed) add(ref.startX(), ref.startZ(), RegionData.STRUCTURE);
    }

    /** Structures with parts in a chunk. */
    public List<StructureRef> structures(int cx, int cz) {
        RegionData r = region(cx, cz);
        return r == null ? List.of() : r.structures.getOrDefault(ChunkSet.index(cx, cz), List.of());
    }

    /** The chunks a question is about, as {@link ChunkSet#key}s. Their answers never change, and there can be very many chunks to ask. */
    private long[] where(String question, ChunkFilter filter) {
        return answers.computeIfAbsent(question, k -> {
            LongStream.Builder out = LongStream.builder();
            forEachChunk((r, i) -> { if (filter.test(r, i)) out.add(r.key(i)); });
            return out.build().toArray();
        });
    }

    public long[] damaged() { return where("damaged", (r, i) -> r.state[i] == RegionData.DAMAGED); }

    /** Readable chunks saved before {@code dataVersion}. */
    public long[] savedBefore(int dataVersion) { return where("before " + dataVersion, (r, i) -> r.state[i] != RegionData.DAMAGED && r.dataVersion[i] < dataVersion); }

    /** Chunks players spent at least this long near. */
    public long[] visited(int seconds) { return where("visited " + seconds, (r, i) -> r.seconds[i] >= seconds); }

    /** Disk space of the whole dimension. */
    public long kilobytes() {
        if (kilobytes < 0) kilobytes = kilobytes(existing);
        return kilobytes;
    }

    /** Disk space of a set of chunks. */
    public long kilobytes(ChunkSet chunks) {
        return sum(chunks, r -> r.kilobytes);
    }

    /** Adds up one column over a set of chunks. */
    public long sum(ChunkSet chunks, Function<RegionData, int[]> column) {
        long[] sum = { 0 };
        chunks.forEachRegion((rx, rz, mask) -> {
            RegionData r = byRegion.get(ChunkSet.key(rx, rz));
            if (r == null) return;
            int[] values = column.apply(r);
            for (int i = 0; i < 1024; i++) if ((mask[i >> 6] >>> (i & 63) & 1) != 0) sum[0] += values[i];
        });
        return sum[0];
    }
}
