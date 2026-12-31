package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.web.WebServer;

import java.net.URI;
import java.nio.file.Path;

import static io.github.estebansa19.upkeep.Tests.check;
import static io.github.estebansa19.upkeep.Tests.failure;
import static io.github.estebansa19.upkeep.Tests.same;

/** Starting Upkeep. */
final class MainTest {
    static void understandsItsOptions() {
        same(new Main.Options(Path.of("My World"), 9000, false, Path.of("data")), Main.parse("My World", "--port", "9000", "--no-window", "--data-dir", "data"), "options");
        same("--port needs a number up to 65000", failure(() -> Main.parse("--port")), "no value");
        same("--port needs a number up to 65000", failure(() -> Main.parse("--port", "http")), "not a number");
        same("Unknown option --colour", failure(() -> Main.parse("--colour")), "typo");
    }

    static void aSecondStartFindsTheFirst() throws Exception {
        WebServer first = new WebServer(Tests.folder());
        first.start(0);
        int port = URI.create(first.url()).getPort();
        same(first.url(), Main.findRunning(port), "running");
        check(Main.findRunning(port + 10) == null, "nothing there");
    }

    /** Virtual threads share one real thread per core, so a few busy requests would keep all others waiting. They aren't in this list. */
    static void requestsAreAnsweredByRealThreads() throws Exception {
        WebServer server = new WebServer(Tests.folder());
        server.start(0);
        Main.findRunning(URI.create(server.url()).getPort());
        check(Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("web-")), "real threads");
    }
}
