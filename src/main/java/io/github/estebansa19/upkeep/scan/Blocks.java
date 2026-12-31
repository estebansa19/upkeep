package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.render.BlockColors;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** What a scan wants to know about every kind of block, worked out once per dimension. Thread-safe. */
final class Blocks {
    /** {@code counts}: worth counting, because the game doesn't place it everywhere. */
    record Block(String id, int color, boolean air, boolean water, boolean lava, boolean portal, boolean cobblestone, boolean placed, boolean counts) {}

    private final BlockColors colors;
    private final boolean overworld;
    private final Map<String, Block> known = new ConcurrentHashMap<>();
    final Block air;

    Blocks(BlockColors colors, boolean overworld) {
        this.colors = colors;
        this.overworld = overworld;
        this.air = of("minecraft:air");
    }

    Block of(String id) {
        Block block = known.get(id);
        if (block == null) known.put(id, block = describe(id));
        return block;
    }

    private Block describe(String id) {
        // Nether portals and activated End portals (strongholds generate a few eyes, never all twelve)
        boolean portal = id.equals("minecraft:nether_portal") || id.equals("minecraft:end_portal"), cobblestone = id.equals("minecraft:cobblestone");
        BlockRules.Origin origin = BlockRules.origin(id, overworld);
        return new Block(id, colors.color(id), BlockRules.isAirLike(id), BlockRules.isWaterLike(id), id.equals("minecraft:lava"), portal, cobblestone,
            origin == BlockRules.Origin.PLACED, portal || cobblestone || origin != BlockRules.Origin.NATURAL);
    }
}
