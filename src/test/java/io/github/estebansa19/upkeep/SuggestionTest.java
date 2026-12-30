package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Place;
import io.github.estebansa19.upkeep.select.Suggestion;

import java.util.List;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** Turning chunks into places people recognize. */
final class SuggestionTest {
    private static DimensionFacts facts(TestWorld w) throws Exception {
        try (WorldScan scan = w.scan()) { return scan.facts(scan.world.dimension("overworld")); }
    }

    static void nearbyWorkIsOnePlace() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 40, 6);
        w.chunk(3, 3).blocks(100, "minecraft:oak_planks", 61);
        w.chunk(7, 3).blocks(100, "minecraft:oak_planks", 61);
        w.chunk(30, 3).blocks(6, "minecraft:nether_portal", 61);
        List<Place> places = Suggestion.of(facts(w), 1).places();
        same(List.of(Place.Kind.BUILD, Place.Kind.PORTAL), places.stream().map(Place::kind).toList(), "a house with a gap, and a portal far away");
        same(200, places.get(0).contents().blocks(), "blocks of both halves");
        same(ChunkSet.of(30, 3).grown(1), places.get(1).area(), "the portal and one chunk around it");
    }

    static void placesAreNamedByWhatMatters() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 60, 3);
        for (int i = 0; i < 20; i++) w.chunk(1, 1).filledChest(61);
        for (int i = 0; i < 3; i++) w.chunk(20, 1).entity("minecraft:villager", "Health", 20f, "Xp", 5);
        w.chunk(40, 1).entity("minecraft:cat", "Health", 10f, "CustomName", "Mochi");
        same(List.of(Place.Kind.STORAGE, Place.Kind.VILLAGERS, Place.Kind.ANIMALS), Suggestion.of(facts(w), 1).places().stream().map(Place::kind).toList(), "kinds");
    }

    static void aBareWorldSpawnIsTheLastPlace() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 30, 30).level("SpawnX", 8).level("SpawnZ", 8);
        w.chunk(20, 20).filledChest(61);
        try (WorldScan scan = w.scan()) {
            List<Place.Kind> kinds = Suggestion.of(scan.facts(scan.world.dimension("overworld")), 1).places().stream().map(Place::kind).toList();
            check(kinds.size() == 2 && kinds.get(1) == Place.Kind.SPAWN, "what somebody built comes first: " + kinds);
        }
    }

    static void courtyardsAreKeptWithTheBaseAroundThem() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 20, 20);
        for (int i = 4; i <= 12; i++) for (int[] c : new int[][] { { i, 4 }, { i, 12 }, { 4, i }, { 12, i } }) w.chunk(c[0], c[1]).blocks(50, "minecraft:stone_bricks", 61);
        ChunkSet keep = Suggestion.of(facts(w), 0).keep();
        check(keep.contains(8, 8), "the middle of a walled garden");
        check(!keep.contains(14, 14) && !keep.contains(2, 2), "but not land outside");
    }

    static void timeSpentWithoutBuildingIsPointedOut() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 60, 20);
        for (int x = 0; x <= 8; x++) for (int z = 0; z <= 8; z++) w.chunk(x, z).minutes(300 - 20 * Math.max(Math.abs(x - 4), Math.abs(z - 4)));
        w.chunk(40, 5).blocks(50, "minecraft:oak_planks", 61).minutes(600);
        w.chunk(42, 5).minutes(600);
        DimensionFacts f = facts(w);
        List<Place> spots = Suggestion.hangouts(f, Suggestion.of(f, 1).keep());
        same(1, spots.size(), "time near the house belongs to the house");
        same(Place.Kind.HANGOUT, spots.get(0).kind(), "kind");
        check(Math.abs(spots.get(0).x() - 72) <= 8 && spots.get(0).contents().hours() == 5, "the middle of it, 5 hours: " + spots.get(0));
    }
}
