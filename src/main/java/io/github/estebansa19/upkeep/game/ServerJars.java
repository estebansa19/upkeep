package io.github.estebansa19.upkeep.game;

import io.github.estebansa19.upkeep.job.Job;
import io.github.estebansa19.upkeep.job.Moves;
import io.github.estebansa19.upkeep.web.Json;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Official Minecraft server jars, one folder per version under {@code <data>/servers/<version>/} (the server unpacks its
 * libraries there and keeps its eula.txt), plus the Java needed to run them.
 */
public final class ServerJars {
    private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String EULA_URL = "https://aka.ms/MinecraftEULA";

    private final Path root;

    public ServerJars(Path dataRoot) { this.root = dataRoot.resolve("servers"); }

    /** A server ready to run: jar folder and the Java to run it with. */
    public record Ready(String version, int dataVersion, Path dir, Path java) {}

    /** What is still missing before {@link #ready} works. {@code javaNeeded}: the Java version that server needs. */
    public record Status(String version, boolean downloaded, boolean eulaAccepted, int javaNeeded, boolean hasJava) {
        public boolean ready() { return downloaded && eulaAccepted && hasJava; }
    }

    record Java(Path exe, int major) {}

    private Path dir(String version) {
        if (!version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IllegalArgumentException("odd version name " + version);
        return root.resolve(version);
    }

    private Path jar(String version) { return dir(version).resolve("server.jar"); }

    private GameVersions.Installed describe(String version) {
        GameVersions.Installed jar = Files.isRegularFile(jar(version)) ? GameVersions.describe(jar(version)) : null;
        return jar != null && jar.id().equals(version) ? jar : null;
    }

    public Status status(String version) {
        GameVersions.Installed server = describe(version), client = server == null ? GameVersions.find(version) : null;
        int java = server != null ? javaNeeded(server.jar()) : client != null ? javaNeeded(client.jar()) : 21;
        return new Status(version, server != null, eulaAccepted(version), java, findJava(java) != null);
    }

    /** Everything needed to run the server for {@code version}, or an exception saying what is missing. */
    public Ready ready(String version) throws IOException {
        Status status = status(version);
        if (!status.downloaded()) throw new IOException("Sharp borders need the Minecraft " + version + " server, which isn't downloaded yet");
        if (!status.eulaAccepted()) throw new IOException("Accept the Minecraft EULA first");
        if (!status.hasJava()) throw new IOException(javaMissing(status));
        return new Ready(version, describe(version).dataVersion(), dir(version), findJava(status.javaNeeded()).exe());
    }

    private static String javaMissing(Status s) {
        return "The Minecraft " + s.version() + " server needs Java " + s.javaNeeded() + ". Your launcher installs it when you start that version once.";
    }

    private boolean eulaAccepted(String version) {
        Path f = dir(version).resolve("eula.txt");
        try {
            return Files.isRegularFile(f) && Files.readAllLines(f, StandardCharsets.UTF_8).stream().anyMatch(l -> l.trim().equals("eula=true"));
        } catch (IOException e) {
            return false;
        }
    }

    /** Writes the eula.txt the server checks. Only called when the person clicked the button that says so. */
    public void acceptEula(String version) throws IOException {
        Files.createDirectories(dir(version));
        Files.writeString(dir(version).resolve("eula.txt"), "# Accepted in Upkeep on " + LocalDate.now() + " (" + EULA_URL + ")\neula=true\n", StandardCharsets.UTF_8);
    }

    /** Downloads the official server jar from Mojang and checks its SHA-1 against Mojang's version file. */
    public void download(String version, Job job) throws IOException, InterruptedException {
        if (describe(version) != null) return;
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
        job.startPhase("Looking up Minecraft " + version, 0);
        Object versions = Json.object(getText(http, MANIFEST)).get("versions");
        String versionUrl = null;
        if (versions instanceof List<?> l)
            for (Object o : l) if (o instanceof Map<?, ?> m && version.equals(m.get("id"))) versionUrl = String.valueOf(m.get("url"));
        if (versionUrl == null) throw new IOException("Mojang doesn't list a version called " + version);
        Map<String, Object> server = serverDownload(Json.object(getText(http, versionUrl)));
        if (server == null) throw new IOException("Mojang has no server download for " + version);
        String url = String.valueOf(server.get("url")), sha1 = String.valueOf(server.get("sha1"));
        long size = ((Number) server.get("size")).longValue();
        job.startPhase("Downloading the Minecraft " + version + " server", size);
        Files.createDirectories(dir(version));
        Path tmp = dir(version).resolve("server.jar.part");
        try {
            HttpResponse<InputStream> r = http.send(request(url), HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() != 200) throw new IOException("Download failed: HTTP " + r.statusCode());
            MessageDigest md;
            try { md = MessageDigest.getInstance("SHA-1"); } catch (Exception e) { throw new IOException(e); }
            try (InputStream in = r.body(); OutputStream out = Files.newOutputStream(tmp)) {
                byte[] b = new byte[1 << 16];
                long done = 0;
                for (int n; (n = in.read(b)) > 0; ) { out.write(b, 0, n); md.update(b, 0, n); job.progress(done += n, size); }
            }
            if (!HexFormat.of().formatHex(md.digest()).equalsIgnoreCase(sha1)) throw new IOException("The download was damaged (SHA-1 mismatch). Try again.");
            Moves.move(tmp, jar(version), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp); // a failed or damaged download leaves nothing behind
        }
    }

    /** {@code downloads.server} of a Mojang version file: {url, sha1, size}, or null. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> serverDownload(Map<String, Object> versionJson) {
        if (versionJson.get("downloads") instanceof Map<?, ?> d && d.get("server") instanceof Map<?, ?> s
            && s.get("url") instanceof String && s.get("sha1") instanceof String && s.get("size") instanceof Number)
            return (Map<String, Object>) s;
        return null;
    }

    private static String getText(HttpClient http, String url) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(request(url), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " from " + URI.create(url).getHost());
        return r.body();
    }

    private static HttpRequest request(String url) throws IOException {
        URI u = URI.create(url);
        if (!"https".equals(u.getScheme()) || u.getHost() == null || !u.getHost().endsWith(".mojang.com")) throw new IOException("Unexpected download address " + url);
        return HttpRequest.newBuilder(u).timeout(Duration.ofMinutes(10)).header("User-Agent", "Upkeep").GET().build();
    }

    /** java_version from the jar's version.json (21 when it doesn't say). */
    private static int javaNeeded(Path jar) {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            var e = z.getEntry("version.json");
            if (e == null) return 21;
            try (InputStream in = z.getInputStream(e)) {
                Object v = Json.object(new String(in.readAllBytes(), StandardCharsets.UTF_8)).get("java_version");
                return v instanceof Number n ? n.intValue() : 21;
            }
        } catch (IOException | RuntimeException e) {
            return 21;
        }
    }

    /** A Java of at least {@code major}: the one running Upkeep, JAVA_HOME, or one a launcher installed. */
    private static Java findJava(int major) {
        String home = System.getProperty("user.home");
        String appData = Optional.ofNullable(System.getenv("APPDATA")).orElse(home + "/AppData/Roaming");
        String localAppData = Optional.ofNullable(System.getenv("LOCALAPPDATA")).orElse(home + "/AppData/Local");
        List<Path> homes = new ArrayList<>();
        homes.add(Paths.get(System.getProperty("java.home")));
        if (System.getenv("JAVA_HOME") != null) homes.add(Paths.get(System.getenv("JAVA_HOME")));
        for (Path root : List.of(Paths.get(appData, "PrismLauncher/java"), Paths.get(home, ".local/share/PrismLauncher/java"),
            Paths.get(home, "Library/Application Support/PrismLauncher/java"), Paths.get(appData, ".minecraft/runtime"),
            Paths.get(localAppData, "Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/runtime"),
            Paths.get(appData, "ModrinthApp/meta/java_versions")))
            if (Files.isDirectory(root))
                try (Stream<Path> s = Files.find(root, 4, (p, a) -> p.getFileName().toString().equals("release"))) {
                    s.forEach(r -> homes.add(r.getParent()));
                } catch (IOException ignored) {
                    // unreadable launcher folder
                }
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        for (Path h : homes) {
            Path exe = h.resolve(win ? "bin/java.exe" : "bin/java");
            int v = javaMajor(h);
            if (v >= major && Files.isRegularFile(exe)) return new Java(exe, v);
        }
        return null;
    }

    private static int javaMajor(Path javaHome) {
        if (javaHome.equals(Paths.get(System.getProperty("java.home")))) return Runtime.version().feature();
        try {
            for (String l : Files.readAllLines(javaHome.resolve("release"), StandardCharsets.UTF_8))
                if (l.startsWith("JAVA_VERSION=")) {
                    String v = l.substring(13).replace("\"", "").trim();
                    if (v.startsWith("1.")) v = v.substring(2);
                    return Integer.parseInt(v.split("[.+_-]")[0]);
                }
        } catch (IOException | RuntimeException ignored) {
            // not a usable Java
        }
        return 0;
    }
}
