package io.github.estebansa19.upkeep.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.estebansa19.upkeep.Main;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

/**
 * Serves the page and its API to this computer only. Every API call needs a token that only the page knows, so other sites
 * open in the browser can't use it.
 */
public final class WebServer {
    public static final String PING = "/upkeep-ping", PING_REPLY = "upkeep";
    private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8",
        "css", "text/css; charset=utf-8", "svg", "image/svg+xml");

    /** Milliseconds between two looks at what doesn't announce itself, like Minecraft opening the world. */
    private static final int LOOK_AGAIN = 200;
    /** While a world is read or written there is something new all the time. */
    private static final int SHORTEST_PAUSE = 15;

    private final Api api;
    private final String token = newToken();
    private final AtomicInteger openPages = new AtomicInteger();
    private HttpServer server;

    public WebServer(Path data) { this.api = new Api(data); }

    private static String newToken() {
        byte[] random = new byte[18];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    /** Listens on {@code port}, one of the next three, or else any free one. */
    public void start(int port) throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // otherwise small answers can wait 40 ms
        for (int p : new int[] { port, port + 1, port + 2, port + 3, 0 }) {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), p), 0);
                break;
            } catch (IOException taken) {
                if (p == 0) throw taken;
            }
        }
        server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().name("web-", 1).factory())); // not virtual ones: a few that work hard would keep all others waiting
        server.createContext("/", this::handle);
        server.start();
    }

    /** Looks for the worlds while the browser opens. */
    public void prepareWorlds() { api.prepareWorlds(); }

    private int port() { return server.getAddress().getPort(); }

    public String url() { return "http://127.0.0.1:" + port() + "/"; }

    /** Whether a page is open, or something is still being written. */
    public boolean inUse() { return openPages.get() > 0 || api.busy(); }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String host = ex.getRequestHeaders().getFirst("Host"), path = ex.getRequestURI().getPath();
            if (!("127.0.0.1:" + port()).equals(host) && !("localhost:" + port()).equals(host)) { send(ex, 403, "text/plain", bytes("forbidden host")); return; }
            if (path.equals(PING)) { send(ex, 200, "text/plain", bytes(PING_REPLY)); return; } // lets a second start find this one
            if (!path.startsWith("/api/")) { sendPageFile(ex, path.equals("/") ? "/index.html" : path); return; }
            Map<String, String> query = query(ex);
            if (!token.equals(ex.getRequestHeaders().getFirst("X-Upkeep-Token")) && !token.equals(query.get("token"))) { send(ex, 403, "text/plain", bytes("missing token")); return; }
            if (path.equals("/api/events")) sendEvents(ex);
            else callApi(ex, path.substring(5), query);
        }
    }

    private void callApi(HttpExchange ex, String route, Map<String, String> query) throws IOException {
        Api.Handler handler = api.routes.get(ex.getRequestMethod() + " " + route);
        if (handler == null) { sendJson(ex, 404, Map.of("error", "There is no " + ex.getRequestMethod() + " " + route)); return; }
        Object answer;
        try {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            answer = handler.answer(new Request(query, body.isEmpty() ? Map.of() : Json.object(body)));
        } catch (Request.Bad | IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", String.valueOf(e.getMessage())));
            return;
        } catch (Exception e) {
            sendJson(ex, 500, Map.of("error", e.getMessage() == null ? e.toString() : e.getMessage()));
            return;
        }
        if (answer instanceof Api.File file) send(ex, 200, file.type(), file.bytes());
        else sendJson(ex, 200, answer);
    }

    /** Sends the state whenever it changes, for as long as the page is open. */
    private void sendEvents(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, 0);
        openPages.incrementAndGet();
        try (OutputStream out = ex.getResponseBody()) {
            String last = "";
            long changes = 0;
            for (int quiet = 0; ; changes = api.changed.await(changes, LOOK_AGAIN)) {
                String now = Json.write(api.state());
                if (!now.equals(last)) out.write(bytes("data: " + now + "\n\n"));
                else if (++quiet % 10 == 0) out.write(bytes(":\n\n")); // fails once the page is gone
                last = now;
                out.flush();
                Thread.sleep(SHORTEST_PAUSE);
            }
        } catch (IOException | InterruptedException pageClosed) {
            // that's how it ends
        } finally {
            openPages.decrementAndGet();
        }
    }

    private void sendPageFile(HttpExchange ex, String path) throws IOException {
        byte[] content = pageFile(path);
        if (content == null) { send(ex, 404, "text/plain", bytes("not found")); return; }
        if (path.equals("/index.html"))
            content = bytes(new String(content, StandardCharsets.UTF_8).replace("{{TOKEN}}", token).replace("{{VERSION}}", Main.VERSION));
        ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' blob: data:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        send(ex, 200, TYPES.getOrDefault(path.substring(path.lastIndexOf('.') + 1), "application/octet-stream"), content);
    }

    /** A file of the page: from the jar, or straight from the source folder when developing ({@code -Dupkeep.web=src/main/resources/web}). */
    private static byte[] pageFile(String path) throws IOException {
        if (path.contains("..") || path.endsWith("/")) return null;
        String source = System.getProperty("upkeep.web");
        if (source != null) return Files.isRegularFile(Path.of(source + path)) ? Files.readAllBytes(Path.of(source + path)) : null;
        try (InputStream in = WebServer.class.getResourceAsStream("/web" + path)) { return in == null ? null : in.readAllBytes(); }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new HashMap<>();
        String query = ex.getRequestURI().getRawQuery();
        for (String pair : query == null ? new String[0] : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    private static void sendJson(HttpExchange ex, int status, Object answer) throws IOException {
        byte[] json = bytes(Json.write(answer));
        String accepts = ex.getRequestHeaders().getFirst("Accept-Encoding");
        if (json.length > 4096 && accepts != null && accepts.contains("gzip")) {
            ByteArrayOutputStream zipped = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(zipped)) { gz.write(json); }
            json = zipped.toByteArray();
            ex.getResponseHeaders().set("Content-Encoding", "gzip");
        }
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, status, "application/json; charset=utf-8", json);
    }

    private static void send(HttpExchange ex, int status, String type, byte[] content) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, content.length == 0 ? -1 : content.length);
        if (content.length > 0) ex.getResponseBody().write(content);
    }
}
