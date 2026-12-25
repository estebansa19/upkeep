package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Place;
import io.github.estebansa19.upkeep.select.Suggestion;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Prints what Upkeep finds in a real world and how long reading it takes. For judging changes to the rules, not a test:
 * {@code java -cp build/classes:build/test-classes io.github.estebansa19.upkeep.WorldReport <world> [x1,z1,x2,z2 ...]}.
 * Block boxes are areas known to be somebody's work: it says how much of them is suggested.
 */
public final class WorldReport {
    public static void main(String[] args) throws Exception {
        World world = World.open(Path.of(args[0]));
        try (WorldScan scan = new WorldScan(world, Files.createTempDirectory("upkeep-report"), BlockColors.builtIn())) {
            long start = System.nanoTime();
            scan.start();
            for (Dimension d : world.dimensions) scan.facts(d);
            System.out.printf("%s: read in %.1f s%n", world.levelName, (System.nanoTime() - start) / 1e9);
            for (Dimension d : world.dimensions) report(scan.facts(d), args);
        }
    }

    private static void report(DimensionFacts facts, String[] args) {
        if (facts.existing.isEmpty()) return;
        Suggestion s = Suggestion.of(facts, 1);
        System.out.printf("  %s: %,d chunks, %,d with work, %d places, %,d suggested (%.1f%%), %,d of %,d MB%n", facts.dimension.label(), facts.existing.size(),
            facts.work().size(), s.places().size(), s.keep().size(), 100.0 * s.keep().size() / facts.existing.size(),
            facts.kilobytes(s.keep()) / 1024, facts.kilobytes(facts.existing) / 1024);
        for (Place p : s.places().subList(0, Math.min(25, s.places().size())))
            System.out.printf("    %-10s x %6d z %6d  core %4d, keep %4d chunks  %s%n", p.kind(), p.x(), p.z(), p.core().size(), p.area().size(), p.contents());
        for (Place p : Suggestion.hangouts(facts, s.keep())) System.out.printf("    time only  x %6d z %6d  core %4d, %d h%n", p.x(), p.z(), p.core().size(), p.contents().hours());
        if (!facts.dimension.id.equals("minecraft:overworld")) return;
        int found = 0, known = 0;
        for (int a = 1; a < args.length; a++) {
            int[] b = java.util.Arrays.stream(args[a].split(",")).mapToInt(Integer::parseInt).toArray();
            for (int cx = b[0] >> 4; cx <= b[2] >> 4; cx++)
                for (int cz = b[1] >> 4; cz <= b[3] >> 4; cz++)
                    if (facts.existing.contains(cx, cz)) {
                        known++;
                        if (s.keep().contains(cx, cz)) found++;
                        else System.out.println("    not suggested: chunk " + cx + "," + cz + " of " + args[a]);
                    }
        }
        if (known > 0) System.out.printf("    known work suggested: %d of %d chunks%n", found, known);
    }
}
