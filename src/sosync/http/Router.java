package sosync.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import sosync.http.Ctx.ApiException;
import sosync.util.Json;
import sosync.util.Validation.ValidationException;

/** Minimal path router: register("POST", "/api/incidents/{id}/cancel", handler). */
public class Router implements HttpHandler {

    @FunctionalInterface
    public interface Handler {
        void handle(Ctx c) throws Exception;
    }

    private record Route(String method, String[] parts, Handler handler) {}

    private final List<Route> routes = new ArrayList<>();
    private final HttpHandler fallback;

    public Router(HttpHandler fallback) { this.fallback = fallback; }

    public Router on(String method, String pattern, Handler h) {
        routes.add(new Route(method, pattern.split("/"), h));
        return this;
    }

    @Override
    public void handle(HttpExchange ex) throws java.io.IOException {
        String path = ex.getRequestURI().getPath();
        if (!path.startsWith("/api/")) {
            fallback.handle(ex);
            return;
        }
        Ctx c = new Ctx(ex);
        try {
            securityHeaders(ex);
            // Basic CSRF defence: state-changing API calls must be JSON (forms can't send that cross-site).
            if (!c.method().equals("GET")) {
                String ct = ex.getRequestHeaders().getFirst("Content-Type");
                if (ct == null || !ct.toLowerCase().startsWith("application/json"))
                    throw new ApiException(415, "Content-Type must be application/json");
            }
            String[] parts = path.split("/");
            boolean pathMatched = false;
            for (Route r : routes) {
                if (!match(r.parts, parts, c.params)) continue;
                pathMatched = true;
                if (!r.method.equals(c.method())) { c.params.clear(); continue; }
                r.handler.handle(c);
                return;
            }
            throw new ApiException(pathMatched ? 405 : 404, pathMatched ? "Method not allowed" : "Not found");
        } catch (ValidationException v) {
            c.json(422, Map.of("error", v.getMessage(), "field", v.field));
        } catch (ApiException a) {
            c.json(a.status, a.field == null ? Map.of("error", a.getMessage()) : Map.of("error", a.getMessage(), "field", a.field));
        } catch (Exception e) {
            e.printStackTrace();
            c.json(500, Json.map("error", "Something went wrong on the server"));
        }
    }

    private static boolean match(String[] pattern, String[] path, Map<String, String> out) {
        if (pattern.length != path.length) return false;
        for (int i = 0; i < pattern.length; i++) {
            String p = pattern[i];
            if (p.startsWith("{") && p.endsWith("}")) out.put(p.substring(1, p.length() - 1), path[i]);
            else if (!p.equals(path[i])) { out.clear(); return false; }
        }
        return true;
    }

    static void securityHeaders(HttpExchange ex) {
        var h = ex.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "same-origin");
        h.set("X-Frame-Options", "DENY");
        h.set("Permissions-Policy", "geolocation=(self), microphone=(), camera=()");
        boolean https = ex instanceof com.sun.net.httpserver.HttpsExchange
                || "https".equalsIgnoreCase(ex.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        if (https) h.set("Strict-Transport-Security", "max-age=31536000");
        h.set("Content-Security-Policy", String.join("; ",
                "default-src 'self'",
                "script-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com",
                "style-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com https://fonts.googleapis.com",
                "font-src 'self' https://fonts.gstatic.com",
                "img-src 'self' data: https://*.tile.openstreetmap.org https://tile.openstreetmap.org https://cdnjs.cloudflare.com",
                "media-src 'self'",
                "connect-src 'self'",
                "frame-ancestors 'none'",
                "base-uri 'self'",
                "form-action 'self'"));
    }
}
