package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.chunk.Chunk;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Where structure pieces are, looked up from their start chunks (which may sit in another region file). Thread-safe. */
final class StructureIndex {
    private final Dimension dimension;
    private final Map<Long, Map<String, List<int[]>>> starts = new ConcurrentHashMap<>();

    StructureIndex(Dimension dimension) { this.dimension = dimension; }

    /** One piece of a structure: its recorded box {x1, y1, z1, x2, y2, z2}. */
    record Piece(String structure, int[] box) {
        /** Structures place blocks a little outside their boxes. */
        private static final int SIDE_REACH = 1, HEIGHT_REACH = 8;

        boolean touchesChunk(int cx, int cz) {
            int x = cx * 16, z = cz * 16;
            return box[0] - SIDE_REACH <= x + 15 && box[3] + SIDE_REACH >= x && box[2] - SIDE_REACH <= z + 15 && box[5] + SIDE_REACH >= z;
        }

        boolean contains(int x, int y, int z) { return inFootprint(x, z) && y >= box[1] - HEIGHT_REACH && y <= box[4] + HEIGHT_REACH; }

        /** Whether this piece explains a block: it is inside, or one of the parts that reach far up or down. */
        boolean explains(String block, int x, int y, int z) { return contains(x, y, z) || inFootprint(x, z) && reachesFar(block); }

        private boolean inFootprint(int x, int z) {
            return x >= box[0] - SIDE_REACH && x <= box[3] + SIDE_REACH && z >= box[2] - SIDE_REACH && z <= box[5] + SIDE_REACH;
        }

        /** Chains up to the cave ceiling, pillars down to the ground, paths laid on the terrain. */
        private boolean reachesFar(String block) {
            if (structure.contains("mineshaft")) return block.endsWith("chain");
            if (structure.contains("village")) return block.equals("minecraft:dirt_path");
            if (structure.contains("fortress")) return block.equals("minecraft:nether_bricks");
            return structure.contains("monument") && block.contains("prismarine");
        }
    }

    /** Piece boxes of {@code structure} started in chunk (cx, cz); empty when unknown. */
    List<int[]> boxes(String structure, int cx, int cz) {
        return starts.computeIfAbsent(ChunkSet.key(cx, cz), k -> load(cx, cz)).getOrDefault(structure, List.of());
    }

    void remember(int cx, int cz, Map<String, List<int[]>> found) { starts.putIfAbsent(ChunkSet.key(cx, cz), found); }

    private Map<String, List<int[]>> load(int cx, int cz) {
        Path path = dimension.regionPath("region", cx >> 5, cz >> 5);
        if (!Files.exists(path)) return Map.of();
        try (RegionFile region = RegionFile.open(path)) {
            Map<String, Object> nbt = region.nbt(ChunkSet.index(cx, cz));
            return nbt == null ? Map.of() : new Chunk(cx, cz, nbt).structureStarts();
        } catch (IOException | RuntimeException e) {
            return Map.of(); // a damaged start chunk: its structure is unknown
        }
    }
}
