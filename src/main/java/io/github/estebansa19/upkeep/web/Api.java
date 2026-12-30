package io.github.estebansa19.upkeep.web;

import io.github.estebansa19.upkeep.create.Check;
import io.github.estebansa19.upkeep.create.WorldCopy;
import io.github.estebansa19.upkeep.game.ServerJars;
import io.github.estebansa19.upkeep.job.Signal;
import io.github.estebansa19.upkeep.job.Task;
import io.github.estebansa19.upkeep.scan.DimensionFacts;
import io.github.estebansa19.upkeep.scan.RegionData;
import io.github.estebansa19.upkeep.scan.WorldScan;
import io.github.estebansa19.upkeep.select.ChunkSet;
import io.github.estebansa19.upkeep.select.Place;
import io.github.estebansa19.upkeep.select.Plan;
import io.github.estebansa19.upkeep.select.SelectionFile;
import io.github.estebansa19.upkeep.select.Suggestion;
import io.github.estebansa19.upkeep.web.Request.Bad;
import io.github.estebansa19.upkeep.world.Dimension;
import io.github.estebansa19.upkeep.world.World;
import io.github.estebansa19.upkeep.world.RecentWorlds;
import io.github.estebansa19.upkeep.world.WorldFinder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;

/** What the page can ask for. One world is open at a time. */
final class Api {
    @FunctionalInterface
    interface Handler { Object answer(Request request) throws Exception; }

    /** An answer that isn't JSON. */
    record File(String type, byte[] bytes) {}

    /** More than this would only bury the first ones. */
    private static final int LARGEST_ISSUE_LIST = 200;

    private final Path data;
    private final ServerJars servers;
    private final RecentWorlds recent;
    private volatile OpenWorld open;
    private OpenWorld prepared; // read already, in case it is the one that is opened
    private volatile CompletableFuture<List<Map<String, Object>>> worlds;
    private volatile Task creation, download;
    /** Rings when {@link #state} may have changed. */
    final Signal changed = new Signal();

    final Map<String, Handler> routes = new HashMap<>();

    Api(Path data) {
        this.data = data;
        this.servers = new ServerJars(data);
        this.recent = new RecentWorlds(data.resolve("recent-worlds.txt"));
        routes.put("GET worlds", r -> worlds());
        routes.put("GET icon", this::icon);
        routes.put("POST open", this::open);
        routes.put("GET world", r -> open == null ? Map.of() : describe(open));
        routes.put("POST refresh", r -> Map.of("changed", open != null && open.scan.refresh()));
        routes.put("GET land", this::land);
        routes.put("GET tile", r -> new File("image/png", Files.readAllBytes(world(r).scan.tile(dimension(r), r.number("rx"), r.number("rz"), Math.clamp(r.number("level"), 0, 1)))));
        routes.put("GET chunk", this::chunk);
        routes.put("GET plan", r -> plan(world(r).plan.view(dimension(r))));
        routes.put("GET found", r -> plan(world(r).plan.viewSoFar(dimension(r))));
        routes.put("POST edit", this::edit);
        routes.put("POST follow", this::follow);
        routes.put("POST regenerate", this::regenerate);
        routes.put("POST import", this::importSelection);
        routes.put("GET export", this::exportSelection);
        routes.put("GET check", r -> check(r));
        routes.put("GET server", r -> servers.status(r.text("version")));
        routes.put("POST server", this::prepareServer);
        routes.put("POST create", this::create);
        routes.put("POST cancel", r -> cancel());
        routes.put("POST reveal", r -> reveal());
    }

    /** Whether something is being written right now. */
    boolean busy() { return isRunning(creation) || isRunning(download); }

    private static boolean isRunning(Task task) { return task != null && task.running(); }

    /** Everything that changes without the page asking for it. */
    Map<String, Object> state() {
        Map<String, Object> state = new LinkedHashMap<>();
        OpenWorld w = open;
        state.put("world", w == null ? 0 : w.id);
        if (w != null) {
            Map<String, Object> progress = new LinkedHashMap<>();
            for (Dimension d : w.world.dimensions) progress.put(d.key(), w.scan.progress(d));
            state.put("scan", progress);
            state.put("locked", w.world.isLocked());
        }
        state.put("creation", creation == null ? null : creation.state());
        state.put("download", download == null ? null : download.state());
        return state;
    }

    // ------------------------------------------------------------------ worlds

    /** Looks for the worlds before the page asks. */
    void prepareWorlds() { worlds = CompletableFuture.supplyAsync(this::findWorlds, work -> Thread.ofPlatform().daemon().start(work)); }

    /** Whoever sees the list needs a moment to choose. Meanwhile the likeliest world is read: the one that was played last. */
    private List<Map<String, Object>> worlds() {
        CompletableFuture<List<Map<String, Object>>> before = worlds; // used once
        worlds = null;
        List<Map<String, Object>> found = before == null ? findWorlds() : before.join();
        found.stream().filter(w -> !w.containsKey("error")).findFirst().ifPresent(w -> Thread.ofPlatform().daemon().start(() -> prepare((Path) w.get("path"))));
        return found;
    }

    private synchronized void prepare(Path folder) {
        if (open != null || prepared != null) return;
        try {
            prepared = new OpenWorld(folder, data, changed);
        } catch (IOException | RuntimeException e) {
            // opening it says what is wrong
        }
    }

    /** Worlds in the launcher folders, and others that were opened before. */
    private List<Map<String, Object>> findWorlds() {
        Map<Path, String> where = new LinkedHashMap<>();
        for (WorldFinder.Found f : WorldFinder.find()) where.put(f.dir(), f.instance() == null ? f.launcher() : f.instance() + ", " + f.launcher());
        for (Path folder : recent.list()) where.putIfAbsent(folder, String.valueOf(folder.getParent()));
        List<Map<String, Object>> out = new ArrayList<>();
        where.forEach((folder, place) -> out.add(listed(folder, place)));
        out.sort(Comparator.comparing(m -> -(long) m.get("lastPlayed")));
        return out;
    }

    private static Map<String, Object> listed(Path folder, String where) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", folder);
        m.put("where", where);
        m.put("icon", Files.exists(folder.resolve("icon.png")));
        try {
            World w = World.open(folder);
            m.put("name", w.levelName);
            m.put("version", w.versionName);
            m.put("lastPlayed", w.lastPlayed);
        } catch (IOException | RuntimeException e) {
            m.put("name", folder.getFileName());
            m.put("lastPlayed", 0L);
            m.put("error", "level.dat is damaged");
        }
        return m;
    }

    private Object icon(Request r) throws IOException {
        Path folder = path(r.text("path"));
        if (!World.isWorld(folder)) throw new Bad("Not a world");
        return new File("image/png", Files.readAllBytes(folder.resolve("icon.png")));
    }

    private synchronized Object open(Request r) throws IOException {
        Path folder = path(r.text("path"));
        if (!World.isWorld(folder) && folder.getParent() != null && World.isWorld(folder.getParent())) folder = folder.getParent(); // somebody pasted level.dat
        if (!World.isWorld(folder)) throw new Bad("There is no Minecraft world in " + folder + " (a world folder has a level.dat)");
        OpenWorld next = prepared, before = open;
        prepared = null;
        if (next == null || !next.world.isCurrent(folder)) {
            if (next != null) next.close();
            next = new OpenWorld(folder, data, changed);
        } else next.scan.refresh(); // somebody may have played since
        open = next;
        if (before != null) before.close();
        changed.ring();
        recent.add(next.world.dir);
        return describe(next);
    }

    private static Path path(String typed) {
        try { return Path.of(typed.trim().replaceAll("^\"|\"$", "")); } catch (InvalidPathException e) { throw new Bad("That isn't a folder path"); }
    }

    /** The world that is open. A page says which one it is about, because another window can open another one at any time. */
    private OpenWorld world(Request r) {
        OpenWorld w = open;
        if (w == null) throw new Bad("No world is open");
        if (r.query().containsKey("world") && r.number("world") != w.id) throw new Bad("Upkeep has opened another world meanwhile");
        return w;
    }

    private Dimension dimension(Request r) {
        Dimension d = world(r).world.dimension(r.text("dimension"));
        if (d == null) throw new Bad("This world has no dimension called " + r.text("dimension"));
        return d;
    }

    private static Object describe(OpenWorld w) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", w.id);
        m.put("name", w.world.levelName);
        m.put("path", w.world.dir);
        m.put("parent", w.world.dir.getParent());
        m.put("versions", w.versions());
        m.put("newName", WorldCopy.freeName(w.world.dir.getParent(), w.world.levelName));
        List<Object> dimensions = new ArrayList<>();
        for (Dimension d : w.world.dimensions) dimensions.add(Map.of("key", d.key(), "label", d.label(), "regions", w.scan.regions(d).stream().map(x -> List.of(x.rx(), x.rz())).toList()));
        m.put("dimensions", dimensions);
        return m;
    }

    // ------------------------------------------------------------------ the map

    /**
     * What the map needs to know about the regions read since the last time ("from"), as bytes: the round and the number of regions,
     * and for each one its x and z, a version, a bit per chunk that exists, the time spent there, and its map with one pixel per chunk.
     */
    private Object land(Request r) {
        WorldScan.Finished finished = world(r).scan.finishedSince(dimension(r), r.number("from"));
        List<RegionData> regions = finished.regions();
        ByteBuffer out = ByteBuffer.allocate(8 + regions.size() * (12 + 128 + 1024 + 4096)).putInt(finished.round()).putInt(regions.size());
        for (RegionData region : regions) {
            byte[] exists = new byte[128], time = new byte[1024];
            for (int i = 0; i < 1024; i++) if (region.state[i] != RegionData.NONE) {
                exists[i >> 3] |= (byte) (1 << (i & 7));
                time[i] = i > 0 && region.seconds[i] == region.seconds[i - 1] ? time[i - 1] : timeStep(region.seconds[i]);
            }
            out.putInt(region.rx).putInt(region.rz).putInt(Long.hashCode(region.stamp)).put(exists).put(time);
            out.asIntBuffer().put(region.colors);
            out.position(out.position() + 4096);
        }
        return new File("application/octet-stream", out.array());
    }

    /** 16 steps per doubling of the minutes. */
    private static byte timeStep(int seconds) { return seconds <= 0 ? 0 : (byte) Math.min(255, Math.round(16 * Math.log(1 + seconds / 60.0) / Math.log(2))); }

    private Object chunk(Request r) throws IOException {
        int cx = r.number("cx"), cz = r.number("cz");
        DimensionFacts facts = world(r).scan.facts(dimension(r));
        if (!facts.existing.contains(cx, cz)) return Map.of("exists", false);
        RegionData region = facts.region(cx, cz);
        int i = ChunkSet.index(cx, cz);
        TreeSet<String> structures = new TreeSet<>();
        facts.structures(cx, cz).forEach(s -> structures.add(s.structure()));
        return Map.of("exists", true, "damaged", region.state[i] == RegionData.DAMAGED, "minutes", region.seconds[i] / 60, "structures", structures,
            "contents", Suggestion.places(facts, ChunkSet.of(cx, cz), 0).get(0).contents());
    }

    // ------------------------------------------------------------------ what to keep

    private static Object plan(Plan.View v) {
        List<Object> places = new ArrayList<>();
        for (Place p : v.suggestion().places()) places.add(place(p));
        return Map.of("regenerate", v.regenerate(), "margin", v.margin(), "keep", masks(v.keep()), "places", places);
    }

    private static Map<String, Object> place(Place p) {
        return Map.of("kind", p.kind(), "x", p.x(), "z", p.z(), "contents", p.contents(), "core", masks(p.core()), "area", masks(p.area()));
    }

    private Object edit(Request r) throws IOException {
        Map<Long, byte[]> regions = new HashMap<>();
        r.texts("regions").forEach((key, mask) -> {
            try {
                String[] at = key.split(",");
                byte[] bits = Base64.getDecoder().decode(mask);
                if (bits.length != 128) throw new Bad("A region has 1024 chunks");
                regions.put(ChunkSet.key(Integer.parseInt(at[0]), Integer.parseInt(at[1])), bits);
            } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                throw new Bad("Bad region " + key);
            }
        });
        world(r).plan.edit(dimension(r), regions);
        return Map.of();
    }

    private Object follow(Request r) throws IOException {
        world(r).plan.follow(dimension(r), r.number("margin"));
        return plan(world(r).plan.view(dimension(r)));
    }

    private Object regenerate(Request r) throws IOException {
        world(r).plan.regenerate(dimension(r), r.yes("on"));
        return Map.of();
    }

    private Object importSelection(Request r) throws IOException {
        Dimension d = dimension(r);
        ChunkSet keep;
        try {
            keep = SelectionFile.parse(r.text("text"), () -> world(r).scan.facts(d).existing);
        } catch (IOException e) {
            throw new Bad(e.getMessage());
        }
        world(r).plan.choose(d, keep);
        return plan(world(r).plan.view(d));
    }

    private Object exportSelection(Request r) throws IOException {
        String text = SelectionFile.format(world(r).plan.view(dimension(r)).keep());
        return new File("text/csv; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> masks(ChunkSet chunks) {
        Map<String, String> out = new HashMap<>();
        chunks.toBytes().forEach((key, mask) -> out.put(ChunkSet.keyX(key) + "," + ChunkSet.keyZ(key), base64(mask)));
        return out;
    }

    private static String base64(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }

    // ------------------------------------------------------------------ the new world

    private Object check(Request r) throws IOException {
        Check.Report report = world(r).check(r.text("version"));
        List<Object> issues = new ArrayList<>();
        for (Check.Issue i : report.issues().subList(0, Math.min(LARGEST_ISSUE_LIST, report.issues().size()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", i.level());
            m.put("dimension", i.dimension());
            m.put("x", i.place() != null ? i.place().x() : i.cx() * 16 + 8);
            m.put("z", i.place() != null ? i.place().z() : i.cz() * 16 + 8);
            m.put("text", i.text());
            m.put("place", i.place() == null ? null : place(i.place()));
            m.put("fix", i.fix() == null ? null : masks(i.fix()));
            issues.add(m);
        }
        return Map.of("dimensions", report.dimensions(), "issues", issues, "issueCount", report.issues().size(), "sharpNeedsServer", report.sharpNeedsServer());
    }

    /** The person clicked "Accept the EULA and download". */
    private synchronized Object prepareServer(Request r) throws IOException {
        if (isRunning(download)) throw new Bad("A download is already running");
        String version = r.text("version");
        if (!r.yes("acceptEula")) throw new Bad("Accept the Minecraft EULA first");
        servers.acceptEula(version);
        download = Task.start("server-download", changed, job -> { servers.download(version, job); return version; });
        return Map.of("id", download.id);
    }

    private synchronized Object create(Request r) throws IOException {
        if (isRunning(creation)) throw new Bad("A new world is already being written");
        OpenWorld w = world(r);
        String name = r.text("name").trim(), version = r.text("version");
        if (name.isEmpty()) throw new Bad("Give the new world a name");
        Path parent = path(r.text("parent"));
        if (!parent.isAbsolute() || !Files.isDirectory(parent)) throw new Bad("There is no folder " + parent);
        Path output = parent.resolve(WorldCopy.folderName(name));
        w.scan.refresh();
        Map<String, ChunkSet> keep = w.plan.keep();
        if (keep.isEmpty()) throw new Bad("Turn on at least one dimension to regenerate. Right now the new world would be the same as this one");
        boolean sharp = r.yes("sharp");
        ServerJars.Ready server = sharp && w.check(version).sharpNeedsServer() ? servers.ready(version) : null;
        creation = Task.start("create", changed, job -> WorldCopy.run(w.world, new WorldCopy.Options(output, name, keep, sharp, server), job));
        return Map.of("id", creation.id);
    }

    private Object cancel() {
        if (creation != null) creation.cancel();
        return Map.of();
    }

    /** Shows the new world in the file manager. */
    private Object reveal() throws IOException {
        if (creation == null || !(creation.state().result() instanceof WorldCopy.Result result)) throw new Bad("There is no new world yet");
        String os = System.getProperty("os.name", "").toLowerCase();
        new ProcessBuilder(os.contains("win") ? "explorer" : os.contains("mac") ? "open" : "xdg-open", result.output().toString()).start();
        return Map.of();
    }
}
