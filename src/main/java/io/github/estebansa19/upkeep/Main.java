package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.web.Json;
import io.github.estebansa19.upkeep.web.WebServer;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Starts Upkeep and shows its window. A second start shows another window of the one already running. */
public final class Main {
    public static final String VERSION = Main.class.getPackage().getImplementationVersion() != null
        ? Main.class.getPackage().getImplementationVersion() : "dev";

    private static final String USAGE = """
        Usage: java -jar upkeep.jar [world folder] [options]
          --no-window     only serve the page and keep running until Ctrl+C
          --port N        port of the page (default 8765)
          --data-dir DIR  where choices and the map cache are stored (default ~/Upkeep)
          --version       print the version""";
    /** How long the page may be gone before Upkeep quits: a reload takes less. */
    private static final Duration PAGE_GONE = Duration.ofSeconds(8);
    private static final Duration FIRST_PAGE = Duration.ofMinutes(2);

    private Main() {}

    record Options(Path world, int port, boolean window, Path data) {}

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--version")) { System.out.println("Upkeep " + VERSION); return; }
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            System.out.println((e.getMessage() == null ? "" : e.getMessage() + "\n") + "Upkeep " + VERSION + "\n" + USAGE);
            System.exit(e.getMessage() == null ? 0 : 2);
            return;
        }
        String url = options.window() ? findRunning(options.port()) : null;
        WebServer server = null;
        if (url == null) {
            server = new WebServer(options.data());
            server.start(options.port());
            if (options.world() == null) server.prepareWorlds();
            url = server.url();
        }
        if (options.world() != null) openWorld(url, options.world().toAbsolutePath().normalize());
        System.out.println("Upkeep " + VERSION + " is running at " + url);
        if (options.window()) AppWindow.open(url);
        if (server == null) return;
        if (options.window()) waitUntilUnused(server);
        else Thread.currentThread().join();
        System.exit(0);
    }

    /** Throws IllegalArgumentException: with a message when something is wrong, without one for --help. */
    static Options parse(String... args) {
        Path world = null, data = Path.of(System.getProperty("user.home"), "Upkeep");
        int port = 8765;
        boolean window = true;
        for (int i = 0; i < args.length; i++) {
            String next = i + 1 < args.length ? args[i + 1] : null;
            switch (args[i]) {
                case "-h", "--help" -> throw new IllegalArgumentException();
                case "--no-window", "--no-browser" -> window = false;
                case "--port" -> {
                    if (next == null || !next.matches("\\d{1,5}") || Integer.parseInt(next) > 65_000) throw new IllegalArgumentException("--port needs a number up to 65000");
                    port = Integer.parseInt(next);
                    i++;
                }
                case "--data-dir" -> {
                    if (next == null) throw new IllegalArgumentException("--data-dir needs a folder");
                    data = Path.of(next);
                    i++;
                }
                default -> {
                    if (args[i].startsWith("--")) throw new IllegalArgumentException("Unknown option " + args[i]);
                    world = Path.of(args[i]);
                }
            }
        }
        return new Options(world, port, window, data);
    }

    /** Returns once no page has been open for a while and nothing is being written. */
    private static void waitUntilUnused(WebServer server) throws InterruptedException {
        long quitAt = System.nanoTime() + FIRST_PAGE.toNanos();
        while (System.nanoTime() < quitAt) {
            if (server.inUse()) quitAt = System.nanoTime() + PAGE_GONE.toNanos();
            Thread.sleep(500);
        }
    }

    /** The address of an Upkeep already running on one of the ports this one would try, or null. */
    static String findRunning(int port) {
        for (int p = port; p <= port + 3; p++) {
            long t0 = System.nanoTime(); boolean free = isFree(p); System.out.println("DIAG port " + p + " free " + free + " after " + (System.nanoTime() - t0) / 1000000 + " ms");
            if (free) continue;
            String url = "http://127.0.0.1:" + p + "/";
            try {
                if (send(url + WebServer.PING.substring(1), null, null).equals(WebServer.PING_REPLY)) return url;
                System.out.println("DIAG other answer");
            } catch (IOException ignored) {
                System.out.println("DIAG " + ignored + " after " + (System.nanoTime() - t0) / 1000000 + " ms");
                // nothing (or something else) on that port
            }
        }
        return null;
    }

    /** Windows takes half a second to say that nobody answers on a port, and no time at all to say that it can be used. */
    private static boolean isFree(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return true;
        } catch (IOException taken) {
            return false;
        }
    }

    private static void openWorld(String url, Path world) {
        try {
            Matcher token = Pattern.compile("name=\"upkeep-token\" content=\"([^\"]+)\"").matcher(send(url, null, null));
            if (token.find()) send(url + "api/open", token.group(1), Json.write(Map.of("path", world)));
        } catch (IOException e) {
            System.out.println("Could not open " + world + ": " + e.getMessage());
        }
    }

    /** GET, or POST when there is a body. Throws when the answer isn't a success. */
    private static String send(String url, String token, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(500);
        c.setReadTimeout(body == null ? 2_000 : 60_000);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("X-Upkeep-Token", token);
            c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
        boolean ok = c.getResponseCode() == 200;
        try (var in = ok ? c.getInputStream() : c.getErrorStream()) {
            String answer = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (!ok) throw new IOException(answer.startsWith("{") ? String.valueOf(Json.object(answer).get("error")) : "HTTP " + c.getResponseCode());
            return answer;
        }
    }
}
