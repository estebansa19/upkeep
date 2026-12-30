package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.create.Check;
import io.github.estebansa19.upkeep.create.Check.Issue;
import io.github.estebansa19.upkeep.create.Check.Level;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.region.RegionFile.RawChunk;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Place;

import java.util.List;
import java.util.Map;

import static io.github.estebansa19.upkeep.TestWorld.map;
import static io.github.estebansa19.upkeep.TestWorld.list;
import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** What Upkeep warns about before writing anything. */
final class CheckTest {
    private static final Check.Target TARGET = new Check.Target("26.3", 4997);

    private static Check.Report run(TestWorld w, ChunkSet keep) throws Exception {
        try (WorldScan scan = w.scan()) { return Check.run(scan, Map.of("overworld", keep), TARGET); }
    }

    private static List<Issue> at(Check.Report r, Level level) { return r.issues().stream().filter(i -> i.level() == level).toList(); }

    static void lostWorkIsOneIssuePerPlace() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 40, 8);
        for (int x = 2; x < 10; x++) w.chunk(x, 3).blocks(60, "minecraft:oak_planks", 61);
        w.chunk(30, 3).filledChest(61);
        Check.Report r = run(w, new ChunkSet());
        same(2, at(r, Level.DANGER).size(), "a house of 8 chunks and a chest");
        check(!r.safe(), "not safe");
        Issue house = at(r, Level.DANGER).stream().filter(i -> i.place().contents().blocks() > 0).findFirst().orElseThrow();
        check(run(w, house.fix().copy().addAll(ChunkSet.of(30, 3))).safe(), "keeping what it says fixes it");
    }

    static void workNextToNewLandNeedsAChunkAround() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 9, 9);
        w.chunk(4, 4).filledChest(61);
        Issue exposed = at(run(w, ChunkSet.of(4, 4)), Level.WARNING).get(0);
        check(exposed.text().startsWith("1 chunk with something of yours right next to new land"), "explained: " + exposed.text());
        same(ChunkSet.of(4, 4).grown(1), exposed.fix(), "what to keep too");
        check(at(run(w, exposed.fix()), Level.WARNING).isEmpty(), "nothing to say once it is kept");
    }

    static void theCheckNeverRunsOnHalfAScan() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 3, 3).level("SpawnX", 8).level("SpawnZ", 8);
        try (WorldScan scan = w.scan()) { // not started: the check is the first to ask
            List<Issue> dangers = at(Check.run(scan, Map.of("overworld", new ChunkSet()), TARGET), Level.DANGER);
            same(List.of(Place.Kind.SPAWN), dangers.stream().map(i -> i.place().kind()).toList(), "the world spawn is only known once everything is read");
        }
    }

    static void countsWhatStaysAndWhatGoes() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 9, 9);
        w.chunk(0, 0).version(TestWorld.OLD_VERSION);
        w.chunk(1, 0).markedOld();
        w.chunk("the_nether", 0, 0);
        Check.Report r = run(w, ChunkSet.of(0, 0, 1, 0, 500, 500));
        Check.DimensionPlan overworld = r.dimensions().get(0), nether = r.dimensions().get(1);
        same(List.of(100, 2, 1, 1), List.of(overworld.chunks(), overworld.kept(), overworld.keptOld(), overworld.keptMarked()), "Overworld");
        same(400L, overworld.kilobytes(), "4 KB per chunk");
        check(!nether.regenerated() && nether.kept() == 1, "the Nether is copied as it is");
        check(r.sharpNeedsServer(), "26.3 marks chunks saved by 26.1.2 as old");
    }

    static void damagedAndAncientChunksAreExplained() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 2, 0);
        w.chunk(1, 0).raw(new RawChunk(RegionFile.ZLIB, new byte[] { 9, 9 }, false));
        w.chunk(2, 0).raw(RegionFile.compress(map("DataVersion", 1343, "Level", map("Sections", list(map("Y", (byte) 0, "Blocks", new byte[4096]))))));
        Check.Report r = run(w, ChunkSet.of(0, 0));
        check(at(r, Level.INFO).stream().anyMatch(i -> i.text().startsWith("1 chunk is damaged")), "damaged: " + r.issues());
        Issue ancient = at(r, Level.WARNING).get(0);
        check(ancient.text().contains("before Minecraft 1.13") && ancient.fix().contains(2, 0), "ancient: " + ancient);
        check(at(run(w, ChunkSet.of(0, 0, 2, 0)), Level.WARNING).isEmpty(), "nothing to say once it is kept");
    }

    static void cutStructuresAndWaterAreMentioned() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 4, 0);
        w.chunk(0, 0).structure("minecraft:village_plains", 0, 60, 0, 40, 70, 15);
        w.chunk(1, 0).partOf("minecraft:village_plains", 0, 0).blocks(256, "minecraft:water", 61);
        w.chunk(2, 0).structure("minecraft:mineshaft", 32, 0, 0, 60, 9, 15);
        w.chunk(3, 0).partOf("minecraft:mineshaft", 2, 0);
        List<String> notes = at(run(w, ChunkSet.of(1, 0, 3, 0)), Level.INFO).stream().map(Issue::text).toList();
        same(2, notes.size(), "a mineshaft is not worth a note: " + notes);
        check(notes.stream().anyMatch(n -> n.startsWith("1 structure (village) is partly")) && notes.stream().anyMatch(n -> n.startsWith("Water or lava at the edge of 1 kept chunk")), "notes: " + notes);
    }
}
