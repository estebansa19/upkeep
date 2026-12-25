package io.github.estebansa19.upkeep;

import java.nio.file.Files;
import java.nio.file.Path;

/** Writes a small world that has a bit of everything, for the tests of the page: {@code DemoWorld <folder>}. */
public final class DemoWorld {
    public static void main(String[] args) throws Exception {
        TestWorld w = new TestWorld(Files.createDirectories(Path.of(args[0]))).land(-20, -20, 45, 45);
        for (int x = 2; x < 6; x++) for (int z = 2; z < 5; z++) w.chunk(x, z).blocks(80, "minecraft:oak_planks", 61).minutes(200);
        for (int i = 0; i < 25; i++) w.chunk(4, 4).filledChest(62);
        w.chunk(30, 8).blocks(120, "minecraft:deepslate_tiles", 61).minutes(45);
        w.chunk(-10, 30).blocks(6, "minecraft:nether_portal", 61);
        w.chunk(-12, -12).entity("minecraft:cat", "Health", 10f, "CustomName", "Mochi");
        w.chunk(20, 35).blocks(256, "minecraft:water", 61);
        w.chunk("the_nether", 0, 0).blocks(6, "minecraft:nether_portal", 61);
        w.level("LevelName", "Demo").write();
    }
}
