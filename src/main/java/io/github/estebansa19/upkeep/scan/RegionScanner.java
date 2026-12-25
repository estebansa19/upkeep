package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.chunk.Chunk;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.scan.RegionData.StructureRef;
import io.github.estebansa19.upkeep.scan.StructureIndex.Piece;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads one region once: draws its 512x512 top-down map and collects what each chunk holds. */
final class RegionScanner {
    static final int TILE = 512;
    private static final int VOID = 0xFF0B0B12;
    /** Players who spent this long near a structure live there, so its filled chests are theirs. */
    private static final int LIVED_IN_SECONDS = 30 * 60;

    record Result(RegionData data, int[] argb) {}

    private final Dimension dimension;
    private final BlockColors colors;
    private final StructureIndex structureIndex;
    private final RegionData data;
    private final int[] argb = new int[TILE * TILE];
    private final int[] height = new int[TILE * TILE];
    private final Map<Integer, List<Piece>> piecesOf = new HashMap<>();

    private RegionScanner(Dimension dimension, int rx, int rz, BlockColors colors, StructureIndex structureIndex) {
        this.dimension = dimension;
        this.colors = colors;
        this.structureIndex = structureIndex;
        this.data = new RegionData(rx, rz);
        Arrays.fill(height, Integer.MIN_VALUE);
    }

    static Result scan(Dimension dimension, int rx, int rz, BlockColors colors, StructureIndex structureIndex) throws IOException {
        RegionScanner scanner = new RegionScanner(dimension, rx, rz, colors, structureIndex);
        scanner.scanChunks();
        scanner.scanEntities();
        scanner.addSizes("poi");
        return new Result(scanner.data, shaded(scanner.argb, scanner.height));
    }

    private void scanChunks() throws IOException {
        Path path = dimension.regionPath("region", data.rx, data.rz);
        if (!Files.exists(path)) return;
        try (RegionFile region = RegionFile.open(path)) {
            for (int i = 0; i < 1024; i++) {
                if (!region.has(i)) continue;
                data.kilobytes[i] += region.kilobytes(i);
                try {
                    Chunk chunk = new Chunk(data.cx(i), data.cz(i), region.nbt(i));
                    collect(chunk, i);
                    draw(chunk, i);
                } catch (IOException | RuntimeException e) {
                    data.state[i] = RegionData.DAMAGED;
                }
            }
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
                    NbtList entities = Nbt.list(region.nbt(i), "Entities");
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

    // ------------------------------------------------------------------ what a chunk holds

    private void collect(Chunk c, int i) {
        data.state[i] = c.isFull() ? RegionData.FULL : RegionData.UNFINISHED;
        data.dataVersion[i] = c.dataVersion;
        data.seconds[i] = (int) Math.min(Integer.MAX_VALUE, c.inhabitedTime / 20);
        data.blending[i] = (byte) (c.hasBlendingData() ? 1 : 0);
        List<Piece> pieces = structurePieces(c, i);
        piecesOf.put(i, pieces);
        countBlocks(c, i, pieces);

        boolean livedIn = data.seconds[i] >= LIVED_IN_SECONDS;
        for (Map<String, Object> be : c.blockEntities()) {
            int x = (int) Nbt.number(be, "x", c.cx * 16), y = (int) Nbt.number(be, "y", 0), z = (int) Nbt.number(be, "z", c.cz * 16);
            if (BlockRules.isPlayerBlockEntity(be, inStructure(pieces, x, y, z), livedIn)) {
                data.workstations[i]++;
                if (BlockRules.isFilledContainer(be)) data.filledContainers[i]++;
            }
            if (BlockRules.shortId(be).equals("end_gateway")) {
                int[] exit = Nbt.pos(be.containsKey("exit_portal") ? be.get("exit_portal") : be.get("ExitPortal"));
                if (exit != null) data.gatewayExits.add(exit);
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
        if (!refs.isEmpty()) data.structures.put(i, refs);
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

    private void countBlocks(Chunk c, int i, List<Piece> pieces) {
        boolean overworld = dimension.id.equals("minecraft:overworld");
        int cobblestone = 0;
        Map<String, Integer> unknown = new HashMap<>();
        for (Chunk.Section s : c.sections()) {
            int n = s.paletteSize();
            boolean[] matters = new boolean[n];
            boolean any = false;
            for (int p = 0; p < n; p++) {
                String id = s.paletteId(p);
                matters[p] = isPortal(id) || id.equals("minecraft:cobblestone") || BlockRules.origin(id, overworld) != BlockRules.Origin.NATURAL;
                any |= matters[p];
            }
            if (!any) continue;
            for (int b = 0; b < 4096; b++) {
                int p = s.paletteIndex(b);
                if (!matters[p]) continue;
                String id = s.paletteId(p);
                if (isPortal(id)) { data.portalBlocks[i]++; continue; }
                if (explained(pieces, id, c.cx * 16 + (b & 15), s.y * 16 + (b >> 8), c.cz * 16 + (b >> 4 & 15))) continue;
                if (id.equals("minecraft:cobblestone")) cobblestone++;
                else if (BlockRules.origin(id, overworld) == BlockRules.Origin.PLACED) data.placedBlocks[i]++;
                else unknown.merge(id, 1, Integer::sum);
            }
        }
        data.placedBlocks[i] += Math.max(0, cobblestone - BlockRules.DUNGEON_COBBLESTONE);
        unknown.forEach((id, count) -> data.unknownBlocks.add(new RegionData.UnknownBlock(i, id, count)));
    }

    private static boolean explained(List<Piece> pieces, String id, int x, int y, int z) {
        for (Piece p : pieces) if (p.explains(id, x, y, z)) return true;
        return false;
    }

    /** Nether portals and activated End portals (strongholds generate a few eyes, never all twelve). */
    private static boolean isPortal(String id) { return id.equals("minecraft:nether_portal") || id.equals("minecraft:end_portal"); }

    private void collectEntity(Object o, int i) {
        if (!(o instanceof Map<?, ?> raw)) return;
        @SuppressWarnings("unchecked") Map<String, Object> entity = (Map<String, Object>) raw;
        int[] at = Nbt.pos(entity.get("Pos"));
        boolean inStructure = at != null && inStructure(piecesOf.getOrDefault(i, List.of()), at[0], at[1], at[2]);
        if (BlockRules.isOwnedMob(entity, inStructure)) data.ownedMobs[i]++;
        else if (BlockRules.isTrader(entity)) data.traders[i]++;
        else if (BlockRules.isPlacedObject(entity, inStructure)) data.placedObjects[i]++;
        NbtList passengers = Nbt.list(entity, "Passengers");
        if (passengers != null) for (Object passenger : passengers) collectEntity(passenger, i);
    }

    // ------------------------------------------------------------------ the map

    private void draw(Chunk c, int i) {
        int[] surface = c.heightmap("WORLD_SURFACE");
        int minY = c.minY(), left = (i & 31) * 16, top = (i >> 5) * 16, fluid = 0;
        for (int lz = 0; lz < 16; lz++)
            for (int lx = 0; lx < 16; lx++) {
                int y = topBlock(c, lx, lz, surface == null ? c.maxY() : Math.min(surface[lz * 16 + lx], c.maxY()));
                int pixel = (top + lz) * TILE + left + lx;
                if (y < minY) { argb[pixel] = VOID; continue; }
                String id = c.block(lx, y, lz);
                int rgb = colors.color(id);
                boolean water = BlockRules.isWaterLike(id);
                if (water) rgb = shade(rgb, 1.1 - Math.min(waterDepth(c, lx, y, lz), 12) * 0.04);
                if (water || id.equals("minecraft:lava")) fluid |= (lz == 0 ? 1 : 0) | (lz == 15 ? 2 : 0) | (lx == 0 ? 4 : 0) | (lx == 15 ? 8 : 0);
                argb[pixel] = 0xFF000000 | rgb;
                height[pixel] = y;
            }
        data.fluidEdges[i] = (byte) fluid;
    }

    /** The y of the block seen from above, starting at {@code y}; below the world when there is none. */
    private int topBlock(Chunk c, int lx, int lz, int y) {
        int minY = c.minY();
        if (dimension.hasCeiling()) { // start in the open air under the bedrock roof
            y = Math.min(y, minY + 110);
            while (y > minY && !BlockRules.isAirLike(c.block(lx, y, lz))) y--;
        }
        for (y = c.skipEmptySections(y); y >= minY; y = c.skipEmptySections(y - 1)) if (!BlockRules.isAirLike(c.block(lx, y, lz))) return y;
        return y;
    }

    private static int waterDepth(Chunk c, int lx, int y, int lz) {
        int depth = 0;
        while (depth < 12 && y - depth - 1 > c.minY() && BlockRules.isWaterLike(c.block(lx, y - depth - 1, lz))) depth++;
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
            out[i] = 0xFF000000 | shade(argb[i], 1 + Math.max(-0.3, Math.min(0.3, (h - north + h - west) * 0.05)));
        }
        return out;
    }

    private static int shade(int rgb, double factor) {
        int r = (int) Math.min(255, (rgb >> 16 & 255) * factor), g = (int) Math.min(255, (rgb >> 8 & 255) * factor), b = (int) Math.min(255, (rgb & 255) * factor);
        return r << 16 | g << 8 | b;
    }
}
