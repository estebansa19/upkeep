package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.job.Parallel;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.render.Png;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static io.github.estebansa19.upkeep.TestWorld.list;
import static io.github.estebansa19.upkeep.TestWorld.map;

/**
 * Makes up a world that looks like somebody played in it: rivers, forests, desert and snow, land explored along a few trips,
 * and builds. For the pictures in the docs, which should never show somebody's real world:
 * {@code SceneryWorld <folder> <name> <seed> [small]}.
 *
 * <p>With a number instead of "small" it is a world for measuring (tools/measure.mjs): that many such lands of about 9,000 chunks next
 * to each other, with rock, ores, caves, light and heightmaps in every chunk, so that reading one takes as long as in a real world.
 */
public final class SceneryWorld {
    private static final int SEA = 62, VIEW = 10; // chunks around the player that the game generates
    private static final int LAND = 8 * 512; // blocks from one land to the next, whole regions
    private static final String OAK = "minecraft:oak_planks", STONE = "minecraft:stone_bricks", COBBLE = "minecraft:cobblestone";

    private final TestWorld world;
    private final long seed;
    private final Random random;
    private final List<int[]> flat = new ArrayList<>(); // {x, z, radius, height} of leveled ground
    private boolean deep;

    private SceneryWorld(Path folder, long seed) throws IOException {
        this.world = new TestWorld(Files.createDirectories(folder));
        this.seed = seed;
        this.random = new Random(seed);
    }

    public static void main(String[] args) throws Exception {
        Path folder = Path.of(args[0]);
        SceneryWorld scenery = new SceneryWorld(folder, Long.parseLong(args[2]));
        if (args.length > 3 && !args[3].equals("small")) scenery.deepLands(Integer.parseInt(args[3]));
        else if (args.length > 3) scenery.small();
        else scenery.large(0, 0);
        scenery.world.level("LevelName", args[1]).level("LastPlayed", System.currentTimeMillis() - 86_400_000L * (Long.parseLong(args[2]) % 40)).write();
        Files.write(folder.resolve("icon.png"), scenery.picture());
    }

    private void small() {
        flat.add(new int[] { 0, 0, 40, 67 });
        explore(0, 0, 60, 20);
        village(0, 0);
        world.level("SpawnX", 8).level("SpawnZ", 8);
    }

    /** This land and {@code count - 1} more around it, each far enough away to have region files of its own. */
    private void deepLands(int count) throws IOException {
        int side = (int) Math.ceil(Math.sqrt(count));
        Parallel.forEach(IntStream.range(1, count).boxed().toList(), i -> {
            SceneryWorld next = new SceneryWorld(world.folder, seed);
            next.deep = true;
            next.large((i % side) * LAND, (i / side) * LAND);
            next.world.writeChunks();
        });
        deep = true;
        large(0, 0);
    }

    private void large(int x, int z) throws IOException {
        for (int[] site : new int[][] { { 0, 0, 74, 68 }, { 640, -150, 40, 70 }, { -520, 250, 14, 72 }, { 300, 560, 34, 67 }, { -640, -420, 26, 69 }, { -1010, 640, 46, 78 }, { 170, -430, 10, 70 } })
            flat.add(new int[] { x + site[0], z + site[1], site[2], site[3] });
        int[][] trips = { { 0, 0, 640, -150 }, { 640, -150, 1240, -420 }, { 0, 0, -520, 250 }, { -520, 250, -1010, 640 }, { 0, 0, 300, 560 }, { 300, 560, 860, 760 }, { 0, 0, 170, -430 }, { 170, -430, -640, -420 }, { -640, -420, -1180, -260 }, { 170, -430, 420, -980 } };
        for (int i = 0; i < 10; i++) explore(x + (int) (260 * Math.cos(i * 0.63)), z + (int) (230 * Math.sin(i * 0.63)), x, z);
        for (int[] t : trips) explore(x + t[0], z + t[1], x + t[2], z + t[3]);
        village(x, z);
        castle(x - 1010, z + 640);
        lighthouse(x + 640, z - 150);
        portal(x - 520, z + 250);
        tradingHall(x + 300, z + 560);
        ranch(x - 640, z - 420);
        stay(x + 860, z + 760, 95); // somebody mined here: time, but nothing placed
        if (x != 0 || z != 0) return;
        world.level("SpawnX", 170).level("SpawnZ", -430);
        nether();
        end();
        Nbt.writeFileGzip(Files.createDirectories(world.folder.resolve("players/data")).resolve("0a1b2c3d-0000-4000-8000-000000000000.dat"), map("Dimension", "minecraft:overworld",
            "Pos", list(4.0, 69.0, 6.0), "respawn", map("dimension", "minecraft:overworld", "pos", new int[] { -12, 69, -14 })));
    }

    // ------------------------------------------------------------------ land

    private void explore(int x1, int z1, int x2, int z2) {
        int steps = Math.max(1, (int) Math.hypot(x2 - x1, z2 - z1) / 48);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps, bend = Math.sin(t * Math.PI) * 110 * noise(x1 + z2, z1 - x2, 300, 9);
            int cx = (int) (x1 + (x2 - x1) * t + bend) >> 4, cz = (int) (z1 + (z2 - z1) * t - bend) >> 4;
            for (int dx = -VIEW; dx <= VIEW; dx++)
                for (int dz = -VIEW; dz <= VIEW; dz++) if (dx * dx + dz * dz <= VIEW * VIEW + 4) land(cx + dx, cz + dz);
        }
    }

    private void land(int cx, int cz) {
        if (!explored.add((long) cx << 32 | cz & 0xffffffffL)) return;
        TestWorld.TestChunk chunk = world.chunk(cx, cz).withoutStone().version(TestWorld.OLD_VERSION);
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) column(chunk, x, z, cx * 16 + x, cz * 16 + z);
        for (int i = 0; i < 9; i++) tree(cx * 16 + 2 + random.nextInt(12), cz * 16 + 2 + random.nextInt(12));
    }

    private final java.util.Set<Long> explored = new java.util.HashSet<>();

    private void column(TestWorld.TestChunk chunk, int x, int z, int bx, int bz) {
        int h = height(bx, bz);
        if (deep) chunk.rockBelow(x, z, h);
        for (int y = Math.max(SEA + 1, h + 1); y <= SEA; y++) chunk.block(x, y, z, null);
        if (h < SEA) {
            chunk.block(x, h, z, h > SEA - 5 ? "minecraft:sand" : "minecraft:gravel");
            for (int y = h + 1; y <= SEA; y++) chunk.block(x, y, z, "minecraft:water");
        } else chunk.block(x, h, z, ground(bx, bz, h));
    }

    private int height(int x, int z) {
        double hills = noise(x, z, 420, 1) * 0.62 + noise(x, z, 130, 2) * 0.27 + noise(x, z, 34, 3) * 0.11;
        double river = Math.abs(noise(x, z, 520, 4) - 0.5) * 2; // 0 in the middle of a river
        double h = 52 + hills * 38 + Math.max(0, hills - 0.62) * 130;
        h = h - Math.max(0, 0.09 - river) * 220;
        for (int[] f : flat) {
            double near = Math.clamp(1.6 - Math.hypot(x - f[0], z - f[1]) / f[2], 0, 1);
            h += (f[3] - h) * near * near * (3 - 2 * near);
        }
        return (int) Math.round(Math.max(44, h));
    }

    private double warmth(int x, int z) { return noise(x, z, 760, 5) + (noise(x, z, 60, 6) - 0.5) * 0.06; }

    private String ground(int x, int z, int h) {
        double warm = warmth(x, z);
        if (h <= SEA + 1) return "minecraft:sand";
        if (h > 100 || (h > 88 && warm < 0.5)) return h > 104 || warm < 0.42 ? "minecraft:snow_block" : "minecraft:stone";
        if (warm > 0.72) return h > 82 ? "minecraft:terracotta" : "minecraft:sand";
        if (warm < 0.27) return "minecraft:snow_block";
        return noise(x, z, 9, 7) > 0.83 ? "minecraft:coarse_dirt" : "minecraft:grass_block";
    }

    private void tree(int x, int z) {
        int h = height(x, z);
        double warm = warmth(x, z), forest = noise(x, z, 170, 8);
        if (h <= SEA + 1 || h > 96 || warm > 0.71 || forest < 0.42 + random.nextDouble() * 0.2) return;
        for (int[] f : flat) if (Math.hypot(x - f[0], z - f[1]) < f[2]) return;
        String leaves = warm < 0.42 ? "minecraft:spruce_leaves" : forest > 0.68 ? "minecraft:dark_oak_leaves" : random.nextInt(5) == 0 ? "minecraft:birch_leaves" : "minecraft:oak_leaves";
        int reach = warm < 0.42 ? 2 : 2 + random.nextInt(2);
        for (int dx = -reach; dx <= reach; dx++)
            for (int dz = -reach; dz <= reach; dz++) {
                double away = Math.hypot(dx, dz);
                if (away <= reach + 0.2) put(x + dx, h + 7 - (int) (away * (warm < 0.42 ? 2 : 1)), z + dz, leaves);
            }
    }

    /** Smooth noise from 0 to 1. */
    private double noise(int x, int z, int scale, int layer) {
        double fx = (double) x / scale, fz = (double) z / scale;
        int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
        double tx = smooth(fx - ix), tz = smooth(fz - iz);
        double top = corner(ix, iz, layer) * (1 - tx) + corner(ix + 1, iz, layer) * tx, bottom = corner(ix, iz + 1, layer) * (1 - tx) + corner(ix + 1, iz + 1, layer) * tx;
        return top * (1 - tz) + bottom * tz;
    }

    private static double smooth(double t) { return t * t * (3 - 2 * t); }

    private double corner(int x, int z, int layer) {
        long h = seed;
        for (long part : new long[] { x, z, layer }) {
            h = (h + part) * 0x9E3779B97F4A7C15L;
            h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
            h ^= h >>> 27;
        }
        return (h >>> 40) / (double) 0xffffff;
    }

    // ------------------------------------------------------------------ builds

    private void put(int x, int y, int z, String id) {
        if (explored.contains((long) (x >> 4) << 32 | (z >> 4) & 0xffffffffL)) world.chunk(x >> 4, z >> 4).block(x & 15, y, z & 15, id);
    }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, String id) {
        for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) put(x, y, z, id);
    }

    private void stay(int x, int z, int minutes) {
        for (int cx = -6; cx <= 6; cx++)
            for (int cz = -6; cz <= 6; cz++) {
                double near = 1 - Math.hypot(cx, cz) / 7;
                if (near > 0 && explored.contains((long) ((x >> 4) + cx) << 32 | ((z >> 4) + cz) & 0xffffffffL)) world.chunk((x >> 4) + cx, (z >> 4) + cz).minutes((int) (minutes * near * near));
            }
    }

    /** Walls and a roof with its ridge along the longer side. */
    private void house(int x, int z, int width, int depth, String walls, String roof) {
        int h = height(x + width / 2, z + depth / 2);
        fill(x, h + 1, z, x + width, h + 4, z + depth, walls);
        boolean alongX = width >= depth;
        for (int dx = -1; dx <= width + 1; dx++)
            for (int dz = -1; dz <= depth + 1; dz++) {
                int up = alongX ? Math.min(dz + 1, depth + 1 - dz) : Math.min(dx + 1, width + 1 - dx);
                put(x + dx, h + 5 + up, z + dz, roof);
            }
    }

    private void way(int x1, int z1, int x2, int z2, String id) {
        int steps = Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1));
        for (int i = 0; i <= steps; i++)
            for (int side = 0; side < 3; side++) {
                int x = x1 + (x2 - x1) * i / steps + (Math.abs(x2 - x1) < Math.abs(z2 - z1) ? side : 0), z = z1 + (z2 - z1) * i / steps + (Math.abs(x2 - x1) < Math.abs(z2 - z1) ? 0 : side);
                put(x, height(x, z), z, id);
            }
    }

    private void field(int x, int z, String crop) {
        int h = height(x + 7, z + 5);
        fill(x - 1, h, z - 1, x + 14, h, z + 10, "minecraft:oak_log");
        for (int dx = 0; dx < 14; dx++)
            for (int dz = 0; dz < 10; dz++) {
                put(x + dx, h, z + dz, dx % 5 == 4 ? "minecraft:water" : "minecraft:farmland");
                if (dx % 5 != 4) put(x + dx, h + 1, z + dz, crop);
            }
    }

    private void village(int x, int z) {
        house(x - 20, z - 20, 17, 11, OAK, "minecraft:dark_oak_stairs");
        house(x + 8, z - 26, 9, 13, STONE, "minecraft:deepslate_tile_stairs");
        house(x - 38, z + 6, 11, 8, OAK, "minecraft:brick_stairs");
        house(x + 24, z + 4, 13, 9, COBBLE, "minecraft:brick_stairs");
        house(x - 8, z + 24, 9, 9, OAK, "minecraft:dark_oak_stairs");
        way(x - 34, z, x + 40, z, "minecraft:stone_bricks");
        way(x, z - 38, x, z + 44, "minecraft:stone_bricks");
        field(x + 12, z + 20, "minecraft:wheat");
        field(x + 30, z + 20, "minecraft:carrots");
        field(x - 34, z + 24, "minecraft:wheat");
        for (int i = 0; i < 36; i++) world.chunk((x + 10) >> 4, (z - 20) >> 4).filledChest(70);
        stay(x, z, 3100);
    }

    private void castle(int x, int z) {
        int h = height(x, z);
        fill(x - 26, h + 1, z - 20, x + 26, h + 9, z + 20, STONE);
        fill(x - 23, h + 1, z - 17, x + 23, h + 9, z + 17, null);
        fill(x - 23, h, z - 17, x + 23, h, z + 17, "minecraft:polished_andesite");
        for (int sx : new int[] { -28, 21 }) for (int sz : new int[] { -22, 15 }) fill(x + sx, h + 1, z + sz, x + sx + 7, h + 15, z + sz + 7, "minecraft:deepslate_bricks");
        house(x - 11, z - 12, 22, 14, STONE, "minecraft:dark_prismarine_stairs");
        stay(x, z, 760);
    }

    private void lighthouse(int x, int z) {
        int h = height(x, z);
        for (int dx = -7; dx <= 7; dx++)
            for (int dz = -7; dz <= 7; dz++) {
                double away = Math.hypot(dx, dz);
                if (away <= 7.3) put(x + dx, h + 1, z + dz, COBBLE);
                if (away <= 4.4) fill(x + dx, h + 2, z + dz, x + dx, h + 24 - (int) away, z + dz, away > 2.5 ? "minecraft:white_concrete" : "minecraft:red_concrete");
            }
        house(x + 12, z + 6, 10, 7, OAK, "minecraft:spruce_stairs");
        way(x + 2, z + 8, x + 12, z + 12, "minecraft:gravel");
        stay(x, z, 240);
    }

    private void portal(int x, int z) {
        int h = height(x, z);
        fill(x - 3, h, z - 3, x + 4, h, z + 3, "minecraft:blackstone");
        fill(x - 1, h + 1, z, x + 2, h + 5, z, "minecraft:obsidian");
        fill(x, h + 2, z, x + 1, h + 4, z, "minecraft:nether_portal");
        stay(x, z, 60);
    }

    private void tradingHall(int x, int z) {
        house(x - 18, z - 7, 36, 13, "minecraft:birch_planks", "minecraft:spruce_stairs");
        field(x - 14, z + 14, "minecraft:potatoes");
        for (int i = 0; i < 14; i++) world.chunk((x >> 4) - i % 2, z >> 4).entity("minecraft:villager", "Health", 20f, "Xp", 250, "VillagerData", map("profession", "minecraft:librarian", "level", 5));
        stay(x, z, 520);
    }

    private void ranch(int x, int z) {
        int h = height(x, z);
        for (int i = 0; i <= 28; i++) for (int[] at : new int[][] { { i - 14, -10 }, { i - 14, 10 }, { -14, Math.min(i, 20) - 10 }, { 14, Math.min(i, 20) - 10 } }) put(x + at[0], h + 1, z + at[1], "minecraft:oak_fence");
        for (String name : List.of("Biscuit", "Clover", "Pepper")) world.chunk(x >> 4, z >> 4).entity("minecraft:horse", "Health", 24f, "CustomName", name);
        world.chunk(x >> 4, z >> 4).entity("minecraft:cat", "Health", 10f, "CustomName", "Mochi");
        stay(x, z, 110);
    }

    // ------------------------------------------------------------------ the other dimensions

    private void nether() {
        for (int cx = -13; cx <= 12; cx++)
            for (int cz = -11; cz <= 12; cz++) {
                if (Math.hypot(cx + 1, cz) > 10.5 + 3 * noise(cx * 16, cz * 16, 60, 11)) continue;
                TestWorld.TestChunk chunk = world.chunk("the_nether", cx, cz).withoutStone().version(TestWorld.OLD_VERSION);
                for (int x = 0; x < 16; x++)
                    for (int z = 0; z < 16; z++) {
                        double n = noise(cx * 16 + x, cz * 16 + z, 70, 12), b = noise(cx * 16 + x, cz * 16 + z, 150, 13);
                        chunk.block(x, 32 + (int) (Math.max(0, n - 0.35) * 40), z, n < 0.35 ? "minecraft:lava" : b > 0.6 ? "minecraft:crimson_nylium" : b < 0.35 ? "minecraft:soul_sand" : "minecraft:netherrack");
                    }
            }
        world.chunk("the_nether", -4, 2).blocks(8, "minecraft:nether_portal", 60).minutes(40);
    }

    private void end() {
        for (int cx = -7; cx <= 6; cx++)
            for (int cz = -7; cz <= 6; cz++) {
                TestWorld.TestChunk chunk = world.chunk("the_end", cx, cz).withoutStone().version(TestWorld.OLD_VERSION);
                for (int x = 0; x < 16; x++)
                    for (int z = 0; z < 16; z++) {
                        double away = Math.hypot(cx * 16 + x, cz * 16 + z) + 26 * noise(cx * 16 + x, cz * 16 + z, 26, 14);
                        if (away < 104) chunk.block(x, 60 - (int) (away / 14), z, "minecraft:end_stone");
                    }
            }
        for (int i = 0; i < 10; i++) {
            int x = (int) (43 * Math.cos(i * Math.PI / 5)), z = (int) (43 * Math.sin(i * Math.PI / 5));
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) world.chunk("the_end", (x + dx) >> 4, (z + dz) >> 4).block((x + dx) & 15, 76 + i * 3, (z + dz) & 15, "minecraft:obsidian");
        }
    }

    // ------------------------------------------------------------------ the picture of the world

    private byte[] picture() {
        BlockColors colors = BlockColors.builtIn();
        int[] argb = new int[64 * 64];
        for (int i = 0; i < argb.length; i++) argb[i] = 0xFF000000 | colors.color(world.chunk(i % 64 - 32 >> 4, i / 64 - 32 >> 4).top(i % 64 - 32 & 15, i / 64 - 32 & 15));
        return Png.encode(new Png.Image(64, 64, argb));
    }
}
