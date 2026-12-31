package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.create.WorldCopy;
import io.github.estebansa19.upkeep.job.Job;
import io.github.estebansa19.upkeep.job.Parallel;
import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.World;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.failure;
import static io.github.estebansa19.upkeep.Tests.same;

/** Writing the new world. */
final class WorldCopyTest {
    private static WorldCopy.Options options(World w, boolean sharp, ChunkSet keep) {
        String name = WorldCopy.freeName(w.dir.getParent(), w.levelName);
        return new WorldCopy.Options(w.dir.resolveSibling(name), name, Map.of("overworld", keep), sharp, null);
    }

    private static ChunkSet chunksIn(Path world, String kind) throws Exception {
        ChunkSet found = new ChunkSet();
        for (Path file : RegionFile.list(world.resolve("dimensions/minecraft/overworld").resolve(kind)))
            try (RegionFile r = RegionFile.open(file)) { for (int i = 0; i < 1024; i++) if (r.has(i)) found.add(r.cx(i), r.cz(i)); }
        return found;
    }

    private static Map<String, Object> chunk(Path world, int cx, int cz) throws Exception {
        try (RegionFile r = RegionFile.open(world.resolve("dimensions/minecraft/overworld/region/r." + (cx >> 5) + "." + (cz >> 5) + ".mca"))) { return r.nbt(ChunkSet.index(cx, cz)); }
    }

    static void onlyKeptChunksAreWritten() throws Exception {
        TestWorld t = new TestWorld().land(-3, 0, 40, 2);
        t.chunk(-1, 1).entity("minecraft:cat", "CustomName", "Mochi");
        t.chunk(5, 1).entity("minecraft:cow");
        t.chunk("the_nether", 7, 7);
        World w = t.write();
        Files.writeString(w.dir.resolve("icon.png"), "icon");
        Files.writeString(w.dir.resolve("session.lock"), "x");
        ChunkSet keep = ChunkSet.of(-1, 1, 33, 0);
        WorldCopy.Result r = WorldCopy.run(w, options(w, false, keep), new Job());
        check(r.verified(), "verified: " + r.problems());
        same("Test World (regenerated)", r.output().getFileName().toString(), "folder");
        same(keep, chunksIn(r.output(), "region"), "terrain");
        same(ChunkSet.of(-1, 1), chunksIn(r.output(), "entities"), "animals follow the land");
        same(2, r.keptChunks(), "kept");
        same(44 * 3 - 2, r.removedChunks(), "removed");
        same("Test World (regenerated)", Nbt.string(Nbt.compound(Nbt.readFile(r.output().resolve("level.dat")), "Data"), "LevelName"), "name in the game's list");
        check(Files.exists(r.output().resolve("icon.png")) && !Files.exists(r.output().resolve("session.lock")), "other files");
        check(Files.exists(r.output().resolve("dimensions/minecraft/the_nether/region/r.0.0.mca")), "the Nether is copied as it is");
        same(44 * 3, chunksIn(w.dir, "region").size(), "the original still has everything");
        same("Test World (regenerated 2)", WorldCopy.freeName(w.dir.getParent(), "Test World"), "next free name");
        same("Test World (regenerated 2)", WorldCopy.freeName(w.dir.getParent(), "Test World (regenerated)"), "a copy of the copy");
    }

    /** Chunks in any order, with gaps, too large for the region file, in a file that ends early, and damaged. */
    static void chunksAreCopiedAsTheyAreStored() throws Exception {
        World w = new TestWorld().land(0, 0, 5, 0).write();
        Path file = w.dimension("overworld").folder("region").resolve("r.0.0.mca");
        byte[] random = new byte[3 * 4096];
        new java.util.Random(5).nextBytes(random);
        ByteBuffer region = ByteBuffer.allocate(20 * 4096 + 9);
        int[][] stored = { { 9, 3, 9000 }, { 4, 1, 100 }, { 5, 2, 8000 }, { 20, 1, 4 }, { 12, 1, 5000 } }; // sector, sectors, length: the fourth ends with the file, the fifth can't be right
        for (int i = 0; i < stored.length; i++) {
            region.putInt(i * 4, stored[i][0] << 8 | stored[i][1]).putInt(4096 + i * 4, 1000 + i);
            region.putInt(stored[i][0] * 4096, stored[i][2]).put(stored[i][0] * 4096 + 4, (byte) RegionFile.ZLIB);
            region.put(stored[i][0] * 4096 + 5, random, i, Math.min(stored[i][2] - 1, region.capacity() - stored[i][0] * 4096 - 5));
        }
        region.putInt(5 * 4, 15 << 8 | 1).putInt(15 * 4096, 1).put(15 * 4096 + 4, (byte) (RegionFile.ZLIB | RegionFile.EXTERNAL_FLAG));
        Files.write(file, region.array());
        Files.write(file.resolveSibling("c.5.0.mcc"), new byte[2 << 20]);
        for (boolean sharp : new boolean[] { false, true }) {
            WorldCopy.Result r = WorldCopy.run(w, options(w, sharp, ChunkSet.of(0, 0, 1, 0, 2, 0, 3, 0, 4, 0, 5, 0)), new Job());
            check(r.verified(), "verified: " + r.problems());
            same(5, r.keptChunks(), "kept");
            check(r.notes().stream().anyMatch(n -> n.startsWith("1 kept chunk was damaged")), "one is damaged: " + r.notes());
            try (RegionFile before = RegionFile.open(file); RegionFile after = RegionFile.open(r.output().resolve(w.dir.relativize(file).toString()))) {
                for (int i : new int[] { 0, 1, 2, 3, 5 }) {
                    check(Arrays.equals(before.raw(i).data(), after.raw(i).data()) && before.raw(i).external() == after.raw(i).external(), "chunk " + i);
                    same(before.timestamp(i), after.timestamp(i), "time of " + i);
                }
                same(5, after.chunkCount(), "nothing else");
            }
        }
    }

    static void anErrorInOneThreadIsNotSwallowed() {
        try {
            Parallel.forEach(List.of(1, 2, 3), i -> { if (i == 2) throw new OutOfMemoryError("test"); });
        } catch (OutOfMemoryError e) {
            return;
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        check(false, "it must not look finished");
    }

    static void worldNamesBecomeFolderNames() {
        same("A_B_ C_", WorldCopy.folderName("A/B: C?"), "characters Windows doesn't allow");
        same("Wait", WorldCopy.folderName("Wait..."), "nor a dot at the end");
        same("World", WorldCopy.folderName(" .. "), "nothing left");
    }

    static void sharpBordersRemoveOldChunkMarks() throws Exception {
        TestWorld t = new TestWorld().land(0, 0, 3, 0);
        t.chunk(1, 0).markedOld();
        World w = t.write();
        WorldCopy.Result blended = WorldCopy.run(w, options(w, false, ChunkSet.of(1, 0)), new Job());
        check(chunk(blended.output(), 1, 0).containsKey("blending_data"), "blended borders leave them");
        WorldCopy.Result sharp = WorldCopy.run(w, options(w, true, ChunkSet.of(1, 0)), new Job());
        check(sharp.verified() && !chunk(sharp.output(), 1, 0).containsKey("blending_data"), "sharp ones don't");
    }

    static void staleMapCachesStayBehind() throws Exception {
        TestWorld t = new TestWorld().land(0, 0, 1, 0);
        t.chunk("the_nether", 0, 0);
        World w = t.write();
        for (String file : new String[] { "voxy/abc/storage/1.sst", "data/DistantHorizons.sqlite", "dimensions/minecraft/overworld/data/DistantHorizons.sqlite-wal",
            "dimensions/minecraft/the_nether/data/DistantHorizons.sqlite", "data/raids.dat" }) {
            Files.createDirectories(w.dir.resolve(file).getParent());
            Files.write(w.dir.resolve(file), new byte[2 << 20]);
        }
        WorldCopy.Result r = WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), new Job());
        check(!Files.exists(r.output().resolve("voxy")) && !Files.exists(r.output().resolve("data/DistantHorizons.sqlite"))
            && !Files.exists(r.output().resolve("dimensions/minecraft/overworld/data/DistantHorizons.sqlite-wal")), "they show the old Overworld");
        check(Files.exists(r.output().resolve("dimensions/minecraft/the_nether/data/DistantHorizons.sqlite")), "the Nether didn't change, so its map is right");
        check(Files.exists(r.output().resolve("data/raids.dat")), "other data stays");
        check(r.notes().stream().anyMatch(n -> n.startsWith("6 MB of Distant Horizons")), "it says so: " + r.notes());
    }

    /** A world whose chunk 1,0 is damaged: its data is garbage, or its entry points past the end of the file. */
    private static World damaged(boolean unreachable) throws Exception {
        TestWorld t = new TestWorld().land(0, 0, 2, 0);
        t.chunk(1, 0).raw(new RawChunk(RegionFile.ZLIB, new byte[] { 1, 2, 3 }, false));
        World w = t.write();
        if (unreachable)
            try (RandomAccessFile f = new RandomAccessFile(t.dimension("overworld").resolve("region/r.0.0.mca").toFile(), "rw")) {
                f.seek(4);
                f.writeInt(9000 << 8 | 1);
            }
        return w;
    }

    static void damagedChunksDoNotStopTheCopy() throws Exception {
        for (boolean sharp : new boolean[] { false, true }) {
            World garbage = damaged(false);
            WorldCopy.Result r = WorldCopy.run(garbage, options(garbage, sharp, ChunkSet.of(0, 0, 1, 0)), new Job());
            check(r.verified() && chunksIn(r.output(), "region").contains(1, 0), "garbage is copied as it is, for the game to decide");
            World lost = damaged(true);
            r = WorldCopy.run(lost, options(lost, sharp, ChunkSet.of(0, 0, 1, 0)), new Job());
            check(r.verified() && !chunksIn(r.output(), "region").contains(1, 0), "what can't be read can't be copied");
            check(r.notes().stream().anyMatch(n -> n.startsWith("1 kept chunk was damaged")), "it says so: " + r.notes());
        }
    }

    static void failingOrCancellingLeavesNothingBehind() throws Exception {
        World w = new TestWorld().land(0, 0, 40, 40).write();
        Job cancelled = new Job();
        cancelled.cancel();
        same("Cancelled", failure(() -> WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), cancelled)), "cancelled");
        try (var files = Files.list(w.dir.getParent())) { same(1L, files.count(), "only the original is there"); }
        check(failure(() -> WorldCopy.run(w, new WorldCopy.Options(w.dir.resolve("inside"), null, Map.of(), false, null), new Job())).contains("inside"), "not into itself");
        Path taken = Files.createDirectories(w.dir.resolveSibling("Taken"));
        Files.writeString(taken.resolve("precious.txt"), "do not touch");
        check(failure(() -> WorldCopy.run(w, new WorldCopy.Options(taken, null, Map.of(), false, null), new Job())).contains("already something"), "not over other files");
        check(Files.exists(taken.resolve("precious.txt")), "they are still there");
    }

    static void leftoversOfACrashAreReplacedButOnlyUpkeeps() throws Exception {
        World w = new TestWorld().land(0, 0, 1, 0).write();
        Path unfinished = Files.createDirectories(w.dir.resolveSibling("Test World (regenerated) (unfinished)"));
        Files.writeString(unfinished.resolve("mine.txt"), "not Upkeep's");
        check(failure(() -> WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), new Job())).contains("already something"), "somebody else's folder");
        Files.writeString(unfinished.resolve("upkeep-unfinished"), "");
        check(WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), new Job()).verified(), "a copy that was interrupted");
        check(!Files.exists(unfinished), "cleaned up");
    }

    static void aWorldOpenedWhileItIsCopiedIsRefused() throws Exception {
        World w = new TestWorld().land(0, 0, 1, 0).write();
        Path lock = Files.writeString(w.dir.resolve("session.lock"), "x");
        try (FileChannel game = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            Job job = new Job(new Signal() {
                @Override
                public void ring() { try { if (game.isOpen()) game.tryLock(); } catch (java.io.IOException | OverlappingFileLockException e) { /* it has it already */ } }
            });
            check(failure(() -> WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), job)).contains("open in Minecraft"), "it may have saved in between");
        }
        try (var files = Files.list(w.dir.getParent())) { same(1L, files.count(), "nothing is left behind"); }
    }

    static void anOpenWorldIsRefused() throws Exception {
        World w = new TestWorld().land(0, 0, 1, 0).write();
        Path lock = Files.writeString(w.dir.resolve("session.lock"), "x");
        try (FileChannel game = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            game.lock();
            check(failure(() -> WorldCopy.run(w, options(w, false, ChunkSet.of(0, 0)), new Job())).contains("open in Minecraft"), "says why");
        }
    }
}
