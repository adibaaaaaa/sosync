package sosync.http;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import sosync.util.Json;

/** Per-request helper around HttpExchange. */
public class Ctx {

    public static class ApiException extends RuntimeException {
        public final int status;
        public final String field;

        public ApiException(int status, String message) { this(status, message, null); }

        public ApiException(int status, String message, String field) {
            super(message);
            this.status = status;
            this.field = field;
        }
    }

    private static final int MAX_BODY = 256 * 1024;

    public final HttpExchange ex;
    public final Map<String, String> params = new HashMap<>();
    private Map<String, Object> body;
    /** Set by the auth layer. */
    public Object principal;

    public Ctx(HttpExchange ex) { this.ex = ex; }

    public String method() { return ex.getRequestMethod().toUpperCase(); }

    public String path() { return ex.getRequestURI().getPath(); }

    public String param(String k) { return params.get(k); }

    public long longParam(String k) {
        try { return Long.parseLong(params.get(k)); }
        catch (Exception e) { throw new ApiException(400, "Bad id"); }
    }

    public String query(String k) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return null;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            if (key.equals(k)) return eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    public Map<String, Object> body() {
        if (body != null) return body;
        try (InputStream in = ex.getRequestBody()) {
            byte[] data = in.readNBytes(MAX_BODY + 1);
            if (data.length > MAX_BODY) throw new ApiException(413, "Request too large");
            body = Json.parseObject(new String(data, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "Invalid JSON: " + e.getMessage());
        } catch (IOException e) {
            throw new ApiException(400, "Could not read request");
        }
        return body;
    }

    public String cookie(String name) {
        String header = ex.getRequestHeaders().getFirst("Cookie");
        if (header == null) return null;
        for (String part : header.split(";")) {
            String p = part.trim();
            if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        }
        return null;
    }

    public void setCookie(String value) {
        ex.getResponseHeaders().add("Set-Cookie", value);
    }

    public boolean isSecure() {
        String proto = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
        return "https".equalsIgnoreCase(proto) || ex instanceof com.sun.net.httpserver.HttpsExchange;
    }

    public void json(int status, Object payload) {
        byte[] out = Json.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(status, out);
    }

    public void send(int status, byte[] out) {
        try {
            ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                try (OutputStream os = ex.getResponseBody()) { os.write(out); }
            }
        } catch (IOException ignored) {
            // client went away
        } finally {
            ex.close();
        }
    }
}
