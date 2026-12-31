package io.github.estebansa19.upkeep.web;

import io.github.estebansa19.upkeep.create.Check;
import io.github.estebansa19.upkeep.game.GameVersions;
import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Plan;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** The world the page shows. What Upkeep stores about it goes to its own folder, never into the world. */
final class OpenWorld implements Closeable {
    private static final AtomicInteger opened = new AtomicInteger();

    final int id = opened.incrementAndGet();
    final World world;
    final WorldScan scan;
    final Plan plan;

    private record Checked(String version, List<DimensionFacts> facts, Map<String, ChunkSet> keep, Check.Report report) {}

    private final Object checking = new Object();
    private Checked last;
    private final Map<String, Optional<Integer>> markers = new HashMap<>(); // reading one opens the game's jar

    OpenWorld(Path folder, Path data, Signal changed) throws IOException {
        world = World.open(folder);
        Path own = data.resolve("worlds").resolve(world.dir.getFileName().toString().replaceAll("[^A-Za-z0-9 _.-]", "_").trim() + "-" + hash(world.dir));
        Path jar = GameVersions.findClientJar(world.versionName);
        BlockColors colors = jar == null ? BlockColors.builtIn() : BlockColors.fromClientJar(jar, data.resolve("colors"));
        scan = new WorldScan(world, own.resolve("cache"), colors, changed);
        plan = new Plan(own.resolve("selections"), scan);
        scan.start();
        Thread.ofPlatform().daemon().name("prepare").start(this::prepare);
    }

    /** Works out what the page is going to ask for as soon as the world is read. */
    private void prepare() {
        try {
            for (Dimension d : world.dimensions) plan.view(d);
            check(versions().get(0));
        } catch (IOException | RuntimeException e) {
            // whoever asks for it hears why
        }
    }

    /** Versions the new world can be played in: installed ones that aren't older than the world. The first one is the likeliest. */
    List<String> versions() {
        List<String> out = new ArrayList<>();
        for (GameVersions.Installed i : GameVersions.installed()) if (i.dataVersion() >= world.dataVersion) out.add(i.id());
        String own = GameVersions.instanceVersion(world.dir);
        if (own != null && out.remove(own)) out.add(0, own);
        return out.isEmpty() ? List.of(world.versionName) : out;
    }

    /** What creating the new world would do now. Waits until all of the world is read. */
    Check.Report check(String version) throws IOException {
        Map<String, ChunkSet> keep = plan.keep();
        List<DimensionFacts> facts = new ArrayList<>();
        for (Dimension d : world.dimensions) facts.add(scan.facts(d));
        synchronized (checking) {
            if (last == null || !last.version().equals(version) || !last.facts().equals(facts) || !last.keep().equals(keep))
                last = new Checked(version, facts, keep, Check.run(scan, keep, new Check.Target(version, markers.computeIfAbsent(version, v -> Optional.ofNullable(GameVersions.blendingMarker(v))).orElse(null))));
            return last.report();
        }
    }

    private static String hash(Path folder) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(folder.toString().toLowerCase().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has SHA-256
        }
    }

    @Override
    public void close() { scan.close(); }
}
