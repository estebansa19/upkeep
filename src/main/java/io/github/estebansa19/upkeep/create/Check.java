package io.github.estebansa19.upkeep.create;

import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.RegionData;
import io.github.estebansa19.upkeep.scan.RegionData.StructureRef;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Place;
import io.github.estebansa19.upkeep.select.Suggestion;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** What creating the new world would do, and what might be lost, without touching anything. */
public final class Check {
    private Check() {}

    /** First DataVersion with named blocks (17w47a); older chunks store numbers, which Upkeep can't look into. */
    static final int NAMED_BLOCKS = 1451;

    /** The Minecraft version the new world will be played in. {@code marker}: chunks saved before it get the old-chunk mark (null: unknown). */
    public record Target(String version, Integer marker) {}

    public enum Level { DANGER, WARNING, INFO }

    /** Something to look at. {@code place}: what it is about, or null; {@code fix}: the chunks to keep to avoid it, or null. */
    public record Issue(Level level, String dimension, int cx, int cz, String text, Place place, ChunkSet fix) {}

    /**
     * One dimension: {@code regenerated} false means it is copied as it is. {@code keptMarked}: kept chunks that carry the
     * old-chunk mark; {@code keptOld}: kept chunks the target version would mark (-1: unknown).
     */
    public record DimensionPlan(String key, String label, boolean regenerated, int chunks, int kept, long kilobytes, long keptKilobytes,
                                int keptMarked, int keptOld) {}

    public record Report(List<DimensionPlan> dimensions, List<Issue> issues, Target target) {
        public boolean safe() { return issues.stream().noneMatch(i -> i.level() == Level.DANGER); }

        /** Whether kept Overworld chunks would be marked old by the target version, so sharp borders need its server once. */
        public boolean sharpNeedsServer() {
            return dimensions.stream().anyMatch(d -> d.key().equals("overworld") && d.regenerated() && d.kept() > 0 && d.keptOld() != 0);
        }
    }

    /** {@code keep}: the chunks to keep, for every dimension that will be regenerated. Waits until those are fully read. */
    public static Report run(WorldScan scan, Map<String, ChunkSet> keep, Target target) throws IOException {
        List<DimensionPlan> dimensions = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        for (Dimension d : scan.world.dimensions) {
            DimensionFacts facts = scan.facts(d);
            ChunkSet kept = keep.containsKey(d.key()) ? keep.get(d.key()).copy().retainAll(facts.existing) : null;
            dimensions.add(plan(facts, kept, target));
            if (kept == null) continue;
            findLostWork(facts, kept, issues);
            ChunkSet around = kept.grown(1).retainAll(facts.existing).removeAll(kept), border = around.grown(1).retainAll(kept);
            findExposedWork(facts, border, issues);
            findUnreadable(facts, kept, issues);
            findCutStructures(facts, kept, issues);
            findFluids(facts, kept, border, issues);
        }
        issues.sort(Comparator.comparing(Issue::level));
        return new Report(dimensions, issues, target);
    }

    private static DimensionPlan plan(DimensionFacts facts, ChunkSet kept, Target target) {
        Dimension d = facts.dimension;
        ChunkSet stays = kept == null ? facts.existing : kept;
        int[] marked = { 0 }, old = { 0 };
        stays.forEachRegion((rx, rz, mask) -> {
            RegionData r = facts.region(rx << 5, rz << 5);
            if (r == null) return;
            for (int i = 0; i < 1024; i++) {
                if ((mask[i >> 6] >>> (i & 63) & 1) == 0) continue;
                marked[0] += r.blending[i];
                if (target.marker() != null && r.dataVersion[i] < target.marker()) old[0]++;
            }
        });
        return new DimensionPlan(d.key(), d.label(), kept != null, facts.existing.size(), stays.size(), facts.kilobytes(),
            facts.kilobytes(stays), marked[0], target.marker() == null ? -1 : old[0]);
    }

    private static void findLostWork(DimensionFacts facts, ChunkSet kept, List<Issue> issues) {
        String key = facts.dimension.key();
        for (Place p : Suggestion.places(facts, facts.work().removeAll(kept), 1))
            issues.add(new Issue(Level.DANGER, key, p.x() >> 4, p.z() >> 4, "This would be regenerated, and what is there would be gone", p, p.area()));
        for (Place p : Suggestion.hangouts(facts, kept.copy().addAll(facts.work())))
            issues.add(new Issue(Level.INFO, key, p.x() >> 4, p.z() >> 4, "Nothing is placed here, but Upkeep can't recognize digging or landscaping", p, p.area()));
    }

    /** Minecraft decorates a new chunk together with its neighbours, so its ore and trees can end up in the outermost chunks you keep. */
    private static void findExposedWork(DimensionFacts facts, ChunkSet border, List<Issue> issues) {
        ChunkSet exposed = facts.work().retainAll(border);
        if (!exposed.isEmpty())
            issues.add(at(Level.WARNING, facts.dimension.key(), exposed, count(exposed.size(), "chunk", "chunks") + " with something of yours right next to"
                + " new land. Ore, trees or water of the new land can reach into them, so keep the chunks around them too", exposed.grown(1).retainAll(facts.existing)));
    }

    private static void findUnreadable(DimensionFacts facts, ChunkSet kept, List<Issue> issues) {
        String key = facts.dimension.key();
        ChunkSet damaged = new ChunkSet(), ancient = new ChunkSet();
        for (long k : facts.damaged()) damaged.add(ChunkSet.keyX(k), ChunkSet.keyZ(k));
        for (long k : facts.savedBefore(NAMED_BLOCKS)) if (!kept.contains(ChunkSet.keyX(k), ChunkSet.keyZ(k))) ancient.add(ChunkSet.keyX(k), ChunkSet.keyZ(k));
        if (!damaged.isEmpty())
            issues.add(at(Level.INFO, key, damaged, count(damaged.size(), "chunk is", "chunks are") + " damaged. Minecraft can't read them either, so it generates them again", null));
        if (!ancient.isEmpty())
            issues.add(at(Level.WARNING, key, ancient, count(ancient.size(), "chunk was", "chunks were") + " last saved before Minecraft 1.13, so Upkeep"
                + " can't see what is in them. To find builds there, open the world in a newer version and use Optimize World first", ancient));
    }

    /** Kept chunks with parts of a structure that starts in a regenerated chunk: the game builds that structure again. */
    private static void findCutStructures(DimensionFacts facts, ChunkSet kept, List<Issue> issues) {
        Map<String, ChunkSet> cut = new TreeMap<>();
        for (RegionData r : facts.regions) r.structures.forEach((i, refs) -> {
            if (!kept.contains(r.cx(i), r.cz(i))) return;
            for (StructureRef ref : refs)
                if (!isMinor(ref.structure()) && facts.existing.contains(ref.startX(), ref.startZ()) && !kept.contains(ref.startX(), ref.startZ()))
                    cut.computeIfAbsent(name(ref.structure()), k -> new ChunkSet()).add(ref.startX(), ref.startZ());
        });
        cut.forEach((name, starts) -> issues.add(at(Level.INFO, facts.dimension.key(), starts, count(starts.size(), "structure", "structures") + " (" + name + ")"
            + (starts.size() == 1 ? " is" : " are") + " partly in land you keep. The rest is generated again and may not line up exactly", null)));
    }

    /** {@code border}: the kept chunks next to land that is generated again. */
    private static void findFluids(DimensionFacts facts, ChunkSet kept, ChunkSet border, List<Issue> issues) {
        int[][] sides = { { 1, 0, -1 }, { 2, 0, 1 }, { 4, -1, 0 }, { 8, 1, 0 } };
        ChunkSet edges = new ChunkSet();
        border.forEach((cx, cz) -> {
            int fluids = facts.region(cx, cz).fluidEdges[ChunkSet.index(cx, cz)];
            for (int[] s : sides)
                if ((fluids & s[0]) != 0 && facts.existing.contains(cx + s[1], cz + s[2]) && !kept.contains(cx + s[1], cz + s[2])) edges.add(cx, cz);
        });
        if (!edges.isEmpty())
            issues.add(at(Level.INFO, facts.dimension.key(), edges, "Water or lava at the edge of " + count(edges.size(), "kept chunk", "kept chunks")
                + " can flow into new land that is lower", null));
    }

    private static Issue at(Level level, String dimension, ChunkSet where, String text, ChunkSet fix) {
        int[] first = new int[2];
        boolean[] found = { false };
        where.forEach((cx, cz) -> {
            if (!found[0]) { first[0] = cx; first[1] = cz; found[0] = true; }
        });
        return new Issue(level, dimension, first[0], first[1], text, null, fix);
    }

    private static String count(int n, String one, String many) { return n == 1 ? "1 " + one : String.format(Locale.ENGLISH, "%,d %s", n, many); }

    /** Structures that are everywhere and hardly matter when cut. */
    private static boolean isMinor(String structure) {
        for (String s : List.of("mineshaft", "shipwreck", "ocean_ruin", "ruined_portal", "buried_treasure", "nether_fossil")) if (structure.contains(s)) return true;
        return false;
    }

    /** "minecraft:village_plains" as "village". */
    private static String name(String structure) {
        String n = structure.substring(structure.indexOf(':') + 1).replace('_', ' ');
        return n.startsWith("village") ? "village" : n;
    }
}
