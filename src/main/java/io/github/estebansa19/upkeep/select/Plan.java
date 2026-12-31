package io.github.estebansa19.upkeep.select;

import io.github.estebansa19.upkeep.job.Moves;
import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.world.Dimension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What to keep and what to regenerate in one world, saved as somebody changes it. Until they do, a dimension follows the
 * suggestions, also when the world grows; after that it stays exactly as they left it.
 */
public final class Plan {
    public static final int DEFAULT_MARGIN = 1, LARGEST_MARGIN = 8;
    private static final Pattern HEADER = Pattern.compile("# upkeep regenerate=(true|false) automatic=(true|false) margin=(\\d+)");

    /** {@code edited}: the chunks somebody chose, or null while the dimension follows the suggestions. */
    private record Choice(boolean regenerate, int margin, ChunkSet edited) {}

    private record Suggested(DimensionFacts facts, int margin, Suggestion suggestion) {}

    /** One dimension as it stands now. */
    public record View(boolean regenerate, boolean automatic, int margin, ChunkSet keep, Suggestion suggestion) {}

    private final Path folder;
    private final WorldScan scan;
    private final Map<String, Choice> choices = new HashMap<>();
    private final Map<String, Suggested> suggested = new HashMap<>();

    public Plan(Path folder, WorldScan scan) {
        this.folder = folder;
        this.scan = scan;
    }

    /** Waits until the dimension is read. */
    public View view(Dimension d) throws IOException {
        DimensionFacts facts = scan.facts(d);
        synchronized (this) {
            Choice c = choice(d);
            Suggestion s = suggestion(facts, c.margin());
            return new View(c.regenerate(), c.edited() == null, c.margin(), c.edited() == null ? s.keep() : c.edited().copy(), s);
        }
    }

    /** The same with what is known so far, while the dimension is still being read. */
    public View viewSoFar(Dimension d) throws IOException {
        DimensionFacts facts = scan.factsSoFar(d);
        Choice c;
        synchronized (this) { c = choice(d); }
        Suggestion s = Suggestion.of(facts, c.margin());
        return new View(c.regenerate(), c.edited() == null, c.margin(), c.edited() == null ? s.keep() : c.edited().copy(), s);
    }

    public synchronized boolean regenerates(Dimension d) throws IOException { return choice(d).regenerate(); }

    public synchronized void regenerate(Dimension d, boolean on) throws IOException { put(d, new Choice(on, choice(d).margin(), choice(d).edited())); }

    /** Replaces the masks of some regions (see ChunkSet.toBytes). */
    public void edit(Dimension d, Map<Long, byte[]> regions) throws IOException {
        scan.facts(d); // waits outside of the lock
        synchronized (this) {
            ChunkSet keep = view(d).keep().copy();
            regions.forEach((key, mask) -> keep.setRegion(ChunkSet.keyX(key), ChunkSet.keyZ(key), mask));
            choose(d, keep);
        }
    }

    /** Choosing exactly what is suggested, for example by undoing a change, is following the suggestions again. */
    public void choose(Dimension d, ChunkSet keep) throws IOException {
        DimensionFacts facts = scan.facts(d);
        synchronized (this) {
            Choice c = choice(d);
            put(d, new Choice(c.regenerate(), c.margin(), keep.equals(suggestion(facts, c.margin()).keep()) ? null : keep));
        }
    }

    /** Back to following the suggestions, with this many chunks around everything. */
    public synchronized void follow(Dimension d, int margin) throws IOException {
        if (margin < 0 || margin > LARGEST_MARGIN) throw new IllegalArgumentException("The margin can be 0 to " + LARGEST_MARGIN + " chunks");
        put(d, new Choice(choice(d).regenerate(), margin, null));
    }

    /** What to keep in every dimension that is going to be regenerated. */
    public Map<String, ChunkSet> keep() throws IOException {
        Map<String, ChunkSet> out = new LinkedHashMap<>();
        for (Dimension d : scan.world.dimensions) if (regenerates(d) && !scan.regions(d).isEmpty()) out.put(d.key(), view(d).keep());
        return out;
    }

    private Suggestion suggestion(DimensionFacts facts, int margin) {
        Suggested known = suggested.get(facts.dimension.key());
        if (known == null || known.facts() != facts || known.margin() != margin) {
            known = new Suggested(facts, margin, Suggestion.of(facts, margin));
            suggested.put(facts.dimension.key(), known);
        }
        return known.suggestion();
    }

    // ------------------------------------------------------------------ saved choices

    private Path file(Dimension d) { return folder.resolve(d.key() + ".csv"); }

    private Choice choice(Dimension d) throws IOException {
        Choice known = choices.get(d.key());
        if (known != null) return known;
        Choice loaded = load(d);
        choices.put(d.key(), loaded);
        return loaded;
    }

    /** New versions mostly change the Overworld, so that is what gets regenerated unless somebody says otherwise. */
    private Choice load(Dimension d) throws IOException {
        boolean overworld = d.id.equals("minecraft:overworld");
        if (!Files.exists(file(d))) return new Choice(overworld, DEFAULT_MARGIN, null);
        String text = Files.readString(file(d), StandardCharsets.UTF_8);
        Matcher header = HEADER.matcher(text.lines().findFirst().orElse(""));
        if (!header.matches()) return new Choice(overworld, DEFAULT_MARGIN, SelectionFile.parse(text, () -> scan.facts(d).existing)); // saved by Upkeep 0.1
        boolean automatic = Boolean.parseBoolean(header.group(2));
        return new Choice(Boolean.parseBoolean(header.group(1)), Math.min(LARGEST_MARGIN, Integer.parseInt(header.group(3))),
            automatic ? null : SelectionFile.parse(text, () -> scan.facts(d).existing));
    }

    private void put(Dimension d, Choice c) throws IOException {
        choices.put(d.key(), c);
        Files.createDirectories(folder);
        String text = "# upkeep regenerate=" + c.regenerate() + " automatic=" + (c.edited() == null) + " margin=" + c.margin() + "\n"
            + (c.edited() == null ? "" : SelectionFile.format(c.edited()));
        Path tmp = file(d).resolveSibling(d.key() + ".csv.tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Moves.move(tmp, file(d), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
