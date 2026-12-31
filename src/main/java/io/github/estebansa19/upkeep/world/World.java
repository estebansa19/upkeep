package io.github.estebansa19.upkeep.world;

import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.stream.Stream;

/** A Java Edition world folder (any layout from 1.13 on; 26.x keeps dimensions under dimensions/<ns>/<name>). */
public final class World {
    public final Path dir;
    public final String levelName;
    public final String versionName;
    public final int dataVersion;
    public final long lastPlayed;
    private final FileTime saved;    // when level.dat was
    public final Long seed;
    public final List<Dimension> dimensions;
    private final int[] spawn;       // x, y, z
    private final String spawnDimension;

    private World(Path dir, FileTime saved, Map<String, Object> data, Long seed, List<Dimension> dims) {
        this.dir = dir;
        this.saved = saved;
        this.levelName = Optional.ofNullable(Nbt.string(data, "LevelName")).orElse(dir.getFileName().toString());
        Map<String, Object> ver = Nbt.compound(data, "Version");
        this.versionName = ver == null ? "unknown" : Optional.ofNullable(Nbt.string(ver, "Name")).orElse("unknown");
        this.dataVersion = (int) Nbt.number(data, "DataVersion", 0);
        this.lastPlayed = Nbt.number(data, "LastPlayed", 0);
        this.seed = seed;
        this.dimensions = dims;
        Map<String, Object> sp = Nbt.compound(data, "spawn");
        int[] pos = sp == null ? null : Nbt.pos(sp.get("pos"));
        if (pos != null) {
            this.spawn = pos;
            this.spawnDimension = Optional.ofNullable(Nbt.string(sp, "dimension")).orElse("minecraft:overworld");
        } else {
            this.spawn = new int[] { (int) Nbt.number(data, "SpawnX", 0), (int) Nbt.number(data, "SpawnY", 64), (int) Nbt.number(data, "SpawnZ", 0) };
            this.spawnDimension = "minecraft:overworld";
        }
    }

    /** Name of a file that marks a world Upkeep is still writing. */
    public static final String UNFINISHED = "upkeep-unfinished";

    static boolean isUnfinished(Path dir) { return Files.exists(dir.resolve(UNFINISHED)); }

    public static boolean isWorld(Path dir) { return Files.isRegularFile(dir.resolve("level.dat")); }

    public static World open(Path dir) throws IOException {
        dir = dir.toAbsolutePath().normalize();
        if (!isWorld(dir)) throw new IOException("no level.dat in " + dir);
        FileTime saved = Files.getLastModifiedTime(dir.resolve("level.dat"));
        Map<String, Object> root = Nbt.readFile(dir.resolve("level.dat"));
        Map<String, Object> data = Optional.ofNullable(Nbt.compound(root, "Data")).orElse(root);

        Long seed = null;
        Map<String, Object> wgs = Nbt.compound(data, "WorldGenSettings");
        if (wgs != null && wgs.get("seed") instanceof Number n) seed = n.longValue();
        Path wgsFile = dir.resolve("data/minecraft/world_gen_settings.dat");
        if (seed == null && Files.isRegularFile(wgsFile)) {
            Map<String, Object> w = Nbt.readFile(wgsFile);
            Map<String, Object> d = Optional.ofNullable(Nbt.compound(w, "data")).orElse(w);
            if (d.get("seed") instanceof Number n) seed = n.longValue();
        }
        if (seed == null && data.get("RandomSeed") instanceof Number n) seed = n.longValue();

        return new World(dir, saved, data, seed, findDimensions(dir));
    }

    /** Whether this is what {@link #open} would find in {@code folder} now. */
    public boolean isCurrent(Path folder) throws IOException {
        World now = open(folder);
        return dir.equals(now.dir) && saved.equals(now.saved) && dimensions.toString().equals(now.dimensions.toString());
    }

    static List<Dimension> findDimensions(Path dir) throws IOException {
        Map<String, Dimension> found = new LinkedHashMap<>();
        Path dims = dir.resolve("dimensions");
        if (Files.isDirectory(dims)) {
            try (Stream<Path> nss = Files.list(dims)) {
                for (Path ns : (Iterable<Path>) nss::iterator) {
                    if (!Files.isDirectory(ns)) continue;
                    for (Path d : dimensionFolders(ns, 3)) {
                        String id = ns.getFileName() + ":" + ns.relativize(d).toString().replace('\\', '/');
                        found.put(id, new Dimension(id, d));
                    }
                }
            }
        }
        // pre-26 layout: overworld in the world root, Nether in DIM-1, End in DIM1
        if (!found.containsKey("minecraft:overworld") && Files.isDirectory(dir.resolve("region")))
            found.put("minecraft:overworld", new Dimension("minecraft:overworld", dir));
        if (!found.containsKey("minecraft:the_nether") && Files.isDirectory(dir.resolve("DIM-1/region")))
            found.put("minecraft:the_nether", new Dimension("minecraft:the_nether", dir.resolve("DIM-1")));
        if (!found.containsKey("minecraft:the_end") && Files.isDirectory(dir.resolve("DIM1/region")))
            found.put("minecraft:the_end", new Dimension("minecraft:the_end", dir.resolve("DIM1")));

        List<Dimension> out = new ArrayList<>();
        for (String id : List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")) if (found.containsKey(id)) out.add(found.remove(id));
        out.addAll(found.values());
        return out;
    }

    /** Folders below {@code parent} that hold a region folder. Doesn't list what is inside dimensions: that can be 10,000 files. */
    private static List<Path> dimensionFolders(Path parent, int depth) throws IOException {
        List<Path> out = new ArrayList<>();
        if (depth == 0) return out;
        try (Stream<Path> children = Files.list(parent)) {
            for (Path child : children.filter(Files::isDirectory).sorted().toList()) {
                if (Files.isDirectory(child.resolve("region"))) out.add(child);
                else out.addAll(dimensionFolders(child, depth - 1));
            }
        }
        return out;
    }

    public Dimension dimension(String keyOrId) {
        for (Dimension d : dimensions) if (d.key().equals(keyOrId) || d.id.equals(keyOrId)) return d;
        return null;
    }

    /**
     * True while a running game (or server) holds session.lock. Opens it read-only with a shared lock, which fails while
     * the game holds its exclusive one; so the world is never opened for writing, and read-only copies work too.
     */
    public boolean isLocked() {
        Path lock = dir.resolve("session.lock");
        if (!Files.exists(lock)) return false;
        try (FileChannel ch = FileChannel.open(lock, StandardOpenOption.READ)) {
            FileLock l = ch.tryLock(0, Long.MAX_VALUE, true);
            if (l == null) return true;
            l.release();
            return false;
        } catch (Exception e) {
            return true; // cannot open or lock it: assume the game has it
        }
    }

    /** Player files (players/data in 26.x, playerdata before). */
    public List<Path> playerFiles() throws IOException {
        List<Path> out = new ArrayList<>();
        for (String sub : List.of("players/data", "playerdata")) {
            Path d = dir.resolve(sub);
            if (!Files.isDirectory(d)) continue;
            try (Stream<Path> s = Files.list(d)) { s.filter(p -> p.toString().endsWith(".dat")).forEach(out::add); }
        }
        return out;
    }

    public enum LandmarkKind { PLAYER, BED, SPAWN, PEARL }

    /** A spot tied to a player or the world: where they stand, respawn, or have an ender pearl in the air. */
    public record Landmark(String dimension, int x, int y, int z, LandmarkKind kind) {}

    public List<Landmark> landmarks() {
        List<Landmark> out = new ArrayList<>();
        out.add(new Landmark(spawnDimension, spawn[0], spawn[1], spawn[2], LandmarkKind.SPAWN));
        List<Path> files;
        try { files = playerFiles(); } catch (IOException e) { files = List.of(); }
        for (Path file : files) {
            try {
                addPlayer(out, Nbt.readFile(file));
            } catch (IOException | RuntimeException ignored) {
                // one unreadable player file must not hide the others
            }
        }
        return out;
    }

    private static void addPlayer(List<Landmark> out, Map<String, Object> player) {
        String dimension = Optional.ofNullable(Nbt.string(player, "Dimension")).orElse("minecraft:overworld");
        add(out, dimension, Nbt.pos(player.get("Pos")), LandmarkKind.PLAYER);
        Map<String, Object> respawn = Nbt.compound(player, "respawn");
        if (respawn != null) add(out, Nbt.string(respawn, "dimension"), Nbt.pos(respawn.get("pos")), LandmarkKind.BED);
        if (player.containsKey("SpawnX")) {
            int[] bed = { (int) Nbt.number(player, "SpawnX", 0), (int) Nbt.number(player, "SpawnY", 0), (int) Nbt.number(player, "SpawnZ", 0) };
            add(out, Nbt.string(player, "SpawnDimension"), bed, LandmarkKind.BED);
        }
        NbtList pearls = Nbt.list(player, "ender_pearls");
        if (pearls == null) return;
        for (Object pearl : pearls) {
            String at = Nbt.string(pearl, "ender_pearl_dimension");
            if (pearl instanceof Map<?, ?> p) add(out, at == null ? dimension : at, Nbt.pos(p.get("Pos")), LandmarkKind.PEARL);
        }
    }

    private static void add(List<Landmark> out, String dimension, int[] at, LandmarkKind kind) {
        if (at != null) out.add(new Landmark(dimension == null ? "minecraft:overworld" : dimension, at[0], at[1], at[2], kind));
    }
}
