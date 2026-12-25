package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.create.SharpBordersAccess;
import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.region.RegionFile;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.world.LevelSettings;
import io.github.estebansa19.upkeep.world.World;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.github.estebansa19.upkeep.TestWorld.list;
import static io.github.estebansa19.upkeep.TestWorld.map;
import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** What happens around the one-off run of a Minecraft server (the server itself is not part of these tests). */
final class SharpBordersTest {
    static void marksAndChunksOfTheServerAreRemoved() throws Exception {
        TestWorld t = new TestWorld();
        for (int x = 0; x < 4; x++) t.chunk(x, 0).markedOld().entity("minecraft:cow");
        World w = t.write();
        List<String> problems = new java.util.ArrayList<>();
        same(2, SharpBordersAccess.finish(w.dir, ChunkSet.of(0, 0, 2, 0), problems), "marks removed");
        same(List.of(), problems, "problems");
        for (String kind : new String[] { "region", "entities" })
            try (RegionFile r = RegionFile.open(t.dimension("overworld").resolve(kind + "/r.0.0.mca"))) {
                check(r.has(0) && r.has(2) && !r.has(1) && !r.has(3), "older servers generate land around the spawn: it goes, in " + kind);
                check(!r.nbt(0).containsKey("blending_data"), "no marks");
            }
    }

    static void chunksTheServerMissedAreReported() throws Exception {
        TestWorld t = new TestWorld();
        t.chunk(0, 0).version(TestWorld.OLD_VERSION);
        List<String> problems = new java.util.ArrayList<>();
        SharpBordersAccess.finish(t.write().dir, ChunkSet.of(0, 0, 9, 9), problems);
        check(problems.stream().anyMatch(p -> p.contains("0, 0 was not re-saved")), "not upgraded: " + problems);
        check(problems.stream().anyMatch(p -> p.contains("1 kept chunks are missing")), "missing: " + problems);
    }

    static void theServerGetsAndKeepsTheWorldsSettings() throws Exception {
        Object packs = map("Enabled", list("vanilla", "fabric-convention-tags-v2"));
        Path world = new TestWorld().level("difficulty_settings", map("difficulty", "hard", "hardcore", (byte) 1)).level("GameType", 1).level("DataPacks", packs).write().dir;
        LevelSettings settings = LevelSettings.read(world);
        same(Map.of("difficulty", "hard", "gamemode", "creative", "hardcore", "true"), settings.asServerProperties(), "26.x");
        Map<String, Object> root = Nbt.readFile(world.resolve("level.dat"));
        Nbt.compound(root, "Data").put("DataPacks", map("Enabled", list("vanilla"))); // what a server leaves
        Nbt.writeFileGzip(world.resolve("level.dat"), root);
        settings.restore(world);
        same(packs, Nbt.compound(Nbt.readFile(world.resolve("level.dat")), "Data").get("DataPacks"), "the mods' data packs are back");
        Path older = new TestWorld().level("Difficulty", (byte) 3).level("hardcore", (byte) 0).level("GameType", 0).write().dir;
        same(Map.of("difficulty", "hard", "gamemode", "survival", "hardcore", "false"), LevelSettings.read(older).asServerProperties(), "before 26");
    }
}
