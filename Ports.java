import com.sun.net.httpserver.HttpServer; import java.net.*; import java.util.*; import java.util.concurrent.*;
public class Ports { public static void main(String[] a) throws Exception {
  for (boolean load : new boolean[] { false, true }) {
    if (load) for (int i = 0; i < 8; i++) { Thread t = new Thread(() -> { double x = 0; while (true) x += Math.sin(x); }); t.setDaemon(true); t.start(); }
    Map<String, Integer> bind = new TreeMap<>(), ping = new TreeMap<>(); long slowest = 0;
    for (int n = 0; n < 150; n++) {
      HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0); s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      s.createContext("/", ex -> { try (ex) { ex.sendResponseHeaders(200, 2); ex.getResponseBody().write(new byte[] { 'o', 'k' }); } }); s.start(); int port = s.getAddress().getPort();
      String b; try (ServerSocket x = new ServerSocket()) { x.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)); b = "BOUND THOUGH TAKEN"; } catch (Exception e) { b = "refused: " + e; } bind.merge(b, 1, Integer::sum);
      long t = System.nanoTime(); String p; try { HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/").toURL().openConnection(Proxy.NO_PROXY); c.setConnectTimeout(500); c.setReadTimeout(2000); p = "" + c.getResponseCode(); c.getInputStream().readAllBytes(); } catch (Exception e) { p = "" + e; } slowest = Math.max(slowest, System.nanoTime() - t); ping.merge(p, 1, Integer::sum); s.stop(0); }
    System.out.println("load " + load + " bind " + bind + " ping " + ping + " slowest " + slowest / 1000000 + " ms"); } System.exit(0); } }
