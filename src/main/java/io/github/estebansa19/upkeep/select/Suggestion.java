package io.github.estebansa19.upkeep.select;

import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.RegionData;
import io.github.estebansa19.upkeep.select.Place.Contents;
import io.github.estebansa19.upkeep.select.Place.Kind;
import io.github.estebansa19.upkeep.world.World.Landmark;
import io.github.estebansa19.upkeep.world.World.LandmarkKind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/** What to keep of a dimension: the places somebody built or lives in, and the chunks they need. */
public record Suggestion(List<Place> places, ChunkSet keep) {
    /** Work this many chunks apart is one place (a town with gaps, a rail line). */
    private static final int SAME_PLACE = 4;
    /** Enclosed land up to this many chunks is kept with the place around it. */
    private static final int LARGEST_HOLE = 64;
    private static final int TIME_REACH = 9;
    private static final int STORAGE_CONTAINERS = 20, TRADING_HALL_VILLAGERS = 3;

    public static Suggestion of(DimensionFacts facts, int margin) {
        List<Place> places = places(facts, facts.work(), margin);
        ChunkSet keep = new ChunkSet();
        for (Place p : places) keep.addAll(p.area());
        return new Suggestion(places, keep);
    }

    /** Groups chunks into places, the most important first and those with nothing in them (a bare world spawn) last. */
    public static List<Place> places(DimensionFacts facts, ChunkSet chunks, int margin) {
        List<Place> places = new ArrayList<>();
        for (ChunkSet core : clusters(chunks)) places.add(describe(facts, core, withHolesFilled(core.grown(margin)).retainAll(facts.existing)));
        places.sort(Comparator.comparing((Place p) -> p.contents().nothing()).thenComparing(Place::kind).thenComparing(p -> -p.core().size()));
        return places;
    }

    /**
     * Land where players spent an hour or more, far from {@code keep}, with nothing placed there: digging and landscaping leave
     * no other trace. The game counts time for every chunk within 8 of a player, so only the middle of such a spot is returned.
     */
    public static List<Place> hangouts(DimensionFacts facts, ChunkSet keep) {
        ChunkSet nearKept = keep.grown(TIME_REACH), spots = new ChunkSet();
        for (long k : facts.visited(3600)) if (!nearKept.contains(ChunkSet.keyX(k), ChunkSet.keyZ(k))) spots.add(ChunkSet.keyX(k), ChunkSet.keyZ(k));
        List<Place> out = new ArrayList<>();
        for (ChunkSet spot : clusters(spots)) {
            int[] longest = { 0 };
            spot.forEach((cx, cz) -> longest[0] = Math.max(longest[0], facts.region(cx, cz).seconds[ChunkSet.index(cx, cz)]));
            ChunkSet middle = new ChunkSet();
            spot.forEach((cx, cz) -> { if (facts.region(cx, cz).seconds[ChunkSet.index(cx, cz)] >= longest[0] * 0.9) middle.add(cx, cz); });
            out.add(describe(facts, middle, middle.grown(1).retainAll(facts.existing)));
        }
        return out;
    }

    private static List<ChunkSet> clusters(ChunkSet chunks) {
        List<ChunkSet> out = new ArrayList<>();
        ChunkSet left = chunks.copy();
        chunks.forEach((cx, cz) -> {
            if (!left.contains(cx, cz)) return;
            ChunkSet cluster = new ChunkSet();
            Deque<int[]> open = new ArrayDeque<>();
            open.add(new int[] { cx, cz });
            left.remove(cx, cz);
            while (!open.isEmpty()) {
                int[] c = open.poll();
                cluster.add(c[0], c[1]);
                for (int x = c[0] - SAME_PLACE; x <= c[0] + SAME_PLACE; x++)
                    for (int z = c[1] - SAME_PLACE; z <= c[1] + SAME_PLACE; z++)
                        if (left.contains(x, z)) {
                            left.remove(x, z);
                            open.add(new int[] { x, z });
                        }
            }
            out.add(cluster);
        });
        return out;
    }

    /** Adds land enclosed by the area: a courtyard regenerated in the middle of a base would look like a bug. */
    private static ChunkSet withHolesFilled(ChunkSet area) {
        int[] box = bounds(area);
        ChunkSet seen = new ChunkSet(), out = area.copy();
        for (int x = box[0]; x <= box[2]; x++)
            for (int z = box[1]; z <= box[3]; z++) {
                if (area.contains(x, z) || !seen.add(x, z)) continue;
                ChunkSet hole = new ChunkSet();
                Deque<int[]> open = new ArrayDeque<>(List.of(new int[] { x, z }));
                boolean enclosed = true;
                while (!open.isEmpty()) {
                    int[] c = open.poll();
                    hole.add(c[0], c[1]);
                    for (int[] step : new int[][] { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } }) {
                        int nx = c[0] + step[0], nz = c[1] + step[1];
                        if (nx < box[0] || nx > box[2] || nz < box[1] || nz > box[3]) enclosed = false;
                        else if (!area.contains(nx, nz) && seen.add(nx, nz)) open.add(new int[] { nx, nz });
                    }
                }
                if (enclosed && hole.size() <= LARGEST_HOLE) out.addAll(hole);
            }
        return out;
    }

    /** {smallest cx, smallest cz, largest cx, largest cz} */
    private static int[] bounds(ChunkSet chunks) {
        int[] box = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        chunks.forEach((cx, cz) -> {
            box[0] = Math.min(box[0], cx);
            box[1] = Math.min(box[1], cz);
            box[2] = Math.max(box[2], cx);
            box[3] = Math.max(box[3], cz);
        });
        return box;
    }

    private static Place describe(DimensionFacts facts, ChunkSet core, ChunkSet area) {
        int[] sum = new int[6], reasons = { 0 }, seconds = { 0 };
        long[] center = new long[3]; // x and z weighted by how much is there
        core.forEach((cx, cz) -> {
            RegionData r = facts.region(cx, cz);
            int i = ChunkSet.index(cx, cz);
            sum[0] += r.placedBlocks[i];
            sum[1] += r.workstations[i];
            sum[2] += r.filledContainers[i];
            sum[3] += r.ownedMobs[i];
            sum[4] += r.traders[i];
            sum[5] += r.portalBlocks[i] > 0 ? 1 : 0;
            seconds[0] = Math.max(seconds[0], r.seconds[i]);
            reasons[0] |= facts.reasons(cx, cz);
            long weight = 1 + r.placedBlocks[i] + 50L * r.workstations[i];
            center[0] += (cx * 16L + 8) * weight;
            center[1] += (cz * 16L + 8) * weight;
            center[2] += weight;
        });
        Contents contents = new Contents(sum[0], sum[1], sum[2], sum[3], sum[4], sum[5], seconds[0] / 3600);
        Kind kind = kind(contents, reasons[0], landmarksIn(facts, core));
        return new Place(kind, (int) (center[0] / center[2]), (int) (center[1] / center[2]), core, area, contents);
    }

    private static List<LandmarkKind> landmarksIn(DimensionFacts facts, ChunkSet core) {
        return facts.landmarks.stream().filter(l -> core.contains(l.x() >> 4, l.z() >> 4)).map(Landmark::kind).toList();
    }

    private static Kind kind(Contents c, int reasons, List<LandmarkKind> landmarks) {
        boolean built = (reasons & (RegionData.BUILD | RegionData.STORAGE)) != 0;
        if (landmarks.contains(LandmarkKind.BED)) return Kind.HOME;
        if (landmarks.contains(LandmarkKind.SPAWN)) return Kind.SPAWN;
        if (c.filledContainers() >= STORAGE_CONTAINERS) return Kind.STORAGE;
        if (c.traders() >= TRADING_HALL_VILLAGERS) return Kind.VILLAGERS;
        if ((reasons & RegionData.STRUCTURE) != 0) return Kind.FARM;
        if ((reasons & RegionData.END) != 0) return Kind.END_ISLAND;
        if (c.portals() > 0 && c.blocks() < 200) return Kind.PORTAL;
        if (built) return Kind.BUILD;
        if ((reasons & RegionData.MOBS) != 0) return Kind.ANIMALS;
        return landmarks.isEmpty() ? Kind.HANGOUT : Kind.PLAYER;
    }
}
