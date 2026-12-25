package io.github.estebansa19.upkeep;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Shows the page like an app: in a browser window without tabs or address bar. */
final class AppWindow {
    private AppWindow() {}

    static void open(String url) {
        Path browser = findBrowser();
        try {
            if (browser != null) {
                start(browser.toString(), "--app=" + url, "--window-size=1360,880");
                return;
            }
            openDefaultBrowser(url);
        } catch (IOException e) {
            System.out.println("Open this address in your browser: " + url);
        }
    }

    private static String os() { return System.getProperty("os.name", "").toLowerCase(); }

    private static void start(String... command) throws IOException {
        new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static void openDefaultBrowser(String url) throws IOException {
        if (os().contains("win")) start("rundll32", "url.dll,FileProtocolHandler", url);
        else start(os().contains("mac") ? "open" : "xdg-open", url);
    }

    /** An installed browser that has app windows (Firefox and Safari don't), or null. */
    private static Path findBrowser() {
        List<Path> candidates = new ArrayList<>();
        if (os().contains("win")) {
            for (String exe : List.of("Google/Chrome/Application/chrome.exe", "Microsoft/Edge/Application/msedge.exe", "BraveSoftware/Brave-Browser/Application/brave.exe"))
                for (String folder : List.of("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"))
                    if (System.getenv(folder) != null) candidates.add(Path.of(System.getenv(folder), exe));
        } else if (os().contains("mac")) {
            for (String app : List.of("Google Chrome", "Microsoft Edge", "Brave Browser", "Chromium")) candidates.add(Path.of("/Applications", app + ".app", "Contents/MacOS", app));
        } else if (System.getenv("PATH") != null) {
            for (String exe : List.of("google-chrome", "chromium", "chromium-browser", "microsoft-edge", "brave-browser"))
                for (String folder : System.getenv("PATH").split(File.pathSeparator)) candidates.add(Path.of(folder, exe));
        }
        return candidates.stream().filter(Files::isExecutable).findFirst().orElse(null);
    }
}
