package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionWriter;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.World;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Builds small fake worlds on disk: chunks of stone with whatever a test needs in them. */
final class TestWorld {
    static final int NEW_VERSION = 5023, OLD_VERSION = 4790; // 26.3 and 26.1.2

    final Path folder;
    private final Map<String, Map<Long, TestChunk>> chunks = new LinkedHashMap<>();
    private final Map<String, Object> level = map("LevelName", "Test World", "DataVersion", NEW_VERSION, "Version", map("Name", "26.3"),
        "SpawnX", 100_000, "SpawnY", 64, "SpawnZ", 100_000); // far away, so it doesn't mark a test's chunks

    TestWorld() throws IOException { this(Files.createDirectories(Tests.folder().resolve("Test World"))); }

    TestWorld(Path folder) { this.folder = folder; }

    TestWorld level(String key, Object value) { level.put(key, value); return this; }

    TestChunk chunk(int cx, int cz) { return chunk("overworld", cx, cz); }

    TestChunk chunk(String dimension, int cx, int cz) {
        return chunks.computeIfAbsent(dimension, k -> new LinkedHashMap<>()).computeIfAbsent(ChunkSet.key(cx, cz), k -> new TestChunk(cx, cz));
    }

    /** Untouched stone chunks from (x1, z1) to (x2, z2). */
    TestWorld land(int x1, int z1, int x2, int z2) {
        for (int x = x1; x <= x2; x++) for (int z = z1; z <= z2; z++) chunk(x, z);
        return this;
    }

    Path dimension(String name) { return folder.resolve("dimensions/minecraft").resolve(name); }

    World write() throws IOException {
        Nbt.writeFileGzip(folder.resolve("level.dat"), map("Data", level));
        writeChunks();
        return World.open(folder);
    }

    void writeChunks() throws IOException {
        for (var dimension : chunks.entrySet())
            for (String kind : List.of("region", "entities")) {
                Map<Long, List<RegionWriter.Entry>> regions = new TreeMap<>();
                for (TestChunk c : dimension.getValue().values()) {
                    RegionFile.RawChunk raw = kind.equals("region") ? c.terrain() : c.entities();
                    if (raw != null) regions.computeIfAbsent(ChunkSet.key(c.cx >> 5, c.cz >> 5), k -> new ArrayList<>()).add(new RegionWriter.Entry(ChunkSet.index(c.cx, c.cz), raw, 1));
                }
                Path dir = Files.createDirectories(dimension(dimension.getKey()).resolve(kind));
                for (var r : regions.entrySet())
                    RegionWriter.write(dir.resolve("r." + ChunkSet.keyX(r.getKey()) + "." + ChunkSet.keyZ(r.getKey()) + ".mca"), ChunkSet.keyX(r.getKey()), ChunkSet.keyZ(r.getKey()), r.getValue());
            }
    }

    WorldScan scan() throws IOException { return new WorldScan(write(), Tests.folder(), BlockColors.builtIn()); }

    /** One chunk. Blocks are added at a height, filling a 16x16 layer row by row. */
    static final class TestChunk {
        final int cx, cz;
        private final Map<Integer, String> blocks = new TreeMap<>(); // (y << 8 | z << 4 | x) -> id
        private final NbtList blockEntities = new NbtList(Nbt.COMPOUND), entities = new NbtList(Nbt.COMPOUND);
        private final Map<String, Object> starts = new LinkedHashMap<>(), references = new LinkedHashMap<>(), extra = new LinkedHashMap<>();
        private int minutes, version = NEW_VERSION;
        private RegionFile.RawChunk replacement;
        private int[] ground; // per column: rock from the bottom of the world up to here

        TestChunk(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
            blocks(256, "minecraft:stone", 60);
        }

        TestChunk blocks(int count, String id, int y) {
            for (int i = 0; i < count; i++) blocks.put((y << 8) + i, id);
            return this;
        }

        /** One block, at its place in the chunk; null for none. */
        TestChunk block(int x, int y, int z, String id) {
            int at = y << 8 | z << 4 | x;
            if (id == null) blocks.remove(at); else blocks.put(at, id);
            return this;
        }

        /** Rock, ores and caves below this height, and the light, biomes and heightmaps the game stores: as much to read as in a real chunk. */
        TestChunk rockBelow(int x, int z, int height) {
            if (ground == null) ground = new int[256];
            ground[z << 4 | x] = height;
            return this;
        }

        /** The highest block of a column. */
        String top(int x, int z) {
            String id = "minecraft:air";
            for (var b : blocks.entrySet()) if ((b.getKey() & 255) == (z << 4 | x)) id = b.getValue();
            return id;
        }

        TestChunk withoutStone() { blocks.clear(); return this; }

        TestChunk minutes(int m) { minutes = m; return this; }
        TestChunk version(int dataVersion) { version = dataVersion; return this; }
        TestChunk with(String key, Object value) { extra.put(key, value); return this; }
        TestChunk markedOld() { return with("blending_data", map("min_section", -4, "max_section", 20)); }

        TestChunk blockEntity(String id, int y, Object... more) {
            Map<String, Object> be = map("id", id, "x", cx * 16 + 5, "y", y, "z", cz * 16 + 5);
            be.putAll(map(more));
            blockEntities.add(be);
            return this;
        }

        TestChunk filledChest(int y) { return blockEntity("minecraft:chest", y, "Items", list(map("id", "minecraft:diamond", "count", 64))); }

        TestChunk entity(String id, Object... more) {
            Map<String, Object> e = map("id", id, "Pos", list(cx * 16 + 5.0, 61.0, cz * 16 + 5.0));
            e.putAll(map(more));
            entities.add(e);
            return this;
        }

        /** A structure starting here, with one piece covering {x1, y1, z1, x2, y2, z2}. */
        TestChunk structure(String id, int... box) {
            starts.put(id, map("id", id, "Children", list(map("BB", box))));
            return partOf(id, cx, cz);
        }

        TestChunk partOf(String id, int startX, int startZ) {
            references.put(id, new long[] { (long) startZ << 32 | startX & 0xffffffffL });
            return this;
        }

        /** Stores these bytes instead of a readable chunk. */
        TestChunk raw(RegionFile.RawChunk chunk) { replacement = chunk; return this; }

        RegionFile.RawChunk terrain() throws IOException {
            if (replacement != null) return replacement;
            Map<Integer, String[]> sections = new TreeMap<>();
            blocks.forEach((at, id) -> sections.computeIfAbsent(at >> 12, k -> new String[4096])[at & 4095] = id);
            if (ground != null) addRock(sections);
            NbtList stored = new NbtList(Nbt.COMPOUND);
            sections.forEach((y, ids) -> stored.add(section(y, ids)));
            if (ground != null) for (Object section : stored) addLightAndBiomes((Map<?, ?>) section);
            Map<String, Object> nbt = map("DataVersion", version, "xPos", cx, "zPos", cz, "yPos", -4, "Status", "minecraft:full", "InhabitedTime", minutes * 1200L,
                "sections", stored, "block_entities", blockEntities, "structures", map("starts", starts, "References", references));
            if (ground != null) nbt.put("Heightmaps", heightmaps());
            nbt.putAll(extra);
            return RegionFile.compress(nbt);
        }

        RegionFile.RawChunk entities() throws IOException {
            return entities.isEmpty() ? null : RegionFile.compress(map("DataVersion", version, "Position", new int[] { cx, cz }, "Entities", entities));
        }

        private static final int BOTTOM = -64;
        private static final String[] ROCKS = { "andesite", "diorite", "granite", "gravel", "dirt", "tuff", "coal_ore", "iron_ore", "copper_ore", "deepslate_iron_ore", "deepslate_redstone_ore", "deepslate_gold_ore" };

        private void addRock(Map<Integer, String[]> sections) {
            for (int column = 0; column < 256; column++)
                for (int y = BOTTOM; y < ground[column]; y++) {
                    String[] ids = sections.computeIfAbsent(y >> 4, k -> new String[4096]);
                    int at = (y & 15) << 8 | column;
                    if (ids[at] == null) ids[at] = rock(cx * 16 + (column & 15), y, cz * 16 + (column >> 4));
                }
        }

        /** Big caves, and small lumps of other rock and ore with uneven edges. */
        private static String rock(int x, int y, int z) {
            if (y < BOTTOM + 5 && random(x, y, z) % 5 >= y - BOTTOM) return "minecraft:bedrock";
            if (random(x + 3 >> 3, y + 2 >> 2, z + 5 >> 3) % 100 < 9) return y < -54 ? "minecraft:lava" : "minecraft:cave_air";
            int lump = random(x + 1 >> 2, y >> 2, z + 2 >> 2) % 100;
            if (lump < ROCKS.length && random(x, y, z) % 3 > 0) return "minecraft:" + ROCKS[lump];
            return y < 0 ? "minecraft:deepslate" : "minecraft:stone";
        }

        private static int random(int x, int y, int z) {
            long h = (x * 0x9E3779B97F4A7C15L ^ y) * 0xBF58476D1CE4E5B9L ^ z;
            h = (h ^ h >>> 30) * 0x94D049BB133111EBL;
            return (int) (h >>> 33);
        }

        @SuppressWarnings("unchecked")
        private void addLightAndBiomes(Map<?, ?> section) {
            int y = (byte) section.get("Y");
            byte[] light = new byte[2048];
            for (int i = 0; i < light.length; i++) light[i] = (byte) (random(cx * 16 + (i & 7) >> 2, y * 16 + (i >> 7), cz * 16 + (i >> 3 & 15) >> 2) % 6 * 17);
            Map<String, Object> all = (Map<String, Object>) section;
            all.put(y < 3 ? "BlockLight" : "SkyLight", light);
            all.put("biomes", map("palette", list("minecraft:plains", "minecraft:forest"), "data", new long[] { random(cx, y, cz) }));
        }

        private Map<String, Object> heightmaps() {
            int[] top = new int[256];
            blocks.forEach((at, id) -> top[at & 255] = Math.max(top[at & 255], (at >> 8) + 1 - BOTTOM));
            for (int i = 0; i < 256; i++) top[i] = Math.max(top[i], ground[i] - BOTTOM);
            long[] packed = new long[37]; // 9 bits per column, 7 columns in each long
            for (int i = 0; i < 256; i++) packed[i / 7] |= (long) top[i] << i % 7 * 9;
            return map("WORLD_SURFACE", packed, "MOTION_BLOCKING", packed, "MOTION_BLOCKING_NO_LEAVES", packed, "OCEAN_FLOOR", packed);
        }

        private static Map<String, Object> section(int y, String[] ids) {
            List<String> names = new ArrayList<>(List.of("minecraft:air"));
            for (String id : ids) if (id != null && !names.contains(id)) names.add(id);
            NbtList palette = new NbtList(Nbt.COMPOUND);
            for (String name : names) palette.add(map("Name", name));
            int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(names.size() - 1)), perLong = 64 / bits;
            long[] data = new long[(4096 + perLong - 1) / perLong];
            for (int i = 0; i < 4096; i++) if (ids[i] != null) data[i / perLong] |= (long) names.indexOf(ids[i]) << i % perLong * bits;
            return map("Y", (byte) y, "block_states", map("palette", palette, "data", data));
        }
    }

    static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) m.put((String) keysAndValues[i], keysAndValues[i + 1]);
        return m;
    }

    static NbtList list(Object... items) {
        NbtList l = new NbtList(items.length == 0 ? Nbt.COMPOUND : Nbt.typeOf(items[0]));
        l.addAll(Arrays.asList(items));
        return l;
    }
}
