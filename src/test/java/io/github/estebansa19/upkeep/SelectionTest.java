package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Plan;
import io.github.estebansa19.upkeep.select.SelectionFile;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.failure;
import static io.github.estebansa19.upkeep.Tests.same;

/** Sets of chunks, selection files, and what is remembered between visits. */
final class SelectionTest {
    static void chunkSetsWorkAcrossRegions() {
        ChunkSet a = ChunkSet.of(0, 0, -1, -1, 31, 32, -33, 5), b = ChunkSet.of(-1, -1, 500, 500);
        same(4, a.size(), "size");
        check(a.contains(-33, 5) && !a.contains(-33, 6), "negative coordinates");
        same(ChunkSet.of(0, 0, 31, 32, -33, 5), a.copy().removeAll(b), "without");
        same(ChunkSet.of(-1, -1), a.copy().retainAll(b), "in both");
        same(5, a.copy().addAll(b).size(), "in either");
        same(9, ChunkSet.of(-1, 31).grown(1).size(), "one chunk and its neighbours");
        ChunkSet back = new ChunkSet();
        a.toBytes().forEach((k, mask) -> back.setRegion(ChunkSet.keyX(k), ChunkSet.keyZ(k), mask));
        same(a, back, "through bytes");
    }

    static void growingAddsEveryChunkAround() {
        Random random = new Random(7);
        for (int margin : new int[] { 0, 1, 8, 16 }) {
            ChunkSet set = new ChunkSet(), expected = new ChunkSet();
            for (int i = 0; i < 40; i++) {
                int cx = random.nextInt(200) - 100, cz = random.nextInt(200) - 100;
                set.add(cx, cz);
                for (int x = cx - margin; x <= cx + margin; x++) for (int z = cz - margin; z <= cz + margin; z++) expected.add(x, z);
            }
            same(expected, set.grown(margin), "margin " + margin);
        }
    }

    static void selectionFilesWorkLikeMcaSelectors() throws Exception {
        ChunkSet s = ChunkSet.of(-1, -1);
        for (int i = 0; i < 1024; i++) s.add(32 + (i & 31), -32 + (i >> 5));
        String text = SelectionFile.format(s);
        same("-1;-1;-1;-1\n1;-1\n", text, "one line for a whole region");
        same(s, SelectionFile.parse(text, null), "round trip");
        same(ChunkSet.of(1, 0), SelectionFile.parse("inverted\n0;0;0;0\n", () -> ChunkSet.of(0, 0, 1, 0)), "inverted file");
        check(failure(() -> SelectionFile.parse("0;0\nhello", null)).contains("line 2"), "says which line is wrong");
    }

    private static TestWorld house() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 12, 12);
        w.chunk(3, 3).blocks(40, "minecraft:oak_planks", 61);
        return w;
    }

    static void aNewWorldFollowsTheSuggestions() throws Exception {
        TestWorld w = house();
        w.chunk("the_nether", 0, 0);
        try (WorldScan scan = w.scan()) {
            Plan plan = new Plan(Tests.folder(), scan);
            Plan.View view = plan.view(scan.world.dimension("overworld"));
            check(view.automatic() && view.regenerate(), "nothing to click first");
            same(ChunkSet.of(3, 3).grown(1), view.keep(), "the house and one chunk around it");
            same(java.util.Set.of("overworld"), plan.keep().keySet(), "other dimensions stay as they are");
        }
    }

    static void choicesAreRememberedAndSuggestionsKeepUp() throws Exception {
        Path saved = Tests.folder();
        TestWorld w = house();
        try (WorldScan scan = w.scan()) {
            Dimension d = scan.world.dimension("overworld");
            Plan plan = new Plan(saved, scan);
            plan.follow(d, 2);
            same(25, new Plan(saved, scan).view(d).keep().size(), "a wider margin is remembered");
            w.chunk(10, 10).filledChest(61);
            w.write();
            check(scan.refresh(), "the world changed");
            check(new Plan(saved, scan).view(d).keep().contains(10, 10), "a new chest is kept without asking");

            byte[] mask = new byte[128];
            mask[0] = 1;
            plan.edit(d, Map.of(ChunkSet.key(0, 0), mask));
            plan.regenerate(d, false);
            Plan.View again = new Plan(saved, scan).view(d);
            same(ChunkSet.of(0, 0), again.keep(), "after an edit it stays as somebody left it");
            check(!again.automatic() && !again.regenerate(), "switches are remembered");
        }
    }

    static void savingWaitsForWhoeverReadsTheFile() throws Exception {
        Path saved = Tests.folder();
        try (WorldScan scan = house().scan()) {
            Dimension d = scan.world.dimension("overworld");
            Plan plan = new Plan(saved, scan);
            plan.follow(d, 2);
            InputStream antivirus = new FileInputStream(saved.resolve("overworld.csv").toFile());
            Thread.startVirtualThread(() -> {
                try (antivirus) { Thread.sleep(200); } catch (Exception e) { throw new IllegalStateException(e); }
            });
            plan.follow(d, 3);
            same(3, new Plan(saved, scan).view(d).margin(), "saved after the file was free again");
        }
    }

    static void selectionsOfUpkeep01StillLoad() throws Exception {
        Path saved = Tests.folder();
        Files.writeString(saved.resolve("overworld.csv"), "0;0;5;6\n");
        try (WorldScan scan = house().scan()) {
            Plan.View view = new Plan(saved, scan).view(scan.world.dimension("overworld"));
            same(ChunkSet.of(5, 6), view.keep(), "chunks");
            check(!view.automatic(), "somebody chose them");
        }
    }
}
