package sosync.util;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Sliding-window limiter: at most {@code max} hits per key within {@code windowMs}. */
public final class RateLimiter {

    private final int max;
    private final long windowMs;
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public RateLimiter(int max, long windowMs) {
        this.max = max;
        this.windowMs = windowMs;
    }

    /** Records a hit and returns true if it is allowed. */
    public boolean allow(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < now - windowMs) q.pollFirst();
            if (q.size() >= max) return false;
            q.addLast(now);
            return true;
        }
    }

    /** Seconds until the next hit would be allowed (0 if allowed now). */
    public long retryAfterSec(String key) {
        Deque<Long> q = hits.get(key);
        if (q == null) return 0;
        synchronized (q) {
            if (q.size() < max || q.isEmpty()) return 0;
            return Math.max(1, (q.peekFirst() + windowMs - System.currentTimeMillis()) / 1000);
        }
    }

    public void reset(String key) { hits.remove(key); }

    /** Drop idle keys so memory doesn't grow forever. */
    public void sweep() {
        long cutoff = System.currentTimeMillis() - windowMs;
        hits.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || e.getValue().peekLast() < cutoff;
            }
        });
    }
}
