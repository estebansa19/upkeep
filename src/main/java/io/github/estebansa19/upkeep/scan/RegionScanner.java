package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.chunk.Chunk;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.Unpacker;
import io.github.estebansa19.upkeep.scan.Blocks.Block;
import io.github.estebansa19.upkeep.scan.RegionData.StructureRef;
import io.github.estebansa19.upkeep.scan.StructureIndex.Piece;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads one region once: draws its 512x512 top-down map and collects what each chunk holds. Its parts can be read at the same
 * time, each by one thread; whoever reads the last one calls {@link #finish}.
 */
final class RegionScanner {
    static final int TILE = 512, PARTS = 4;
    /** Players who spent this long near a structure live there, so its filled chests are theirs. */
    private static final int LIVED_IN_SECONDS = 30 * 60;

    /** What takes up most of a chunk and doesn't matter here. */
    private static final Set<String> SKIPPED = Set.of("BlockLight", "SkyLight", "biomes", "PostProcessing", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES",
        "OCEAN_FLOOR", "OCEAN_FLOOR_WG", "WORLD_SURFACE_WG");

    record Result(RegionData data, int[] argb) {}

    private static final ThreadLocal<Unpacker> UNPACKER = ThreadLocal.withInitial(Unpacker::new);

    private final Dimension dimension;
    private final Blocks blocks;
    private final StructureIndex structureIndex;
    private final RegionData data;
    private RegionFile terrain; // opened by the first part, like the memory for the map: hundreds of scanners wait for their turn
    private int[] argb, height;
    private List<List<Piece>> piecesOf;

    RegionScanner(Dimension dimension, int rx, int rz, Blocks blocks, StructureIndex structureIndex) {
        this.dimension = dimension;
        this.blocks = blocks;
        this.structureIndex = structureIndex;
        this.data = new RegionData(rx, rz);
    }

    private synchronized RegionFile open() throws IOException {
        if (terrain != null) return terrain;
        argb = new int[TILE * TILE];
        height = new int[TILE * TILE];
        Arrays.fill(height, Integer.MIN_VALUE);
        piecesOf = new ArrayList<>(Collections.nCopies(1024, List.of()));
        return terrain = RegionFile.open(dimension.regionPath("region", data.rx, data.rz));
    }

    void scan(int part) throws IOException {
        RegionFile region = open();
        for (int i = part * 1024 / PARTS; i < (part + 1) * 1024 / PARTS; i++) {
            if (!region.has(i)) continue;
            data.kilobytes[i] += region.kilobytes(i);
            try {
                Chunk chunk = new Chunk(data.cx(i), data.cz(i), UNPACKER.get().nbt(region.raw(i), SKIPPED));
                Block[][] kinds = kinds(chunk);
                collect(chunk, kinds, i);
                draw(chunk, kinds, i);
            } catch (IOException | RuntimeException e) {
                data.state[i] = RegionData.DAMAGED;
            }
        }
    }

    Result finish() throws IOException {
        close();
        scanEntities();
        addSizes("poi");
        return new Result(data, shaded(argb, height));
    }

    synchronized void close() {
        try {
            if (terrain != null) terrain.close();
        } catch (IOException e) {
            // it was only read
        }
    }

    private void scanEntities() throws IOException {
        Path path = dimension.regionPath("entities", data.rx, data.rz);
        if (!Files.exists(path)) return;
        try (RegionFile region = RegionFile.open(path)) {
            for (int i = 0; i < 1024; i++) {
                if (!region.has(i)) continue;
                data.kilobytes[i] += region.kilobytes(i);
                try {
                    NbtList entities = Nbt.list(UNPACKER.get().nbt(region.raw(i), Set.of()), "Entities");
                    if (entities != null) for (Object entity : entities) collectEntity(entity, i);
                } catch (IOException | RuntimeException e) {
                    // damaged entity data: the chunk's blocks still tell whose it is
                }
            }
        }
    }

    private void addSizes(String kind) throws IOException {
        Path path = dimension.regionPath(kind, data.rx, data.rz);
        if (!Files.exists(path)) return;
        try (RegionFile region = RegionFile.open(path)) {
            for (int i = 0; i < 1024; i++) if (region.has(i)) data.kilobytes[i] += region.kilobytes(i);
        }
    }

    /** The palettes of a chunk's sections: what is known about each block in them. */
    private Block[][] kinds(Chunk c) {
        Block[][] kinds = new Block[c.sectionCount()][];
        for (int i = 0; i < kinds.length; i++) {
            Chunk.Section s = c.section(i);
            if (s == null) continue;
            kinds[i] = new Block[s.paletteSize()];
            for (int p = 0; p < kinds[i].length; p++) kinds[i][p] = blocks.of(s.paletteId(p));
        }
        return kinds;
    }

    // ------------------------------------------------------------------ what a chunk holds

    private void collect(Chunk c, Block[][] kinds, int i) {
        data.state[i] = c.isFull() ? RegionData.FULL : RegionData.UNFINISHED;
        data.dataVersion[i] = c.dataVersion;
        data.seconds[i] = (int) Math.min(Integer.MAX_VALUE, c.inhabitedTime / 20);
        data.blending[i] = (byte) (c.hasBlendingData() ? 1 : 0);
        List<Piece> pieces = structurePieces(c, i);
        piecesOf.set(i, pieces);
        countBlocks(c, kinds, i, pieces);

        boolean livedIn = data.seconds[i] >= LIVED_IN_SECONDS;
        for (Map<String, Object> be : c.blockEntities()) {
            int x = (int) Nbt.number(be, "x", c.cx * 16), y = (int) Nbt.number(be, "y", 0), z = (int) Nbt.number(be, "z", c.cz * 16);
            if (BlockRules.isPlayerBlockEntity(be, inStructure(pieces, x, y, z), livedIn)) {
                data.workstations[i]++;
                if (BlockRules.isFilledContainer(be)) data.filledContainers[i]++;
            }
            if (BlockRules.shortId(be).equals("end_gateway")) {
                int[] exit = Nbt.pos(be.containsKey("exit_portal") ? be.get("exit_portal") : be.get("ExitPortal"));
                if (exit != null) synchronized (data) { data.gatewayExits.add(exit); }
            }
        }
        for (Map<String, Object> entity : c.legacyEntities()) collectEntity(entity, i);
    }

    private List<Piece> structurePieces(Chunk c, int i) {
        List<Piece> pieces = new ArrayList<>();
        Map<String, List<int[]>> starts = c.structureStarts();
        if (!starts.isEmpty()) structureIndex.remember(c.cx, c.cz, starts);
        starts.forEach((id, boxes) -> addPieces(pieces, id, boxes, c));
        List<StructureRef> refs = new ArrayList<>();
        c.structureReferences().forEach((id, startChunks) -> {
            for (int[] s : startChunks) {
                refs.add(new StructureRef(id, s[0], s[1]));
                if (s[0] != c.cx || s[1] != c.cz) addPieces(pieces, id, structureIndex.boxes(id, s[0], s[1]), c);
            }
        });
        if (!refs.isEmpty()) synchronized (data) { data.structures.put(i, refs); }
        return pieces;
    }

    private static void addPieces(List<Piece> pieces, String id, List<int[]> boxes, Chunk c) {
        for (int[] box : boxes) {
            Piece piece = new Piece(id, box);
            if (piece.touchesChunk(c.cx, c.cz)) pieces.add(piece);
        }
    }

    private static boolean inStructure(List<Piece> pieces, int x, int y, int z) {
        for (Piece p : pieces) if (p.contains(x, y, z)) return true;
        return false;
    }

    private void countBlocks(Chunk c, Block[][] kinds, int i, List<Piece> pieces) {
        int cobblestone = 0;
        int[] indices = null;
        Map<String, Integer> unknown = new HashMap<>();
        for (int k = 0; k < kinds.length; k++) {
            if (kinds[k] == null || !anyCounts(kinds[k])) continue;
            Chunk.Section s = c.section(k);
            if (indices == null) indices = new int[4096];
            s.paletteIndices(indices);
            for (int b = 0; b < 4096; b++) {
                Block block = kinds[k][indices[b]];
                if (!block.counts()) continue;
                if (block.portal()) { data.portalBlocks[i]++; continue; }
                if (explained(pieces, block.id(), c.cx * 16 + (b & 15), s.y * 16 + (b >> 8), c.cz * 16 + (b >> 4 & 15))) continue;
                if (block.cobblestone()) cobblestone++;
                else if (block.placed()) data.placedBlocks[i]++;
                else unknown.merge(block.id(), 1, Integer::sum);
            }
        }
        data.placedBlocks[i] += Math.max(0, cobblestone - BlockRules.DUNGEON_COBBLESTONE);
        if (!unknown.isEmpty()) synchronized (data) { unknown.forEach((id, count) -> data.unknownBlocks.add(new RegionData.UnknownBlock(i, id, count))); }
    }

    private static boolean anyCounts(Block[] palette) {
        for (Block b : palette) if (b.counts()) return true;
        return false;
    }

    private static boolean explained(List<Piece> pieces, String id, int x, int y, int z) {
        for (Piece p : pieces) if (p.explains(id, x, y, z)) return true;
        return false;
    }

    private void collectEntity(Object o, int i) {
        if (!(o instanceof Map<?, ?> raw)) return;
        @SuppressWarnings("unchecked") Map<String, Object> entity = (Map<String, Object>) raw;
        int[] at = Nbt.pos(entity.get("Pos"));
        boolean inStructure = at != null && inStructure(piecesOf.get(i), at[0], at[1], at[2]);
        if (BlockRules.isOwnedMob(entity, inStructure)) data.ownedMobs[i]++;
        else if (BlockRules.isTrader(entity)) data.traders[i]++;
        else if (BlockRules.isPlacedObject(entity, inStructure)) data.placedObjects[i]++;
        NbtList passengers = Nbt.list(entity, "Passengers");
        if (passengers != null) for (Object passenger : passengers) collectEntity(passenger, i);
    }

    // ------------------------------------------------------------------ the map

    private void draw(Chunk c, Block[][] kinds, int i) {
        int[] surface = c.heightmap("WORLD_SURFACE");
        int minY = c.minY(), left = (i & 31) * 16, top = (i >> 5) * 16, fluid = 0;
        for (int lz = 0; lz < 16; lz++)
            for (int lx = 0; lx < 16; lx++) {
                int y = topBlock(c, kinds, lx, lz, surface == null ? c.maxY() : Math.min(surface[lz * 16 + lx], c.maxY()));
                int pixel = (top + lz) * TILE + left + lx;
                if (y < minY) continue; // nothing there, like between the End islands
                Block block = block(c, kinds, lx, y, lz);
                int rgb = block.water() ? shade(block.color(), DEPTHS[waterDepth(c, kinds, lx, y, lz)]) : block.color();
                if (block.water() || block.lava()) fluid |= (lz == 0 ? 1 : 0) | (lz == 15 ? 2 : 0) | (lx == 0 ? 4 : 0) | (lx == 15 ? 8 : 0);
                argb[pixel] = 0xFF000000 | rgb;
                height[pixel] = y;
            }
        data.fluidEdges[i] = (byte) fluid;
    }

    private Block block(Chunk c, Block[][] kinds, int lx, int y, int lz) {
        int s = c.sectionAt(y);
        return s < 0 || s >= kinds.length || kinds[s] == null ? blocks.air : kinds[s][c.section(s).paletteIndex(Chunk.Section.index(lx, y & 15, lz))];
    }

    /** The y of the block seen from above, starting at {@code y}; below the world when there is none. */
    private int topBlock(Chunk c, Block[][] kinds, int lx, int lz, int y) {
        int minY = c.minY();
        if (dimension.hasCeiling()) { // start in the open air under the bedrock roof
            y = Math.min(y, minY + 110);
            while (y > minY && !block(c, kinds, lx, y, lz).air()) y--;
        }
        for (y = c.skipEmptySections(y); y >= minY; y = c.skipEmptySections(y - 1)) if (!block(c, kinds, lx, y, lz).air()) return y;
        return y;
    }

    private int waterDepth(Chunk c, Block[][] kinds, int lx, int y, int lz) {
        int depth = 0;
        while (depth < 12 && y - depth - 1 > c.minY() && block(c, kinds, lx, y - depth - 1, lz).water()) depth++;
        return depth;
    }

    /** Lights slopes from the north-west, so hills and valleys can be read from above. */
    private static int[] shaded(int[] argb, int[] height) {
        int[] out = argb.clone();
        for (int i = 0; i < argb.length; i++) {
            int h = height[i];
            if (h == Integer.MIN_VALUE) continue;
            int north = i >= TILE && height[i - TILE] != Integer.MIN_VALUE ? height[i - TILE] : h;
            int west = i % TILE > 0 && height[i - 1] != Integer.MIN_VALUE ? height[i - 1] : h;
            out[i] = 0xFF000000 | shade(argb[i], SLOPES[Math.clamp(h - north + h - west, -STEEP, STEEP) + STEEP]);
        }
        return out;
    }

    /** Colors times these factors: one table per depth of water, and one per slope. */
    private static final int STEEP = 6;
    private static final int[][] DEPTHS = new int[13][], SLOPES = new int[2 * STEEP + 1][];

    static {
        for (int depth = 0; depth < DEPTHS.length; depth++) DEPTHS[depth] = times(1.1 - depth * 0.04);
        for (int slope = -STEEP; slope <= STEEP; slope++) SLOPES[slope + STEEP] = times(1 + Math.clamp(slope * 0.05, -0.3, 0.3));
    }

    private static int[] times(double factor) {
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) out[i] = (int) Math.min(255, i * factor);
        return out;
    }

    private static int shade(int rgb, int[] factor) { return factor[rgb >> 16 & 255] << 16 | factor[rgb >> 8 & 255] << 8 | factor[rgb & 255]; }
}
