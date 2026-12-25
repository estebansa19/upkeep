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
    private final Map<Long, Integer> reasons = new HashMap<>();

    DimensionFacts(Dimension dimension, List<RegionData> regions, List<Landmark> worldLandmarks) {
        this.dimension = dimension;
        this.regions = List.copyOf(regions);
        this.landmarks = worldLandmarks.stream().filter(l -> l.dimension().equals(dimension.id)).toList();
        for (RegionData r : regions) byRegion.put(ChunkSet.key(r.rx, r.rz), r);
        forEachChunk((r, i) -> existing.add(r.cx(i), r.cz(i)));
        findWork();
        findPlacedUnknownBlocks();
        for (Landmark l : landmarks) addAround(l.x() >> 4, l.z() >> 4, RegionData.PLAYER);
        if (dimension.id.equals("minecraft:the_end")) findUsedEnd();
        findFarmedStructures();
    }

    public void forEachChunk(ChunkVisitor visitor) {
        for (RegionData r : regions) for (int i = 0; i < 1024; i++) if (r.state[i] != RegionData.NONE) visitor.visit(r, i);
    }

    /** The region holding a chunk, or null when it was never generated. */
    public RegionData region(int cx, int cz) { return byRegion.get(ChunkSet.key(cx >> 5, cz >> 5)); }

    /** Why a chunk looks like somebody's work (RegionData bits); 0 when it doesn't. */
    public int reasons(int cx, int cz) { return reasons.getOrDefault(ChunkSet.key(cx, cz), 0); }

    /** Every chunk that looks like somebody's work. */
    public ChunkSet work() {
        ChunkSet out = new ChunkSet();
        for (long k : reasons.keySet()) out.add(ChunkSet.keyX(k), ChunkSet.keyZ(k));
        return out;
    }

    private void add(int cx, int cz, int reason) {
        if (reason != 0 && existing.contains(cx, cz)) reasons.merge(ChunkSet.key(cx, cz), reason, (a, b) -> a | b);
    }

    private void addAround(int cx, int cz, int reason) {
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) add(x, z, reason);
    }

    private void findWork() {
        forEachChunk((r, i) -> {
            int why = 0;
            if (r.placedBlocks[i] >= BUILD_MIN_BLOCKS) why |= RegionData.BUILD;
            if (r.workstations[i] > 0) why |= RegionData.STORAGE;
            if (r.ownedMobs[i] + r.traders[i] + r.placedObjects[i] > 0) why |= RegionData.MOBS;
            if (r.portalBlocks[i] > 0) why |= RegionData.PORTAL;
            add(r.cx(i), r.cz(i), why);
        });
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
        forEachChunk((r, i) -> {
            int cx = r.cx(i), cz = r.cz(i);
            if (cx * cx + cz * cz <= MAIN_END_ISLAND_CHUNKS * MAIN_END_ISLAND_CHUNKS) add(cx, cz, RegionData.END);
        });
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

    /** Disk space of a set of chunks. */
    public long kilobytes(ChunkSet chunks) {
        long[] sum = { 0 };
        chunks.forEach((cx, cz) -> {
            RegionData r = region(cx, cz);
            if (r != null) sum[0] += r.kilobytes[ChunkSet.index(cx, cz)];
        });
        return sum[0];
    }
}
