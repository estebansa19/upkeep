package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.web.Json;
import io.github.estebansa19.upkeep.web.WebServer;
import io.github.estebansa19.upkeep.world.RecentWorlds;
import io.github.estebansa19.upkeep.world.World;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static io.github.estebansa19.upkeep.TestWorld.map;
import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.same;

/** The page's API, used the way the page does. */
final class WebTest {
    /** A running Upkeep and a page connected to it. */
    private static final class Page {
        final WebServer server;
        final HttpClient http = HttpClient.newHttpClient();
        final String token;

        Page() throws Exception { this(Tests.folder()); }

        Page(Path data) throws Exception {
            server = new WebServer(data);
            server.start(0);
            String html = http.send(HttpRequest.newBuilder(URI.create(server.url())).build(), HttpResponse.BodyHandlers.ofString()).body();
            token = html.replaceAll("(?s).*name=\"upkeep-token\" content=\"([^\"]+)\".*", "$1");
        }

        HttpResponse<String> send(String method, String route, Map<String, Object> body) throws Exception {
            HttpRequest.BodyPublisher content = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(Json.write(body));
            return http.send(HttpRequest.newBuilder(URI.create(server.url() + "api/" + route)).header("X-Upkeep-Token", token).method(method, content).build(), HttpResponse.BodyHandlers.ofString());
        }

        byte[] bytes(String route) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create(server.url() + "api/" + route)).header("X-Upkeep-Token", token).build(), HttpResponse.BodyHandlers.ofByteArray()).body();
        }

        Map<String, Object> get(String route) throws Exception { return ok(send("GET", route, null)); }
        Map<String, Object> post(String route, Object... body) throws Exception { return ok(send("POST", route, map(body))); }

        private static Map<String, Object> ok(HttpResponse<String> r) {
            same(200, r.statusCode(), r.uri() + " " + r.body());
            return Json.object(r.body());
        }

        String mistake(String route, Object... body) throws Exception {
            HttpResponse<String> r = send("POST", route, map(body));
            same(400, r.statusCode(), route);
            return String.valueOf(Json.object(r.body()).get("error"));
        }

        /** Listens to the events until one fits. */
        Map<String, Object> waitFor(Predicate<Map<String, Object>> fits) throws Exception {
            try (BufferedReader events = events()) {
                for (String line; (line = events.readLine()) != null; )
                    if (line.startsWith("data: ") && fits.test(Json.object(line.substring(6)))) return Json.object(line.substring(6));
            }
            throw new IOException("the events ended");
        }

        BufferedReader events() throws Exception {
            return new BufferedReader(new InputStreamReader(http.send(HttpRequest.newBuilder(URI.create(server.url() + "api/events?token=" + token)).build(),
                HttpResponse.BodyHandlers.ofInputStream()).body(), StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> in(Map<String, Object> m, String key) { return (Map<String, Object>) m.get(key); }

    private static List<?> list(Map<String, Object> m, String key) { return (List<?>) m.get(key); }

    private static boolean isRead(Map<String, Object> state) { return state.get("scan") instanceof Map<?, ?> scan && scan.values().stream().allMatch(d -> Boolean.TRUE.equals(((Map<?, ?>) d).get("ready"))); }

    private static World world() throws Exception {
        TestWorld w = new TestWorld().land(0, 0, 40, 40);
        w.chunk(5, 5).blocks(100, "minecraft:oak_planks", 61);
        w.chunk(30, 30).filledChest(61);
        w.chunk("the_nether", 0, 0);
        return w.write();
    }

    static void aWorldGoesFromOpenToRegenerated() throws Exception {
        World w = world();
        Page page = new Page();
        Map<String, Object> opened = page.post("open", "path", w.dir);
        same("Test World (regenerated)", opened.get("newName"), "suggested name");
        page.waitFor(WebTest::isRead);
        ByteBuffer land = ByteBuffer.wrap(page.bytes("land?dimension=overworld&from=0"));
        same(1, land.getInt(), "the first round");
        same(4, land.getInt(), "regions of the map");
        same(4 * (12 + 128 + 1024 + 4096), land.remaining(), "x, z, version, chunks, time and map of each");
        same(8, page.bytes("land?dimension=overworld&from=4").length, "nothing twice");
        Map<String, Object> plan = page.get("plan?dimension=overworld");
        same(true, plan.get("regenerate"), "ready without a click");
        same(2, list(plan, "places").size(), "house and chest");
        same(0, list(page.get("check?version=26.3"), "issues").size(), "nothing to check");

        String nothing = Base64.getEncoder().encodeToString(new byte[128]); // regenerates the house, in region 0,0
        page.post("edit", "dimension", "overworld", "regions", Map.of("0,0", nothing));
        Map<String, Object> checked = page.get("check?version=26.3");
        Map<?, ?> issue = (Map<?, ?>) list(checked, "issues").get(0);
        same("DANGER", issue.get("level"), "the house would be lost");
        Map<?, ?> place = (Map<?, ?>) issue.get("place");
        same(88.0, place.get("x"), "where it is");

        page.post("follow", "dimension", "overworld", "margin", 0);
        page.post("create", "name", "Fresh: start", "parent", w.dir.getParent(), "version", "26.3", "sharp", false);
        Map<String, Object> creation = in(page.waitFor(s -> s.get("creation") instanceof Map<?, ?> c && Boolean.FALSE.equals(c.get("running"))), "creation");
        same(null, creation.get("error"), "error");
        same(2.0, in(creation, "result").get("keptChunks"), "both places, without a margin");
        check(World.isWorld(w.dir.resolveSibling("Fresh_ start")), "in a folder Windows accepts");
    }

    /** The world that was played last is read while the list is shown. */
    static void aWorldPlayedWhileTheListIsShownIsReadAgain() throws Exception {
        World w = world();
        Path data = Tests.folder();
        new RecentWorlds(data.resolve("recent-worlds.txt")).add(w.dir);
        Page page = new Page(data);
        same(200, page.send("GET", "worlds", null).statusCode(), "the list");
        for (int i = 0; i < 600 && !isThere(data, "regions.dat"); i++) Thread.sleep(50);
        check(isThere(data, "regions.dat"), "it is read already");
        Map<String, Object> level = Nbt.readFile(w.dir.resolve("level.dat"));
        Nbt.compound(level, "Data").put("LevelName", "Played since");
        Nbt.writeFileGzip(w.dir.resolve("level.dat"), level);
        Files.createDirectories(w.dir.resolve("dimensions/minecraft/the_end/region"));
        Files.setLastModifiedTime(w.dir.resolve("level.dat"), FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        Map<String, Object> opened = page.post("open", "path", w.dir);
        same("Played since", opened.get("name"), "what level.dat says now");
        same(3, list(opened, "dimensions").size(), "the End was visited for the first time");
    }

    private static boolean isThere(Path folder, String name) throws IOException { try (var files = Files.walk(folder)) { return files.anyMatch(f -> f.endsWith(name)); } }

    /** Two windows can show Upkeep, but only one world is open. */
    static void aChangeNeverReachesAnotherWorld() throws Exception {
        World first = world(), second = world();
        Page page = new Page();
        Object before = page.post("open", "path", first.dir).get("id");
        page.post("open", "path", second.dir);
        String nothing = Base64.getEncoder().encodeToString(new byte[128]), at = "?world=" + ((Number) before).intValue();
        check(page.mistake("edit" + at, "dimension", "overworld", "regions", Map.of("0,0", nothing)).contains("another world"), "a late change is refused");
        check(page.mistake("create" + at, "name", "X", "parent", second.dir.getParent(), "version", "26.3", "sharp", false).contains("another world"), "and so is a late click");
        same(0, list(page.get("check?version=26.3"), "issues").size(), "nothing would be lost in the other one");
    }

    /** With virtual threads, which share one real thread per core, the waiting requests would keep all others waiting too. */
    static void answersWhileManyRequestsWait() throws Exception {
        Page page = new Page();
        Field api = WebServer.class.getDeclaredField("api");
        api.setAccessible(true);
        HttpRequest open = HttpRequest.newBuilder(URI.create(page.server.url() + "api/open")).header("X-Upkeep-Token", page.token).POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"x\"}")).build();
        HttpRequest ping = HttpRequest.newBuilder(URI.create(page.server.url() + WebServer.PING.substring(1))).timeout(Duration.ofSeconds(60)).build();
        synchronized (api.get(page.server)) { // worlds are opened one after the other
            for (int i = 0; i < 2 * Runtime.getRuntime().availableProcessors(); i++) page.http.sendAsync(open, HttpResponse.BodyHandlers.discarding());
            Thread.sleep(500); // too short on a slow machine only means that this proves less
            same(WebServer.PING_REPLY, page.http.send(ping, HttpResponse.BodyHandlers.ofString()).body(), "an answer");
        }
    }

    static void openedWorldsAreRemembered() throws Exception {
        World w = world();
        RecentWorlds recent = new RecentWorlds(Tests.folder().resolve("data/recent.txt"));
        same(List.of(), recent.list(), "none yet");
        recent.add(w.dir);
        recent.add(Tests.folder().resolve("gone"));
        recent.add(w.dir);
        same(List.of(w.dir), recent.list(), "once, and without folders that are no worlds");
    }

    static void mistakesAreExplained() throws Exception {
        Page page = new Page();
        same("No world is open", page.mistake("edit", "dimension", "overworld", "regions", Map.of()), "too early");
        check(page.mistake("open", "path", Tests.folder()).contains("level.dat"), "not a world");
        World w = world();
        page.post("open", "path", "\"" + w.dir.resolve("level.dat") + "\""); // pasted with quotes, and one level too deep
        check(page.mistake("edit", "dimension", "moon", "regions", Map.of()).contains("moon"), "unknown dimension");
        check(page.mistake("edit", "dimension", "overworld", "regions", Map.of("0,0", "AAAA")).contains("1024"), "short mask");
        check(page.mistake("follow", "dimension", "overworld", "margin", 99).contains("margin"), "margin");
        check(page.mistake("import", "dimension", "overworld", "text", "not;a;selection").contains("line 1"), "file");
        check(page.mistake("create", "name", " ", "parent", w.dir.getParent(), "version", "26.3", "sharp", false).contains("name"), "name");
        check(page.mistake("create", "name", "X", "parent", "saves", "version", "26.3", "sharp", false).contains("no folder"), "relative folder");
        page.post("regenerate", "dimension", "overworld", "on", false);
        check(page.mistake("create", "name", "X", "parent", w.dir.getParent(), "version", "26.3", "sharp", false).contains("at least one dimension"), "nothing to do");
    }

    static void selectionsCanBeImportedAndExported() throws Exception {
        World w = world();
        Page page = new Page();
        page.post("open", "path", w.dir);
        page.post("import", "dimension", "overworld", "text", "0;0;7;7\n");
        same("0;0;7;7\n", page.send("GET", "export?dimension=overworld", null).body(), "MCA Selector format");
        same(true, page.get("chunk?dimension=overworld&cx=30&cz=30").get("exists"), "chunk");
        same(1.0, in(page.get("chunk?dimension=overworld&cx=30&cz=30"), "contents").get("filledContainers"), "its chest");
        same(false, page.get("chunk?dimension=overworld&cx=99&cz=30").get("exists"), "never generated");
    }

    static void onlyThePageCanUseTheApi() throws Exception {
        Page page = new Page();
        HttpResponse<String> noToken = page.http.send(HttpRequest.newBuilder(URI.create(page.server.url() + "api/worlds")).build(), HttpResponse.BodyHandlers.ofString());
        same(403, noToken.statusCode(), "without the token");
        same("DENY", page.http.send(HttpRequest.newBuilder(URI.create(page.server.url())).build(), HttpResponse.BodyHandlers.ofString()).headers().firstValue("X-Frame-Options").orElse(""), "framing");
        same(404, page.send("GET", "nothing", null).statusCode(), "unknown call");
        int port = URI.create(page.server.url()).getPort();
        check(raw(port, "GET / HTTP/1.1\r\nHost: evil.example\r\n\r\n").contains("403"), "a foreign name for this computer");
        check(raw(port, "GET /../data/blocks.txt HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n\r\n").contains("404"), "outside the page's folder");
    }

    private static String raw(int port, String request) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }

    static void upkeepNoticesWhenThePageIsGone() throws Exception {
        Page page = new Page();
        check(!page.server.inUse(), "nobody looks yet");
        BufferedReader events = page.events();
        events.readLine();
        check(page.server.inUse(), "a page is open");
        events.close();
        for (int i = 0; page.server.inUse() && i < 100; i++) Thread.sleep(100);
        check(!page.server.inUse(), "it was closed");
    }

    static void aDamagedWorldIsRefusedWithAReason() throws Exception {
        World w = world();
        Files.write(w.dir.resolve("level.dat"), new byte[] { 1, 2, 3 });
        Page page = new Page();
        HttpResponse<String> r = page.send("POST", "open", map("path", w.dir));
        check(r.statusCode() == 500 && !Json.object(r.body()).get("error").equals("null"), "says something: " + r.body());
    }
}
