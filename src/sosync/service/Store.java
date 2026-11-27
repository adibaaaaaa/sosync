package sosync.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import sosync.model.Authority;
import sosync.model.Incident;
import sosync.model.User;
import sosync.util.Json;

/**
 * Embedded JSON-file database. Replaces the MySQL server (which needed a hard-coded root
 * password), so the app runs anywhere with just `java`. All access is synchronized.
 */
public class Store {

    public static class Session implements Json.Serializable {
        public String token;
        public String role; // user | authority
        public long subjectId;
        public long expiresAt;

        public Map<String, Object> toJson() {
            return Json.map("token", token, "role", role, "subjectId", subjectId, "expiresAt", expiresAt);
        }

        static Session from(Map<String, Object> m) {
            Session s = new Session();
            s.token = Json.str(m, "token");
            s.role = Json.str(m, "role");
            s.subjectId = Json.lng(m, "subjectId", 0);
            s.expiresAt = Json.lng(m, "expiresAt", 0);
            return s;
        }
    }

    private final Path file;
    private final List<User> users = new ArrayList<>();
    private final List<Authority> authorities = new ArrayList<>();
    private final List<Incident> incidents = new ArrayList<>();
    private final List<Session> sessions = new ArrayList<>();
    private long nextUserId = 1, nextAuthorityId = 1, nextIncidentId = 1;

    public Store(Path file) {
        this.file = file;
        load();
    }

    // ---------------------------------------------------------------- persist

    private synchronized void load() {
        if (!Files.exists(file)) return;
        try {
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            for (Object o : Json.list(root, "users")) users.add(User.from(Json.obj(o)));
            for (Object o : Json.list(root, "authorities")) authorities.add(Authority.from(Json.obj(o)));
            for (Object o : Json.list(root, "incidents")) incidents.add(Incident.from(Json.obj(o)));
            long now = System.currentTimeMillis();
            for (Object o : Json.list(root, "sessions")) {
                Session s = Session.from(Json.obj(o));
                if (s.expiresAt > now) sessions.add(s);
            }
            nextUserId = users.stream().mapToLong(u -> u.id).max().orElse(0) + 1;
            nextAuthorityId = authorities.stream().mapToLong(a -> a.id).max().orElse(0) + 1;
            nextIncidentId = incidents.stream().mapToLong(i -> i.id).max().orElse(0) + 1;
        } catch (Exception e) {
            throw new IllegalStateException("Could not read database " + file + ": " + e.getMessage(), e);
        }
    }

    public synchronized void save() {
        Map<String, Object> root = Json.map(
                "version", 1, "users", users, "authorities", authorities,
                "incidents", incidents, "sessions", sessions);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, Json.stringify(root), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("[store] save failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ users

    public synchronized User addUser(User u) {
        u.id = nextUserId++;
        u.createdAt = System.currentTimeMillis();
        users.add(u);
        save();
        return u;
    }

    public synchronized Optional<User> user(long id) {
        return users.stream().filter(u -> u.id == id).findFirst();
    }

    public synchronized Optional<User> userByUsername(String username) {
        return users.stream().filter(u -> u.username.equalsIgnoreCase(username)).findFirst();
    }

    public synchronized boolean usernameTaken(String username) {
        return userByUsername(username).isPresent() || authorityByUsername(username).isPresent();
    }

    public synchronized int userCount() { return users.size(); }

    // ------------------------------------------------------------ authorities

    public synchronized Authority addAuthority(Authority a) {
        a.id = nextAuthorityId++;
        a.createdAt = System.currentTimeMillis();
        authorities.add(a);
        save();
        return a;
    }

    public synchronized Optional<Authority> authority(long id) {
        return authorities.stream().filter(a -> a.id == id).findFirst();
    }

    public synchronized Optional<Authority> authorityByUsername(String username) {
        return authorities.stream().filter(a -> a.username.equalsIgnoreCase(username)).findFirst();
    }

    public synchronized List<Authority> authorities(Predicate<Authority> filter) {
        return authorities.stream().filter(filter).toList();
    }

    // -------------------------------------------------------------- incidents

    public synchronized Incident addIncident(Incident i) {
        i.id = nextIncidentId++;
        incidents.add(i);
        save();
        return i;
    }

    public synchronized Optional<Incident> incident(long id) {
        return incidents.stream().filter(i -> i.id == id).findFirst();
    }

    public synchronized Optional<Incident> incidentByShareCode(String code) {
        return incidents.stream().filter(i -> code.equals(i.shareCode)).findFirst();
    }

    /** Newest first. */
    public synchronized List<Incident> incidents(Predicate<Incident> filter) {
        return incidents.stream().filter(filter)
                .sorted(Comparator.comparingLong((Incident i) -> i.createdAt).reversed()).toList();
    }

    // --------------------------------------------------------------- sessions

    public synchronized Session addSession(Session s) {
        sessions.add(s);
        save();
        return s;
    }

    public synchronized Optional<Session> session(String token) {
        if (token == null) return Optional.empty();
        long now = System.currentTimeMillis();
        return sessions.stream().filter(s -> s.token.equals(token) && s.expiresAt > now).findFirst();
    }

    public synchronized void removeSession(String token) {
        sessions.removeIf(s -> s.token.equals(token));
        save();
    }
}
