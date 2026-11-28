package sosync;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import sosync.api.Api;
import sosync.http.Router;
import sosync.http.SseHub;
import sosync.http.StaticHandler;
import sosync.service.Config;
import sosync.service.DispatchService;
import sosync.service.NotificationService;
import sosync.service.PushService;
import sosync.service.Seed;
import sosync.service.Store;

/**
 * SOSync server: one-tap emergency help.
 *   java -cp out sosync.Main
 * Serves the citizen app (/app), responder dashboard (/dashboard) and JSON API (/api).
 */
public class Main {

    public static void main(String[] args) throws Exception {
        Path home = Path.of(System.getProperty("sosync.home", ".")).toAbsolutePath().normalize();
        Config cfg = new Config(home.resolve("sosync.properties"));
        int port = cfg.getInt("PORT", 8080);

        Store store = new Store(home.resolve(cfg.get("DATA_FILE", "data/sosync.json")));
        if (cfg.getBool("SEED_DEMO", true)) Seed.run(store);

        SseHub hub = new SseHub();
        NotificationService notifier = new NotificationService(cfg);
        PushService push = new PushService(store, cfg);
        DispatchService dispatch = new DispatchService(store, hub, notifier, push, cfg);

        Router router = new Router(new StaticHandler(home.resolve("web")));
        Api api = new Api(store, dispatch, notifier, push, hub, cfg);
        api.register(router);

        // Watchdog: re-route alerts nobody accepted, escalate to the control room; plus housekeeping.
        ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sosync-timers");
            t.setDaemon(true);
            return t;
        });
        timers.scheduleWithFixedDelay(safe(dispatch::tick), 5, 5, TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(safe(store::backup), 0, 6, TimeUnit.HOURS);
        timers.scheduleWithFixedDelay(safe(api::sweep), 1, 1, TimeUnit.HOURS);
        Runtime.getRuntime().addShutdownHook(new Thread(store::save));

        // Virtual threads: each open live-update stream costs almost nothing.
        var executor = Executors.newVirtualThreadPerTaskExecutor();

        HttpServer http = HttpServer.create(new InetSocketAddress(port), 0);
        http.createContext("/", router);
        http.setExecutor(executor);
        http.start();

        System.out.println();
        System.out.println("  SOSync is running");
        System.out.println("  Website    http://localhost:" + port + "/");
        System.out.println("  Citizen    http://localhost:" + port + "/app");
        System.out.println("  Responder  http://localhost:" + port + "/dashboard");
        System.out.println("  Control    http://localhost:" + port + "/admin");
        System.out.println("  Contact alerts: " + (notifier.live() ? "LIVE via Twilio" : "demo mode (no Twilio keys)"));

        // Optional HTTPS so phones on the same Wi-Fi get GPS (browsers only allow it on secure pages).
        Path ks = home.resolve(cfg.get("TLS_KEYSTORE", "data/sosync.p12"));
        if (Files.exists(ks)) {
            int tlsPort = cfg.getInt("TLS_PORT", 8443);
            char[] pass = cfg.get("TLS_PASSWORD", "sosync-dev").toCharArray();
            KeyStore store2 = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(ks)) { store2.load(in, pass); }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(store2, pass);
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(kmf.getKeyManagers(), null, null);
            HttpsServer https = HttpsServer.create(new InetSocketAddress(tlsPort), 0);
            https.setHttpsConfigurator(new HttpsConfigurator(ssl));
            https.createContext("/", router);
            https.setExecutor(executor);
            https.start();
            for (String[] ip : lanAddresses()) {
                System.out.println("  On your phone  https://" + ip[0] + ":" + tlsPort + "/app   (" + ip[1] + ")");
            }
        }
        System.out.println();
    }

    /** [ip, adapter name] for each LAN address; Wi-Fi adapters listed first. */
    private static Runnable safe(Runnable r) {
        return () -> {
            try { r.run(); } catch (Exception e) { System.err.println("[timer] " + e); }
        };
    }

    private static java.util.List<String[]> lanAddresses() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) {
                        out.add(new String[]{a.getHostAddress(), ni.getDisplayName()});
                    }
                }
            }
        } catch (Exception ignored) {}
        out.sort(java.util.Comparator.comparingInt(x -> x[1].toLowerCase().matches(".*(wi-?fi|wireless|wlan).*") ? 0 : 1));
        return out;
    }
}
