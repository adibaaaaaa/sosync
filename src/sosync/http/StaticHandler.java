package sosync.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Serves the website / PWA from the web/ folder. */
public class StaticHandler implements HttpHandler {

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("webmanifest", "application/manifest+json"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("txt", "text/plain; charset=utf-8"));

    private final Path root;

    public StaticHandler(Path root) { this.root = root.toAbsolutePath().normalize(); }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            Router.securityHeaders(ex);
            String method = ex.getRequestMethod();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            String p = ex.getRequestURI().getPath();
            if (p.endsWith("/")) p += "index.html";
            Path file = root.resolve(p.substring(1)).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                // Pretty URLs: /app -> app.html
                Path html = root.resolve(p.substring(1) + ".html").normalize();
                if (html.startsWith(root) && Files.isRegularFile(html)) file = html;
                else {
                    Path custom = root.resolve("404.html");
                    byte[] nf = Files.isRegularFile(custom) ? Files.readAllBytes(custom)
                            : "<!doctype html><title>Not found</title><p>Page not found. <a href=\"/\">Go home</a>".getBytes();
                    ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    ex.sendResponseHeaders(404, nf.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(nf); }
                    return;
                }
            }
            String name = file.getFileName().toString();
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
            ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
            // HTML, JS, CSS and the service worker must revalidate so updates ship instantly.
            boolean longCache = ext.equals("mp3") || ext.equals("png");
            ex.getResponseHeaders().set("Cache-Control", longCache ? "public, max-age=604800" : "no-cache");
            if (name.equals("sw.js")) ex.getResponseHeaders().set("Service-Worker-Allowed", "/");
            byte[] data = Files.readAllBytes(file);
            if (method.equals("HEAD")) {
                ex.sendResponseHeaders(200, -1);
                return;
            }
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(data); }
        } finally {
            ex.close();
        }
    }
}
