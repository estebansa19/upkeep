package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.chunk.Chunk;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.region.RegionWriter;
import io.github.estebansa19.upkeep.web.Json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static io.github.estebansa19.upkeep.TestWorld.list;
import static io.github.estebansa19.upkeep.TestWorld.map;
import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.failure;
import static io.github.estebansa19.upkeep.Tests.same;

/** Minecraft's file formats: NBT, region files, chunk layouts. */
final class FormatTest {
    static void nbtSurvivesARoundTrip() throws Exception {
        Map<String, Object> root = map("b", (byte) 1, "s", (short) 2, "i", 3, "l", 4L, "f", 5f, "d", 6d, "ba", new byte[] { 1, 2 }, "str", "héllo",
            "list", list("a", "b"), "empty", new NbtList(Nbt.COMPOUND), "c", map("x", 1), "ia", new int[] { 7 }, "la", new long[] { 8L });
        Map<String, Object> back = Nbt.read(Nbt.write(root));
        check(Arrays.equals(Nbt.write(root), Nbt.write(back)), "same bytes");
        same("héllo", back.get("str"), "text");
        same(Nbt.COMPOUND, ((NbtList) back.get("empty")).elementType(), "an empty list keeps its type");
    }

    private static RawChunk oversized(int seed) throws Exception {
        byte[] noise = new byte[1_100_000];
        new Random(seed).nextBytes(noise);
        return new RawChunk(RegionFile.NONE, Nbt.write(map("noise", noise)), false);
    }

    private static RawChunk small(int version) throws Exception { return RegionFile.compress(map("DataVersion", version)); }

    static void regionFilesSurviveARoundTrip() throws Exception {
        Path file = Tests.folder().resolve("r.-1.2.mca");
        RegionWriter.write(file, -1, 2, List.of(new RegionWriter.Entry(0, small(10), 1234), new RegionWriter.Entry(7, oversized(1), 99),
            new RegionWriter.Entry(1023, small(11), 5678)));
        check(Files.exists(file.resolveSibling("c.-25.64.mcc")), "a chunk too big for the region gets its own file");
        try (RegionFile region = RegionFile.open(file)) {
            same(3, region.chunkCount(), "chunks");
            same(11, region.nbt(1023).get("DataVersion"), "last chunk");
            same(5678, region.timestamp(1023), "timestamp");
            same(4, region.kilobytes(0), "a small chunk takes one sector");
            same(1_100_000, ((byte[]) region.nbt(7).get("noise")).length, "big chunk");
            check(!region.has(1), "absent chunk");
        }
    }

    static void replacingARegionLeavesNoOldChunkFiles() throws Exception {
        Path file = Tests.folder().resolve("r.0.0.mca");
        RegionWriter.write(file, 0, 0, List.of(new RegionWriter.Entry(3, oversized(2), 1)));
        RegionWriter.replace(file, 0, 0, List.of(new RegionWriter.Entry(3, small(12), 1)));
        check(!Files.exists(file.resolveSibling("c.3.0.mcc")), "the chunk fits in the region now");
        try (RegionFile region = RegionFile.open(file)) { same(12, region.nbt(3).get("DataVersion"), "new content"); }
        RegionWriter.replace(file, 0, 0, List.of());
        check(!Files.exists(file), "a region without chunks is deleted");
    }

    static void readsLz4Chunks() throws Exception {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        lz4Block(s, 0x20, new byte[] { 0x32, 'a', 'b', 'c', 3, 0, 0x10, 'x' }, 10); // "abc", repeat 6 from 3 back, "x"
        lz4Block(s, 0x10, "raw!".getBytes(StandardCharsets.US_ASCII), 4);
        lz4Block(s, 0x10, new byte[0], 0);
        same("abcabcabcxraw!", new String(RegionFile.decompress(new RawChunk(RegionFile.LZ4, s.toByteArray(), false)), StandardCharsets.US_ASCII), "text");
    }

    static void damagedLz4DoesNotAllocateGigabytes() {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        lz4Block(s, 0x20, new byte[] { 0x10, 'a' }, 1 << 30);
        check(failure(() -> RegionFile.decompress(new RawChunk(RegionFile.LZ4, s.toByteArray(), false))).contains("lengths"), "refused");
    }

    private static void lz4Block(ByteArrayOutputStream s, int method, byte[] data, int original) {
        s.writeBytes("LZ4Block".getBytes(StandardCharsets.US_ASCII));
        s.write(method);
        for (int v : new int[] { data.length, original, 0 }) for (int shift = 0; shift < 32; shift += 8) s.write(v >> shift & 255);
        s.writeBytes(data);
    }

    static void readsEveryPaletteStyle() {
        long[] data = new long[256];
        data[0] = 1L | 2L << 4 | 3L << 8;
        Map<String, Object> section = map("Y", (byte) -4, "block_states", map("data", data, "palette", list(map("", "minecraft:air"),
            map("", map("id", "minecraft:stone")), map("id", "minecraft:oak_stairs", "properties", map("facing", "east")), map("Name", "minecraft:glass"))));
        Chunk c = new Chunk(0, 0, map("DataVersion", 5023, "yPos", -4, "Status", "minecraft:full", "sections", list(section)));
        same(List.of("minecraft:stone", "minecraft:oak_stairs", "minecraft:glass", "minecraft:air"),
            List.of(c.block(0, -64, 0), c.block(1, -64, 0), c.block(2, -64, 0), c.block(3, -64, 0)), "blocks");
        same("minecraft:air", c.block(0, 300, 0), "above the stored sections");
        check(c.isFull(), "finished chunk");
    }

    static void readsChunksFromBefore118() {
        long[] spanning = new long[320]; // 5 bits per block, running across longs as before 1.16
        for (int i = 0; i < 4096; i++) {
            int bit = i * 5;
            spanning[bit >> 6] |= 17L << (bit & 63);
            if ((bit & 63) > 59) spanning[(bit >> 6) + 1] |= 17L >> 64 - (bit & 63);
        }
        NbtList palette = new NbtList(Nbt.COMPOUND);
        for (int i = 0; i < 18; i++) palette.add(map("Name", "minecraft:block_" + i));
        Chunk c = new Chunk(0, 0, map("DataVersion", 2230, "Level", map("Status", "full", "Sections", list(map("Y", (byte) 2, "Palette", palette, "BlockStates", spanning)))));
        same("minecraft:block_17", c.block(15, 47, 15), "last block of the section");
        same("minecraft:block_17", c.block(12, 32, 0), "a block stored across two longs");
        check(c.isFull(), "finished chunk");
    }

    static void jsonSurvivesARoundTrip() {
        Map<String, Object> back = Json.object(Json.write(map("a", List.of(1, 2.5, "x\"y\\\n<é"), "b", true, "n", null, "arr", new int[] { 3 })));
        same(List.of(1.0, 2.5, "x\"y\\\n<é"), back.get("a"), "list");
        same(true, back.get("b"), "boolean");
        check(back.containsKey("n") && back.get("n") == null, "null");
        check(failure(() -> Json.parse("[".repeat(500) + "]".repeat(500))).contains("deep"), "endless nesting is refused");
        check(failure(() -> Json.parse("{\"a\":}")).contains("bad JSON"), "broken JSON is refused");
    }
}
