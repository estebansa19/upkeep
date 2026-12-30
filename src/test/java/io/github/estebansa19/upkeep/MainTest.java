package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.web.WebServer;

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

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

    /** Virtual threads share one real thread per core, so a few busy ones would keep everybody waiting. */
    static void aBusyUpkeepStillAnswers() throws Exception {
        WebServer busy = new WebServer(Tests.folder());
        busy.start(0);
        AtomicBoolean done = new AtomicBoolean();
        for (int i = 0; i < 2 * Runtime.getRuntime().availableProcessors(); i++) Thread.startVirtualThread(() -> { while (!done.get()) Thread.onSpinWait(); });
        try {
            same(busy.url(), Main.findRunning(URI.create(busy.url()).getPort()), "found");
        } finally {
            done.set(true);
        }
    }
}
