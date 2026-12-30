package io.github.estebansa19.upkeep.world;

import io.github.estebansa19.upkeep.region.RegionFile;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** One dimension of a world: its folder with region/, entities/ and poi/ subfolders. */
public final class Dimension {
    public static final String[] KINDS = { "region", "entities", "poi" };

    public final String id;      // "minecraft:overworld"
    public final Path dir;       // folder that holds region/ entities/ poi/

    Dimension(String id, Path dir) {
        this.id = id;
        this.dir = dir;
    }

    /** Short name used in file names and URLs: "overworld", "the_nether", or "ns_name" for others. */
    public String key() {
        return (id.startsWith("minecraft:") ? id.substring(10) : id).replace(':', '_').replace('/', '_');
    }

    public String label() {
        switch (id) {
            case "minecraft:overworld": return "Overworld";
            case "minecraft:the_nether": return "Nether";
            case "minecraft:the_end": return "The End";
            default: return id;
        }
    }

    /** Nether-like dimensions have a bedrock roof: the map must look below it. */
    public boolean hasCeiling() { return id.equals("minecraft:the_nether"); }

    public Path folder(String kind) { return dir.resolve(kind); }

    /** A region with chunks in it. {@code version} changes whenever one of its files does. */
    public record Region(int rx, int rz, long version) {}

    /** Every region whose terrain file isn't empty. Lists each folder once: asking for every file by itself is slow on Windows. */
    public List<Region> regions() throws IOException {
        List<Map<String, BasicFileAttributes>> kinds = new ArrayList<>();
        for (String kind : KINDS) kinds.add(files(folder(kind)));
        List<Region> out = new ArrayList<>();
        for (Map.Entry<String, BasicFileAttributes> e : kinds.get(0).entrySet()) {
            int[] c = RegionFile.coords(e.getKey());
            if (c == null || e.getValue().size() < 2L * RegionFile.SECTOR) continue;
            long version = 0;
            for (Map<String, BasicFileAttributes> files : kinds) {
                BasicFileAttributes file = files.get(e.getKey());
                version = version * 1_000_003L + (file == null ? 7 : file.size() * 31 + file.lastModifiedTime().toMillis());
            }
            out.add(new Region(c[0], c[1], version));
        }
        out.sort(Comparator.comparingInt(Region::rx).thenComparingInt(Region::rz));
        return out;
    }

    private static Map<String, BasicFileAttributes> files(Path folder) throws IOException {
        Map<String, BasicFileAttributes> out = new HashMap<>();
        if (!Files.isDirectory(folder)) return out;
        Files.walkFileTree(folder, Set.of(FileVisitOption.FOLLOW_LINKS), 1, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (!a.isDirectory()) out.put(file.getFileName().toString(), a);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) { return FileVisitResult.CONTINUE; } // deleted a moment ago
        });
        return out;
    }

    public Path regionPath(String kind, int rx, int rz) { return folder(kind).resolve("r." + rx + "." + rz + ".mca"); }

    @Override
    public String toString() { return id; }
}
