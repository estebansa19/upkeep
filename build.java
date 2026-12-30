import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.spi.ToolProvider;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds Upkeep with nothing but a JDK (21 or newer), on any system:
 *
 *   java build.java                 compile, make build/upkeep-<version>.jar and test it
 *   java build.java --skip-tests    without testing
 *   java build.java --package       also make the Windows app (build/dist/Upkeep) and its zip
 *
 * The page's tests need Node 22+ and Chrome or Edge. They are skipped when those are missing, except in CI.
 */
final class Build {
    private static final Path OUT = Path.of("build"), CLASSES = OUT.resolve("classes"), TEST_CLASSES = OUT.resolve("test-classes");
    private static final String MAIN = "io.github.estebansa19.upkeep.Main", TESTS = "io.github.estebansa19.upkeep.Tests";

    public static void main(String[] args) throws Exception {
        List<String> options = List.of(args);
        String version = Files.readString(Path.of("VERSION")).trim();
        Path jar = OUT.resolve("upkeep-" + version + ".jar");
        compile(Path.of("src/main/java"), CLASSES, null);
        copyTree(Path.of("src/main/resources"), CLASSES);
        makeJar(jar, version);
        if (!options.contains("--skip-tests")) {
            compile(Path.of("src/test/java"), TEST_CLASSES, CLASSES);
            test(jar);
        }
        System.out.println("built " + jar);
        if (options.contains("--package")) makeWindowsApp(jar, version);
    }

    private static void compile(Path source, Path target, Path classPath) throws IOException {
        deleteTree(target);
        List<String> args = new ArrayList<>(List.of("--release", "21", "-encoding", "UTF-8", "-Xlint:all,-serial", "-Werror", "-d", target.toString()));
        if (classPath != null) args.addAll(List.of("-cp", classPath.toString()));
        try (Stream<Path> files = Files.walk(source)) { files.filter(f -> f.toString().endsWith(".java")).forEach(f -> args.add(f.toString())); }
        tool("javac", args);
    }

    private static void makeJar(Path jar, String version) throws IOException {
        Path manifest = OUT.resolve("MANIFEST.MF");
        Files.writeString(manifest, "Main-Class: " + MAIN + "\nImplementation-Title: Upkeep\nImplementation-Version: " + version + "\n");
        tool("jar", List.of("--create", "--file", jar.toString(), "--manifest", manifest.toString(), "-C", CLASSES.toString(), "."));
    }

    /** The program's tests and the page's tests at the same time: they share nothing. */
    private static void test(Path jar) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString(), classPath = CLASSES + File.pathSeparator + TEST_CLASSES;
        List<String> page = new ArrayList<>(List.of("node", "--test"));
        try (Stream<Path> files = Files.list(Path.of("src/test/page"))) { files.filter(f -> f.toString().endsWith(".test.mjs")).sorted().forEach(f -> page.add(f.toString())); }
        ProcessBuilder node = new ProcessBuilder(page).redirectErrorStream(true);
        node.environment().putAll(Map.of("UPKEEP_JAVA", java, "UPKEEP_JAR", jar.toString(), "UPKEEP_TEST_CLASS_PATH", classPath));
        Process pageTests = null;
        try {
            pageTests = node.start();
        } catch (IOException noNode) {
            if (System.getenv("CI") != null) throw noNode;
            System.out.println("Node isn't installed: the page's tests were skipped");
        }
        boolean good = new ProcessBuilder(java, "-cp", classPath, TESTS).inheritIO().start().waitFor() == 0;
        if (pageTests != null) {
            pageTests.getInputStream().transferTo(System.out);
            good &= pageTests.waitFor() == 0;
        }
        if (!good) fail("Tests failed");
    }

    // ------------------------------------------------------------------ the Windows app: Upkeep.exe with its own small Java

    private static void makeWindowsApp(Path jar, String version) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")) throw new IllegalStateException("--package works on Windows");
        Path dist = OUT.resolve("dist"), input = OUT.resolve("package-input"), zip = OUT.resolve("Upkeep-" + version + "-windows-x64.zip");
        deleteTree(dist);
        deleteTree(input);
        Files.createDirectories(input);
        Files.copy(jar, input.resolve(jar.getFileName()));
        // Before Java 22, HTTPS to Mojang needs jdk.crypto.ec
        String modules = "java.base,java.net.http,jdk.httpserver" + (Runtime.version().feature() < 22 ? ",jdk.crypto.ec" : "");
        tool("jpackage", List.of("--type", "app-image", "--name", "Upkeep", "--app-version", version, "--vendor", "Esteban Alzate",
            "--description", "Upkeep - keep your Minecraft builds, regenerate the rest", "--copyright", "Copyright (c) 2026 Esteban Alzate",
            "--icon", "packaging/upkeep.ico", "--input", input.toString(), "--main-jar", jar.getFileName().toString(), "--main-class", MAIN, "--dest", dist.toString(),
            "--add-modules", modules, "--jlink-options", "--strip-debug --no-header-files --no-man-pages --compress=zip-6 --generate-cds-archive"));
        keepOneArchive(dist);
        zip(dist, zip);
        System.out.println("built " + dist.resolve("Upkeep/Upkeep.exe") + " and " + zip);
    }

    /** Java starts faster with its own classes prepared in classes.jsa. The other archives are for more than 32 GB of memory and for special options. */
    private static void keepOneArchive(Path app) throws IOException {
        try (Stream<Path> files = Files.walk(app)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".jsa")).toList()) {
                f.toFile().setWritable(true); // Windows doesn't delete read-only files
                if (!f.endsWith("classes.jsa")) Files.delete(f);
            }
        }
    }

    private static void zip(Path folder, Path zip) throws IOException {
        try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(out); Stream<Path> files = Files.walk(folder)) {
            for (Path f : files.filter(Files::isRegularFile).sorted().toList()) {
                z.putNextEntry(new ZipEntry(folder.relativize(f).toString().replace('\\', '/')));
                Files.copy(f, z);
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void tool(String name, List<String> args) {
        ToolProvider tool = ToolProvider.findFirst(name).orElseThrow(() -> new IllegalStateException("This Java has no " + name + ": use a full JDK"));
        if (tool.run(System.out, System.err, args.toArray(new String[0])) != 0) fail(name + " failed");
    }

    private static void fail(String why) {
        System.err.println(why);
        System.exit(1);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                Path target = to.resolve(from.relativize(f).toString());
                Files.createDirectories(target.getParent());
                Files.copy(f, target);
            }
        }
    }

    private static void deleteTree(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path f : files.sorted(Comparator.reverseOrder()).toList()) {
                f.toFile().setWritable(true);
                Files.delete(f);
            }
        }
    }
}
