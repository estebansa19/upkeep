package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.render.Png;
import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.RegionData;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;

import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.estebansa19.upkeep.TestWorld.list;
import static io.github.estebansa19.upkeep.TestWorld.map;
import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** Telling somebody's work from what the game generates. */
final class ScanTest {
    /** The chunks of the Overworld that look like somebody's work. */
    private static ChunkSet work(TestWorld w) throws Exception { return facts(w, "overworld").work(); }

    private static DimensionFacts facts(TestWorld w, String dimension) throws Exception {
        try (WorldScan scan = w.scan()) { return scan.facts(scan.world.dimension(dimension)); }
    }

    static void naturalPlantsAreNotBuilds() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).blocks(60, "minecraft:moss_carpet", 61);
        w.chunk(2, 0).blocks(60, "minecraft:pale_moss_carpet", 61);
        w.chunk(4, 0).blocks(60, "minecraft:white_carpet", 61);
        same(ChunkSet.of(4, 0), work(w), "only the wool carpet was placed");
    }

    static void anythingTheGameNeverGeneratesIsWork() throws Exception {
        TestWorld w = new TestWorld();
        String[] placed = { "deepslate_tiles", "deepslate_bricks", "stripped_oak_log", "smooth_quartz", "waxed_cut_copper", "cut_sandstone", "polished_deepslate", "blue_terracotta", "glowstone" };
        ChunkSet expected = new ChunkSet();
        for (int i = 0; i < placed.length; i++) {
            w.chunk(i * 2, 0).blocks(20, "minecraft:" + placed[i], 61);
            expected.add(i * 2, 0);
        }
        w.chunk(0, 5).blocks(200, "minecraft:oak_log", 61).blocks(200, "minecraft:brown_terracotta", 62).blocks(30, "minecraft:sculk", 63);
        w.chunk(2, 5).blocks(5, "minecraft:torch", 61);
        same(expected, work(w), "natural blocks and a few torches don't count");
    }

    static void cobblestoneCountsOnceItIsMoreThanADungeon() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).blocks(250, "minecraft:cobblestone", 61);
        w.chunk(3, 0).blocks(256, "minecraft:cobblestone", 61).blocks(100, "minecraft:cobblestone", 62);
        same(ChunkSet.of(3, 0), work(w), "a dungeon is not a tower");
    }

    static void structuresAreNotWork() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).structure("minecraft:village_plains", 0, 60, 0, 31, 70, 15).blocks(100, "minecraft:oak_planks", 62).blockEntity("minecraft:bed", 62);
        w.chunk(1, 0).partOf("minecraft:village_plains", 0, 0).blocks(100, "minecraft:oak_planks", 62).blocks(20, "minecraft:dirt_path", 90);
        w.chunk(5, 0).structure("minecraft:mineshaft", 80, 20, 0, 95, 26, 15).blocks(40, "minecraft:oak_fence", 24).blocks(40, "minecraft:iron_chain", 61);
        w.chunk(8, 0).structure("minecraft:ancient_city", 128, 60, 0, 143, 90, 15).blockEntity("minecraft:comparator", 62);
        same(new ChunkSet(), work(w), "village houses, mineshaft chains, ancient city wiring");
    }

    static void aBaseAboveAStructureIsWork() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).structure("minecraft:trial_chambers", 0, 10, 0, 15, 30, 15).blocks(100, "minecraft:oak_planks", 61);
        w.chunk(3, 0).structure("minecraft:trial_chambers", 48, 10, 0, 63, 30, 15).filledChest(61);
        same(ChunkSet.of(0, 0, 3, 0), work(w), "the chambers are 30 blocks further down");
    }

    static void chestsInAVillageCountWhereSomebodyLives() throws Exception {
        TestWorld w = new TestWorld();
        int[] house = { 0, 60, 0, 15, 70, 15 };
        w.chunk(0, 0).structure("minecraft:village_plains", house).filledChest(61).minutes(45);
        w.chunk(3, 0).structure("minecraft:village_plains", 48, 60, 0, 63, 70, 15).filledChest(61).minutes(3);
        w.chunk(6, 0).structure("minecraft:trial_chambers", 96, 60, 0, 111, 70, 15).blockEntity("minecraft:dispenser", 61, "Items", list(map("id", "minecraft:arrow"))).minutes(45);
        same(ChunkSet.of(0, 0), work(w), "not a loot chest somebody opened on the way, nor a trap that comes filled");
    }

    static void unopenedLootIsNotWork() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).blockEntity("minecraft:chest", 61, "LootTable", "minecraft:chests/simple_dungeon");
        w.chunk(3, 0).filledChest(61);
        w.chunk(6, 0).blockEntity("minecraft:sign", 61, "front_text", map("messages", list("\"\"", "\"\"")));
        w.chunk(9, 0).blockEntity("minecraft:sign", 61, "front_text", map("messages", list("\"Home\"", "\"\"")));
        same(ChunkSet.of(3, 0, 9, 0), work(w), "filled chest and written sign");
    }

    static void ownedAnimalsAreWorkButArrowsAreNot() throws Exception {
        int[] owner = { 1, 2, 3, 4 };
        TestWorld w = new TestWorld();
        w.chunk(0, 0).entity("minecraft:wolf", "Health", 8f, "Owner", owner);
        w.chunk(3, 0).entity("minecraft:arrow", "Owner", owner).entity("minecraft:cow", "Health", 10f);
        w.chunk(6, 0).entity("minecraft:villager", "Health", 20f, "Xp", 12);
        w.chunk(9, 0).entity("minecraft:villager", "Health", 20f, "Xp", 0, "VillagerData", map("level", 1));
        w.chunk(12, 0).entity("minecraft:happy_ghast", "Health", 20f, "equipment", map("body", map("id", "minecraft:white_harness")));
        same(ChunkSet.of(0, 0, 6, 0, 12, 0), work(w), "tamed wolf, villager with trades, harnessed ghast");
    }

    static void unknownBlocksAreJudgedByWhereTheyAre() throws Exception {
        TestWorld w = new TestWorld();
        for (int x = 0; x < 8; x++) w.chunk(x * 2, 0).blocks(20, "somemod:pink_ore", 50); // in land nobody visited: natural
        w.chunk(20, 0).blocks(20, "somemod:pink_ore", 50).minutes(90);
        w.chunk(24, 0).blocks(20, "create:andesite_casing", 61).minutes(90);
        same(ChunkSet.of(24, 0), work(w), "only the machine");
    }

    static void playersBedsAndSpawnAreKept() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 12, 0).level("SpawnX", 8).level("SpawnZ", 8);
        Path players = Files.createDirectories(w.folder.resolve("players/data"));
        io.github.estebansa19.upkeep.nbt.Nbt.writeFileGzip(players.resolve("a.dat"), map("Dimension", "minecraft:overworld", "Pos", list(100.0, 64.0, 8.0),
            "respawn", map("dimension", "minecraft:overworld", "pos", new int[] { 180, 64, 8 })));
        Files.writeString(players.resolve("b.dat"), "damaged");
        same(ChunkSet.of(0, 0, 1, 0, 5, 0, 6, 0, 7, 0, 10, 0, 11, 0, 12, 0), work(w), "and the chunks around them");
    }

    static void farmsKeepTheStartOfTheirStructure() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).structure("minecraft:monument", 0, 39, 0, 57, 61, 57);
        w.chunk(3, 3).partOf("minecraft:monument", 0, 0).blocks(60, "minecraft:glass", 100);
        same(ChunkSet.of(0, 0, 3, 3), work(w), "guardians only spawn while the start chunk is there");
    }

    static void theMainEndIslandAndUsedGatewaysAreKept() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk("the_end", 0, 0);
        w.chunk("the_end", 60, 0).blockEntity("minecraft:end_gateway", 75, "exit_portal", new int[] { 1608, 70, 8 });
        w.chunk("the_end", 100, 0);
        w.chunk("the_end", 200, 0);
        same(ChunkSet.of(0, 0, 100, 0), facts(w, "the_end").work(), "but not other islands");
    }

    static void damagedChunksDoNotStopTheScan() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).raw(new RawChunk(RegionFile.ZLIB, new byte[] { 1, 2, 3 }, false));
        w.chunk(1, 0).filledChest(61);
        DimensionFacts f = facts(w, "overworld");
        same(RegionData.DAMAGED, f.region(0, 0).state[0], "damaged");
        same(ChunkSet.of(1, 0), f.work(), "the chunk next to it is fine");
    }

    static void factsComeFromTheCacheUntilTheWorldChanges() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).filledChest(100).structure("minecraft:monument", 0, 39, 0, 57, 61, 57);
        Path cache = Tests.folder();
        long firstStamp;
        try (WorldScan scan = new WorldScan(w.write(), cache, BlockColors.builtIn())) { firstStamp = scan.facts(scan.world.dimension("overworld")).regions.get(0).stamp; }
        try (WorldScan scan = new WorldScan(w.write(), cache, BlockColors.builtIn())) {
            RegionData cached = scan.facts(scan.world.dimension("overworld")).regions.get(0);
            same(1, cached.filledContainers[0], "facts");
            same("minecraft:monument", cached.structures.get(0).get(0).structure(), "structures");
            check(!scan.refresh() || firstStamp != cached.stamp, "nothing to read again");
            w.chunk(5, 0).filledChest(61);
            w.write();
            check(scan.refresh(), "a new chunk is noticed");
            same(ChunkSet.of(0, 0, 5, 0), scan.facts(scan.world.dimension("overworld")).work(), "and read");
        }
    }

    /** The cache of the Overworld, after a scan of a world with something in two regions. */
    private static Path cacheOf(TestWorld w) throws Exception {
        w.chunk(0, 0).filledChest(100);
        w.chunk(40, 0).filledChest(100);
        Path cache = Tests.folder();
        try (WorldScan scan = new WorldScan(w.write(), cache, BlockColors.builtIn())) { scan.facts(scan.world.dimension("overworld")); }
        return cache.resolve("overworld").resolve("regions.dat");
    }

    /** What a scan with this cache finds: the chunks that exist, and the chests in each region. */
    private static List<Object> found(TestWorld w, Path cache) throws Exception {
        try (WorldScan scan = new WorldScan(World.open(w.folder), cache.getParent().getParent(), BlockColors.builtIn())) {
            DimensionFacts facts = scan.facts(scan.world.dimension("overworld"));
            return List.of(facts.existing, facts.regions.stream().map(r -> r.filledContainers[0] + r.filledContainers[8]).toList());
        }
    }

    static void aDamagedCacheIsReadAsFarAsItGoes() throws Exception {
        TestWorld w = new TestWorld();
        Path cache = cacheOf(w);
        byte[] whole = Files.readAllBytes(cache);
        List<Object> whatIsThere = List.of(ChunkSet.of(0, 0, 40, 0), List.of(1, 1));
        for (int length : new int[] { 0, 5, 8, 12, whole.length / 2, whole.length - 1 }) {
            Files.write(cache, Arrays.copyOf(whole, length));
            same(whatIsThere, found(w, cache), "cut off after " + length + " bytes");
            same(whatIsThere, found(w, cache), "and repaired after " + length + " bytes");
        }
        for (int at : new int[] { 0, 9, 13, 200, whole.length - 3 }) {
            byte[] wrong = whole.clone();
            wrong[at] ^= 0x55;
            Files.write(cache, wrong);
            same(whatIsThere, found(w, cache), "a wrong byte at " + at);
        }
    }

    static void aFullDiskDoesNotHideBuilds() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(3, 3).filledChest(61);
        Path cache = Files.writeString(w.folder.resolveSibling("no-folder"), "nothing can be written below a file");
        try (WorldScan scan = new WorldScan(w.write(), cache, BlockColors.builtIn())) {
            DimensionFacts facts = scan.facts(scan.world.dimension("overworld"));
            same(ChunkSet.of(3, 3), facts.work(), "the chest is found");
            same(0, facts.damaged().length, "nothing is damaged");
        }
    }

    static void outdatedEntriesDoNotFillTheDisk() throws Exception {
        TestWorld w = new TestWorld();
        Path cache = cacheOf(w);
        byte[] whole = Files.readAllBytes(cache), entries = Arrays.copyOfRange(whole, 8, whole.length);
        List<Object> before = found(w, cache);
        try (OutputStream out = Files.newOutputStream(cache, StandardOpenOption.APPEND)) { for (int written = 0; written < 5 << 20; written += entries.length) out.write(entries); }
        same(before, found(w, cache), "the same as before");
        same((long) whole.length, Files.size(cache), "only the last entry about each region stays");
    }

    static void placesAreKnownBeforeTheWholeWorldIsRead() throws Exception {
        TestWorld w = new TestWorld();
        int regions = Runtime.getRuntime().availableProcessors() + 1; // every thread can have finished one when the first of them says so
        for (int i = 0; i < regions; i++) w.chunk(i * 32, 0).filledChest(100);
        AtomicReference<WorldScan> scan = new AtomicReference<>();
        AtomicReference<ChunkSet> early = new AtomicReference<>();
        Signal changed = new Signal() {
            @Override
            public synchronized void ring() {
                Dimension d = scan.get().world.dimension("overworld");
                if (early.get() == null && scan.get().progress(d).done() > 0) early.set(scan.get().factsSoFar(d).work());
            }
        };
        scan.set(new WorldScan(w.write(), Tests.folder(), BlockColors.builtIn(), changed));
        try (WorldScan all = scan.get()) {
            same(regions, all.facts(all.world.dimension("overworld")).work().size(), "every chest in the end");
            check(!early.get().isEmpty() && early.get().size() < regions, "some of them before: " + early.get().size() + " of " + regions);
        }
    }

    static void mapTilesShowTheSurface() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0).blocks(256, "minecraft:water", 61);
        w.chunk(1, 0);
        w.chunk(2, 0).withoutStone();
        try (WorldScan scan = w.scan()) {
            int[] sizes = { 512, 128, 32 };
            int[] smallest = scan.facts(scan.world.dimension("overworld")).regions.get(0).colors.clone();
            for (int i = 0; i < 1024; i++) smallest[i] = smallest[i] >>> 8 | smallest[i] << 24;
            for (int level = 0; level < 3; level++) {
                Png.Image tile = level == 2 ? new Png.Image(32, 32, smallest) : Png.decode(Files.readAllBytes(scan.tile(scan.world.dimension("overworld"), 0, 0, level)));
                same(sizes[level], tile.width(), "size");
                int water = tile.argb()[0], stone = tile.argb()[sizes[level] / 32 + 0];
                check((water & 255) > (water >> 16 & 255), "water is blue: " + Integer.toHexString(water));
                same(stone >> 16 & 255, stone >> 8 & 255, "stone is gray");
                same(0, tile.argb()[sizes[level] - 1] >>> 24, "land that was never generated is transparent");
                same(0, tile.argb()[sizes[level] / 32 * 2] >>> 24, "and so is a chunk without blocks");
            }
        }
    }

    static void anOpenWorldIsNoticedWithoutTouchingIt() throws Exception {
        TestWorld w = new TestWorld();
        w.chunk(0, 0);
        var world = w.write();
        Path lock = Files.writeString(w.folder.resolve("session.lock"), "x");
        check(!world.isLocked(), "nobody plays");
        try (FileChannel game = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            game.lock();
            check(world.isLocked(), "the game holds it");
        }
        check(lock.toFile().setReadOnly(), "read-only copy");
        check(!world.isLocked(), "reading is enough to tell");
        same(List.of("overworld"), world.dimensions.stream().map(d -> d.key()).toList(), "dimensions");
    }
}
