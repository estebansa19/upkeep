package io.github.estebansa19.upkeep.web;

import io.github.estebansa19.upkeep.game.GameVersions;
import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.render.BlockColors;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.Plan;
import io.github.estebansa19.upkeep.world.World;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

/** The world the page shows. What Upkeep stores about it goes to its own folder, never into the world. */
final class OpenWorld implements Closeable {
    private static final AtomicInteger opened = new AtomicInteger();

    final int id = opened.incrementAndGet();
    final World world;
    final WorldScan scan;
    final Plan plan;

    OpenWorld(Path folder, Path data, Signal changed) throws IOException {
        world = World.open(folder);
        Path own = data.resolve("worlds").resolve(world.dir.getFileName().toString().replaceAll("[^A-Za-z0-9 _.-]", "_").trim() + "-" + hash(world.dir));
        Path jar = GameVersions.findClientJar(world.versionName);
        BlockColors colors = jar == null ? BlockColors.builtIn() : BlockColors.fromClientJar(jar, data.resolve("colors"));
        scan = new WorldScan(world, own.resolve("cache"), colors, changed);
        plan = new Plan(own.resolve("selections"), scan);
        scan.start();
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
