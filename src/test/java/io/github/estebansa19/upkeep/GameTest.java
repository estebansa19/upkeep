package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.game.GameVersions;

import java.nio.file.Files;
import java.nio.file.Path;

import static io.github.estebansa19.upkeep.Tests.same;

/** What Upkeep reads from installed game files and launchers. */
final class GameTest {
    static final class Constants { static final int BLENDING_VERSION = 4997, OTHER = 7; }

    static void readsConstantsFromClassFiles() throws Exception {
        byte[] file;
        try (var in = GameTest.class.getResourceAsStream("GameTest$Constants.class")) { file = in.readAllBytes(); }
        same(4997, GameVersions.intConstant(file, "BLENDING_VERSION"), "constant");
        same(null, GameVersions.intConstant(file, "MISSING"), "absent");
        same(null, GameVersions.intConstant(new byte[] { 1, 2, 3 }, "BLENDING_VERSION"), "not a class file");
    }

    static void findsTheVersionOfAPrismInstance() throws Exception {
        Path instance = Tests.folder();
        Files.writeString(instance.resolve("mmc-pack.json"), "{\"components\":[{\"uid\":\"org.lwjgl3\",\"version\":\"3.3.3\"},{\"uid\":\"net.minecraft\",\"version\":\"26.3\"}]}");
        same("26.3", GameVersions.instanceVersion(Files.createDirectories(instance.resolve("minecraft/saves/World"))), "version");
        same(null, GameVersions.instanceVersion(Files.createDirectories(Tests.folder().resolve("saves/World"))), "no launcher");
    }
}
