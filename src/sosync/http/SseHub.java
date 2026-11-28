package sosync.http;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import sosync.util.Json;

/**
 * Server-Sent Events: pushes live updates to the citizen app and responder dashboard.
 * Replaces the old "query the database every 3 seconds" Timeline.
 */
public class SseHub {

    /** Who a stream belongs to: "user:12", "authority:3", or "track:CODE". */
    private record Client(String channel, BlockingQueue<String> queue) {}

    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();

    /** Blocks the calling (pool) thread for the life of the connection. */
    public void stream(HttpExchange ex, String channel) {
        Client c = new Client(channel, new LinkedBlockingQueue<>(500));
        clients.add(c);
        try {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Accel-Buffering", "no");
            ex.sendResponseHeaders(200, 0);
            OutputStream os = ex.getResponseBody();
            write(os, "retry: 3000\nevent: hello\ndata: {}\n\n");
            while (true) {
                String msg = c.queue.poll(20, TimeUnit.SECONDS);
                write(os, msg != null ? msg : ": keep-alive\n\n");
            }
        } catch (IOException | InterruptedException ignored) {
            // disconnected
        } finally {
            clients.remove(c);
            ex.close();
        }
    }

    private static void write(OutputStream os, String s) throws IOException {
        os.write(s.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    public void publish(String channel, String event, Object payload) {
        String frame = "event: " + event + "\ndata: " + Json.stringify(payload) + "\n\n";
        for (Client c : clients) {
            if (c.channel.equals(channel)) c.queue.offer(frame);
        }
    }

    public int connected() { return clients.size(); }

    /** True while at least one browser is listening on this channel (e.g. a station's dashboard is open). */
    public boolean isOnline(String channel) {
        for (Client c : clients) if (c.channel.equals(channel)) return true;
        return false;
    }
}
