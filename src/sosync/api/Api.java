package sosync.api;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import sosync.emergency.EmergencyTypes;
import sosync.emergency.ServiceType;
import sosync.emergency.Structure;
import sosync.http.Ctx;
import sosync.http.Ctx.ApiException;
import sosync.http.Router;
import sosync.http.SseHub;
import sosync.model.Authority;
import sosync.model.Incident;
import sosync.model.User;
import sosync.service.Config;
import sosync.service.DispatchService;
import sosync.service.NotificationService;
import sosync.service.PushService;
import sosync.service.Store;
import sosync.util.Geo;
import sosync.util.Json;
import sosync.util.Passwords;
import sosync.util.RateLimiter;
import sosync.util.Validation;

/** Every /api route lives here. */
public class Api {

    public static final List<String> DISTRICTS = List.of("Bagerhat", "Bandarban", "Barguna", "Barishal", "Bhola", "Bogura",
            "Brahmanbaria", "Chandpur", "Chapai Nawabganj", "Chattogram", "Chuadanga", "Cox's Bazar", "Cumilla", "Dhaka",
            "Dinajpur", "Faridpur", "Feni", "Gaibandha", "Gazipur", "Gopalganj", "Habiganj", "Jamalpur", "Jashore",
            "Jhalokathi", "Jhenaidah", "Joypurhat", "Khagrachhari", "Khulna", "Kishoreganj", "Kurigram", "Kushtia",
            "Lakshmipur", "Lalmonirhat", "Madaripur", "Magura", "Manikganj", "Meherpur", "Moulvibazar", "Munshiganj",
            "Mymensingh", "Naogaon", "Narail", "Narayanganj", "Narsingdi", "Natore", "Netrokona", "Nilphamari",
            "Noakhali", "Pabna", "Panchagarh", "Patuakhali", "Pirojpur", "Rajbari", "Rajshahi", "Rangamati", "Rangpur",
            "Satkhira", "Shariatpur", "Sherpur", "Sirajganj", "Sunamganj", "Sylhet", "Tangail", "Thakurgaon");

    private static final String COOKIE = "sosync_session";
    private static final long SESSION_DAYS = 30;
    private static final int MAX_CONTACTS = 5;
    private static final long MIN = 60_000L, HOUR = 60 * MIN, DAY = 24 * HOUR;

    private final Store store;
    private final DispatchService dispatch;
    private final NotificationService notifier;
    private final PushService push;
    private final SseHub hub;
    private final Config cfg;
    private final boolean trustProxy;
    private final String adminUsername;
    private final long startedAt = System.currentTimeMillis();
    private final SecureRandom rng = new SecureRandom();

    // Abuse protection
    private final RateLimiter loginLimit = new RateLimiter(8, 15 * MIN);      // per IP + username
    private final RateLimiter registerLimit = new RateLimiter(5, HOUR);       // per IP
    private final RateLimiter otpLimit = new RateLimiter(5, HOUR);            // per account
    private final RateLimiter sosLimit = new RateLimiter(8, DAY);             // per citizen
    private final RateLimiter writeLimit = new RateLimiter(240, MIN);         // per IP, any write

    public Api(Store store, DispatchService dispatch, NotificationService notifier, PushService push, SseHub hub, Config cfg) {
        this.store = store;
        this.dispatch = dispatch;
        this.notifier = notifier;
        this.push = push;
        this.hub = hub;
        this.cfg = cfg;
        this.trustProxy = cfg.getBool("TRUST_PROXY", false);
        this.adminUsername = cfg.get("ADMIN_USERNAME", "admin").toLowerCase();
        setupAdmin();
    }

    /** Control-room login. Password from ADMIN_PASSWORD, or generated once and printed at first start. */
    private void setupAdmin() {
        String configured = cfg.get("ADMIN_PASSWORD", null);
        String hash = store.meta("adminHash");
        if (configured != null) {
            if (hash == null || !Passwords.verify(configured, hash)) store.setMeta("adminHash", Passwords.hash(configured));
        } else if (hash == null) {
            String generated = Passwords.token(9);
            store.setMeta("adminHash", Passwords.hash(generated));
            System.out.println("[admin] control room login created -> username: " + adminUsername + "  password: " + generated);
            System.out.println("[admin] (shown once; set ADMIN_PASSWORD to choose your own)");
        }
    }

    public void sweep() {
        for (RateLimiter r : List.of(loginLimit, registerLimit, otpLimit, sosLimit, writeLimit)) r.sweep();
    }

    public void register(Router r) {
        r.on("GET", "/api/health", this::health)
         .on("GET", "/api/meta", this::meta)
         .on("POST", "/api/auth/register", this::register)
         .on("POST", "/api/auth/login", this::login)
         .on("POST", "/api/auth/logout", this::logout)
         .on("POST", "/api/auth/verify-phone", this::verifyPhone)
         .on("POST", "/api/auth/resend-code", this::resendCode)
         .on("GET", "/api/me", this::me)
         .on("PUT", "/api/me", this::updateMe)
         .on("GET", "/api/stream", this::stream)
         .on("GET", "/api/push/key", c -> c.json(200, Json.map("key", push.publicKey())))
         .on("POST", "/api/push/subscribe", this::pushSubscribe)
         // citizen
         .on("POST", "/api/incidents", this::raise)
         .on("GET", "/api/incidents", this::myIncidents)
         .on("GET", "/api/incidents/{id}", this::myIncident)
         .on("POST", "/api/incidents/{id}/location", this::location)
         .on("POST", "/api/incidents/{id}/resolve", this::resolve)
         .on("POST", "/api/incidents/{id}/cancel", this::cancel)
         // responder
         .on("GET", "/api/authority/incidents", this::stationIncidents)
         .on("POST", "/api/authority/incidents/{id}/{action}", this::respond)
         .on("GET", "/api/authority/stats", this::stats)
         // control room
         .on("GET", "/api/admin/overview", this::adminOverview)
         .on("POST", "/api/admin/stations/{id}/{action}", this::adminStation)
         .on("POST", "/api/admin/users/{id}/{action}", this::adminUser)
         .on("POST", "/api/admin/incidents/{id}/assign", this::adminAssign)
         .on("POST", "/api/admin/incidents/{id}/close", this::adminCloseIncident)
         // public tracking link for emergency contacts
         .on("GET", "/api/track/{code}", this::track)
         .on("GET", "/api/track/{code}/stream", this::trackStream);
    }

    // ================================================================= common

    private String ip(Ctx c) {
        if (trustProxy) {
            String fwd = c.ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (fwd != null && !fwd.isBlank()) return fwd.split(",")[0].trim();
        }
        return c.ex.getRemoteAddress().getAddress().getHostAddress();
    }

    private void limit(RateLimiter l, String key, String message) {
        if (!l.allow(key)) throw new ApiException(429, message + " Try again in " + Math.max(1, l.retryAfterSec(key) / 60) + " min.");
    }

    private void health(Ctx c) {
        c.json(200, Json.map("ok", true, "uptimeSec", (System.currentTimeMillis() - startedAt) / 1000,
                "liveConnections", hub.connected(), "notifications", notifier.live() ? "live" : "demo"));
    }

    private void meta(Ctx c) {
        List<Map<String, Object>> types = new ArrayList<>();
        for (Structure s : EmergencyTypes.all()) types.add(EmergencyTypes.describe(s));
        Map<String, Object> services = new LinkedHashMap<>();
        for (ServiceType s : ServiceType.values()) {
            services.put(s.name(), Json.map("label", s.label, "institution", s.institution,
                    "hotline", cfg.get("HOTLINE_" + s.name(), cfg.get("HOTLINE_DEFAULT", "999"))));
        }
        c.json(200, Json.map(
                "types", types, "services", services, "districts", DISTRICTS,
                "hotline", cfg.get("HOTLINE_DEFAULT", "999"),
                "hotlineName", cfg.get("HOTLINE_NAME", "National Emergency Service"),
                "notifications", notifier.live() ? "live" : "demo",
                "demoAccounts", cfg.getBool("SEED_DEMO", true)));
    }

    // =================================================================== auth

    private void register(Ctx c) {
        limit(registerLimit, ip(c), "Too many sign-ups from this network.");
        Map<String, Object> b = c.body();
        String role = Json.str(b, "role");
        String username = Validation.username(Json.str(b, "username"));
        String password = Validation.password(Json.str(b, "password"));
        if (store.usernameTaken(username) || username.equals(adminUsername)) throw new ApiException(409, "That username is taken", "username");

        if ("authority".equals(role)) {
            Authority a = new Authority();
            a.username = username;
            a.passwordHash = Passwords.hash(password);
            a.service = ServiceType.fromInstitution(Json.str(b, "service"));
            if (a.service == null) throw new ApiException(422, "Choose Hospital, Police Station or Fire Service", "service");
            a.name = Validation.required(Json.str(b, "name"), "name", "Station name");
            a.phone = Validation.phone(Json.str(b, "phone"), "phone");
            a.email = Validation.email(Json.str(b, "email"), false);
            a.address = Json.str(b, "address");
            a.district = district(Json.str(b, "district"));
            a.lat = Json.dbl(b, "lat");
            a.lng = Json.dbl(b, "lng");
            if (!Geo.valid(a.lat, a.lng)) { a.lat = null; a.lng = null; }
            a.totalUnits = (int) Math.max(1, Math.min(500, Json.lng(b, "totalUnits", 5)));
            a.status = Authority.Status.REVIEW;
            store.addAuthority(a);
            hub.publish("admin", "station.update", a.publicView());
            push.send("admin", "New station waiting for approval", a.name + " (" + a.service.institution + ", " + a.district + ")", "/admin", false);
            startSession(c, "authority", a.id);
            c.json(201, a.publicView());
        } else {
            User u = new User();
            u.username = username;
            u.passwordHash = Passwords.hash(password);
            applyProfile(u, b, true);
            store.addUser(u);
            startSession(c, "user", u.id);
            Map<String, Object> out = u.publicView();
            out.putAll(issueCode(u));
            c.json(201, out);
        }
    }

    /** Creates and texts a 6-digit code. In demo mode the code is returned so the flow can be tried. */
    private Map<String, Object> issueCode(User u) {
        String code = String.format("%06d", rng.nextInt(1_000_000));
        synchronized (store) {
            u.otpHash = Passwords.hash(code);
            u.otpExpiresAt = System.currentTimeMillis() + 10 * MIN;
            u.otpSentAt = System.currentTimeMillis();
            u.otpAttempts = 0;
        }
        store.save();
        boolean sent = notifier.sendOtp(u.phone, code);
        return sent ? Json.map("codeSent", true) : Json.map("codeSent", false, "demoCode", code);
    }

    private void verifyPhone(Ctx c) {
        User u = citizen(c);
        if (u.phoneVerified) { c.json(200, u.publicView()); return; }
        String code = Json.str(c.body(), "code");
        synchronized (store) {
            if (u.otpHash == null || System.currentTimeMillis() > u.otpExpiresAt) throw new ApiException(410, "That code has expired. Send a new one.", "code");
            if (u.otpAttempts >= 5) throw new ApiException(429, "Too many wrong codes. Send a new one.", "code");
            u.otpAttempts++;
            if (code == null || !Passwords.verify(code.trim(), u.otpHash)) {
                store.save();
                throw new ApiException(422, "That code isn't right", "code");
            }
            u.phoneVerified = true;
            u.otpHash = null;
        }
        store.save();
        c.json(200, u.publicView());
    }

    private void resendCode(Ctx c) {
        User u = citizen(c);
        if (u.phoneVerified) { c.json(200, Json.map("codeSent", false, "verified", true)); return; }
        if (System.currentTimeMillis() - u.otpSentAt < MIN) throw new ApiException(429, "Wait a minute before asking for another code.");
        limit(otpLimit, "u" + u.id, "Too many codes requested.");
        c.json(200, issueCode(u));
    }

    private void login(Ctx c) {
        Map<String, Object> b = c.body();
        String username = Json.str(b, "username");
        String password = Json.str(b, "password");
        if (username == null || password == null) throw new ApiException(400, "Enter your username and password");
        String key = ip(c) + "|" + username.toLowerCase();
        limit(loginLimit, key, "Too many sign-in attempts.");

        if (username.equalsIgnoreCase(adminUsername) && Passwords.verify(password, store.meta("adminHash"))) {
            loginLimit.reset(key);
            startSession(c, "admin", 0);
            c.json(200, Json.map("role", "admin", "username", adminUsername));
            return;
        }
        var u = store.userByUsername(username);
        if (u.isPresent() && Passwords.verify(password, u.get().passwordHash)) {
            loginLimit.reset(key);
            startSession(c, "user", u.get().id);
            c.json(200, u.get().publicView());
            return;
        }
        var a = store.authorityByUsername(username);
        if (a.isPresent() && Passwords.verify(password, a.get().passwordHash)) {
            loginLimit.reset(key);
            startSession(c, "authority", a.get().id);
            c.json(200, a.get().publicView());
            return;
        }
        throw new ApiException(401, "Wrong username or password");
    }

    private void logout(Ctx c) {
        String t = c.cookie(COOKIE);
        if (t != null) store.removeSession(t);
        c.setCookie(COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
        c.json(200, Json.map("ok", true));
    }

    private void startSession(Ctx c, String role, long id) {
        Store.Session s = new Store.Session();
        s.token = Passwords.token(32);
        s.role = role;
        s.subjectId = id;
        long days = role.equals("admin") ? 1 : SESSION_DAYS;
        s.expiresAt = System.currentTimeMillis() + days * DAY;
        store.addSession(s);
        c.setCookie(COOKIE + "=" + s.token + "; Path=/; Max-Age=" + days * 86400 + "; HttpOnly; SameSite=Lax"
                + (c.isSecure() || trustProxy ? "; Secure" : ""));
    }

    private Store.Session session(Ctx c) {
        return store.session(c.cookie(COOKIE)).orElseThrow(() -> new ApiException(401, "Please sign in"));
    }

    private User citizen(Ctx c) {
        Store.Session s = session(c);
        if (!s.role.equals("user")) throw new ApiException(403, "Citizen account required");
        return store.user(s.subjectId).orElseThrow(() -> new ApiException(401, "Please sign in"));
    }

    private Authority station(Ctx c) {
        Store.Session s = session(c);
        if (!s.role.equals("authority")) throw new ApiException(403, "Responder account required");
        return store.authority(s.subjectId).orElseThrow(() -> new ApiException(401, "Please sign in"));
    }

    private Authority approvedStation(Ctx c) {
        Authority a = station(c);
        if (a.status == Authority.Status.SUSPENDED) throw new ApiException(403, "This station has been suspended by the SOSync control room");
        if (!a.approved()) throw new ApiException(403, "Your station is waiting for approval");
        return a;
    }

    private void admin(Ctx c) {
        if (!session(c).role.equals("admin")) throw new ApiException(403, "Control room access required");
    }

    private void me(Ctx c) {
        Store.Session s = session(c);
        switch (s.role) {
            case "user" -> c.json(200, citizen(c).publicView());
            case "admin" -> c.json(200, Json.map("role", "admin", "username", adminUsername));
            default -> {
                Authority a = station(c);
                Map<String, Object> v = a.publicView();
                v.put("availableUnits", dispatch.availableUnits(a));
                c.json(200, v);
            }
        }
    }

    private void updateMe(Ctx c) {
        limit(writeLimit, ip(c), "Too many requests.");
        Store.Session s = session(c);
        Map<String, Object> b = c.body();
        if (s.role.equals("user")) {
            User u = citizen(c);
            // Validate on a copy so a bad field can't leave the profile half-updated.
            User draft = User.from(u.toJson());
            applyProfile(draft, b, false);
            synchronized (store) {
                u.copyProfileFrom(draft);
            }
            store.save();
            c.json(200, u.publicView());
        } else if (s.role.equals("authority")) {
            Authority a = station(c);
            String name = b.containsKey("name") ? Validation.required(Json.str(b, "name"), "name", "Station name") : a.name;
            String phone = b.containsKey("phone") ? Validation.phone(Json.str(b, "phone"), "phone") : a.phone;
            String email = b.containsKey("email") ? Validation.email(Json.str(b, "email"), false) : a.email;
            synchronized (store) {
                a.name = name;
                a.phone = phone;
                a.email = email;
                if (b.containsKey("address")) a.address = Json.str(b, "address");
                if (b.containsKey("district")) a.district = district(Json.str(b, "district"));
                if (b.containsKey("totalUnits")) a.totalUnits = (int) Math.max(1, Math.min(500, Json.lng(b, "totalUnits", a.totalUnits)));
                if (b.containsKey("lat") && b.containsKey("lng")) {
                    Double lat = Json.dbl(b, "lat"), lng = Json.dbl(b, "lng");
                    if (Geo.valid(lat, lng)) { a.lat = lat; a.lng = lng; }
                }
            }
            store.save();
            Map<String, Object> v = a.publicView();
            v.put("availableUnits", dispatch.availableUnits(a));
            c.json(200, v);
        } else {
            throw new ApiException(400, "Nothing to update");
        }
    }

    private void applyProfile(User u, Map<String, Object> b, boolean creating) {
        if (creating || b.containsKey("name")) u.name = Validation.required(Json.str(b, "name"), "name", "Full name");
        if (creating || b.containsKey("phone")) u.phone = Validation.phone(Json.str(b, "phone"), "phone");
        if (b.containsKey("email")) u.email = Validation.email(Json.str(b, "email"), false);
        if (b.containsKey("nid")) u.nid = Validation.nid(Json.str(b, "nid"));
        if (b.containsKey("gender")) u.gender = Json.str(b, "gender");
        if (b.containsKey("age")) {
            String age = Json.str(b, "age");
            if (age != null && !age.isBlank() && !age.matches("\\d{1,3}")) throw new ApiException(422, "Age must be a number", "age");
            u.age = age;
        }
        if (b.containsKey("bloodGroup")) u.bloodGroup = Json.str(b, "bloodGroup");
        if (b.containsKey("allergies")) u.allergies = Json.str(b, "allergies");
        if (b.containsKey("medicalNotes")) u.medicalNotes = Json.str(b, "medicalNotes");
        if (b.containsKey("district")) u.district = district(Json.str(b, "district"));
        if (b.containsKey("autoDial")) u.autoDial = Json.bool(b, "autoDial", true);
        if (b.containsKey("voiceGuide")) u.voiceGuide = Json.bool(b, "voiceGuide", true);
        if (b.containsKey("countdown")) u.countdown = (int) Math.max(3, Math.min(30, Json.lng(b, "countdown", 10)));
        if (b.containsKey("contacts")) {
            List<User.Contact> list = new ArrayList<>();
            for (Object o : Json.list(b, "contacts")) {
                Map<String, Object> m = Json.obj(o);
                User.Contact ct = new User.Contact();
                ct.name = Validation.required(Json.str(m, "name"), "contacts", "Contact name");
                ct.phone = Validation.phone(Json.str(m, "phone"), "contacts");
                ct.relation = Json.str(m, "relation");
                ct.call = Json.bool(m, "call", true);
                list.add(ct);
            }
            if (list.size() > MAX_CONTACTS) throw new ApiException(422, "Up to " + MAX_CONTACTS + " emergency contacts", "contacts");
            u.contacts = list;
        }
    }

    private static String district(String d) {
        if (d == null || d.isBlank()) return null;
        return DISTRICTS.stream().filter(x -> x.equalsIgnoreCase(d.trim())).findFirst().orElse(d.trim());
    }

    // ================================================================ realtime

    private void stream(Ctx c) {
        Store.Session s = session(c);
        String channel = s.role.equals("admin") ? "admin" : s.role + ":" + s.subjectId;
        if (s.role.equals("authority")) {
            store.authority(s.subjectId).ifPresent(a -> { a.lastSeen = System.currentTimeMillis(); });
            hub.publish("admin", "presence", Json.map("authorityId", s.subjectId, "online", true));
        }
        hub.stream(c.ex, channel);
        if (s.role.equals("authority")) {
            store.authority(s.subjectId).ifPresent(a -> { a.lastSeen = System.currentTimeMillis(); });
            hub.publish("admin", "presence", Json.map("authorityId", s.subjectId, "online", hub.isOnline(channel)));
        }
    }

    private void pushSubscribe(Ctx c) {
        Store.Session s = session(c);
        Map<String, Object> b = c.body();
        try {
            PushService.validate(b);
        } catch (IllegalArgumentException e) {
            throw new ApiException(422, e.getMessage());
        }
        Store.PushSub p = new Store.PushSub();
        p.channel = s.role.equals("admin") ? "admin" : s.role + ":" + s.subjectId;
        p.endpoint = Json.str(b, "endpoint");
        Map<String, Object> keys = Json.obj(b.get("keys"));
        p.p256dh = Json.str(keys, "p256dh");
        p.auth = Json.str(keys, "auth");
        p.createdAt = System.currentTimeMillis();
        store.addPush(p);
        c.json(201, Json.map("ok", true));
    }

    // ================================================================= citizen

    private void raise(Ctx c) {
        User u = citizen(c);
        if (!sosLimit.allow("u" + u.id)) {
            throw new ApiException(429, "Too many alerts from this account today. If you are in danger, call 999 now.");
        }
        Map<String, Object> b = c.body();
        Structure type = EmergencyTypes.get(Json.str(b, "type"));
        if (type == null) throw new ApiException(422, "Unknown emergency type", "type");
        Incident inc = dispatch.raise(u, type, Json.dbl(b, "lat"), Json.dbl(b, "lng"), Json.dbl(b, "accuracy"), Json.str(b, "note"));
        c.json(201, dispatch.citizenView(inc));
    }

    private void myIncidents(Ctx c) {
        User u = citizen(c);
        c.json(200, store.incidents(i -> i.userId == u.id).stream().limit(100).map(dispatch::citizenView).toList());
    }

    private void myIncident(Ctx c) {
        User u = citizen(c);
        Incident inc = store.incident(c.longParam("id")).filter(i -> i.userId == u.id)
                .orElseThrow(() -> new ApiException(404, "Emergency not found"));
        c.json(200, dispatch.citizenView(inc));
    }

    private void location(Ctx c) {
        User u = citizen(c);
        limit(writeLimit, ip(c), "Too many requests.");
        Map<String, Object> b = c.body();
        Incident inc = dispatch.updateLocation(u, c.longParam("id"), Json.dbl(b, "lat"), Json.dbl(b, "lng"), Json.dbl(b, "accuracy"));
        c.json(200, Json.map("ok", true, "status", inc.status));
    }

    private void resolve(Ctx c) {
        c.json(200, dispatch.citizenView(dispatch.resolveByCitizen(citizen(c), c.longParam("id"))));
    }

    private void cancel(Ctx c) {
        c.json(200, dispatch.citizenView(dispatch.cancelByCitizen(citizen(c), c.longParam("id"))));
    }

    // =============================================================== responder

    private boolean assignedTo(Incident i, Authority a) {
        return i.assignments.stream().anyMatch(x -> x.authorityId != null && x.authorityId == a.id);
    }

    private void stationIncidents(Ctx c) {
        Authority a = approvedStation(c);
        boolean all = "all".equals(c.query("scope"));
        c.json(200, store.incidents(i -> assignedTo(i, a) && (all || i.isOpen() || i.closedAt > System.currentTimeMillis() - HOUR))
                .stream().limit(300).map(i -> dispatch.responderView(i, a)).toList());
    }

    private void respond(Ctx c) {
        Authority a = approvedStation(c);
        String action = c.param("action").replace('-', '_');
        Incident inc = dispatch.respond(a, c.longParam("id"), action);
        c.json(200, dispatch.responderView(inc, a));
    }

    private void stats(Ctx c) {
        Authority a = approvedStation(c);
        List<Incident> mine = store.incidents(i -> assignedTo(i, a));
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (Incident.Status s : Incident.Status.values()) byStatus.put(s.name(), 0);
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Structure s : EmergencyTypes.all()) byType.put(s.code(), 0);
        long today = (System.currentTimeMillis() / DAY) * DAY;
        int[] last14 = new int[14];
        long responseTotal = 0;
        int responseCount = 0;
        for (Incident i : mine) {
            byStatus.merge(i.status.name(), 1, Integer::sum);
            byType.merge(i.type, 1, Integer::sum);
            int ago = (int) ((today - (i.createdAt / DAY) * DAY) / DAY);
            if (ago >= 0 && ago < 14) last14[13 - ago]++;
            Long accepted = i.timeline.stream().filter(e -> e.text.startsWith(a.name + " dispatched")).map(e -> e.at).findFirst().orElse(null);
            if (accepted != null) { responseTotal += accepted - i.createdAt; responseCount++; }
        }
        List<Integer> days = new ArrayList<>();
        for (int d : last14) days.add(d);
        c.json(200, Json.map(
                "total", mine.size(), "byStatus", byStatus, "byType", byType, "last14Days", days,
                "avgResponseSec", responseCount == 0 ? null : responseTotal / responseCount / 1000,
                "totalUnits", a.totalUnits, "availableUnits", dispatch.availableUnits(a)));
    }

    // ============================================================ control room

    private void adminOverview(Ctx c) {
        admin(c);
        long now = System.currentTimeMillis();
        List<Map<String, Object>> stations = store.authorities(a -> true).stream().map(a -> {
            Map<String, Object> v = a.publicView();
            v.put("online", hub.isOnline("authority:" + a.id));
            v.put("availableUnits", dispatch.availableUnits(a));
            return v;
        }).toList();
        List<Map<String, Object>> open = store.incidents(Incident::isOpen).stream().map(dispatch::adminView).toList();
        List<Map<String, Object>> recent = store.incidents(i -> !i.isOpen() && i.closedAt > now - DAY).stream()
                .limit(50).map(dispatch::adminView).toList();
        List<Map<String, Object>> users = store.users().stream()
                .sorted((x, y) -> Integer.compare(y.falseAlarms, x.falseAlarms))
                .limit(200).map(User::adminView).toList();
        long today = store.incidents(i -> i.createdAt > now - DAY).size();
        c.json(200, Json.map(
                "stations", stations, "open", open, "recent", recent, "users", users,
                "counts", Json.map("open", open.size(), "escalated", open.stream().filter(m -> Boolean.TRUE.equals(m.get("escalated"))).count(),
                        "today", today, "users", store.userCount(),
                        "review", store.authorities(a -> a.status == Authority.Status.REVIEW).size(),
                        "online", stations.stream().filter(m -> Boolean.TRUE.equals(m.get("online"))).count()),
                "notifications", notifier.live() ? "live" : "demo"));
    }

    private void adminStation(Ctx c) {
        admin(c);
        Authority a = store.authority(c.longParam("id")).orElseThrow(() -> new ApiException(404, "Station not found"));
        switch (c.param("action")) {
            case "approve" -> a.status = Authority.Status.APPROVED;
            case "suspend" -> {
                a.status = Authority.Status.SUSPENDED;
                store.removeSessionsFor("authority", a.id);
            }
            default -> throw new ApiException(400, "Unknown action");
        }
        store.save();
        Map<String, Object> v = a.publicView();
        v.put("online", hub.isOnline("authority:" + a.id));
        hub.publish("authority:" + a.id, "station.status", v);
        hub.publish("admin", "station.update", v);
        c.json(200, v);
    }

    private void adminUser(Ctx c) {
        admin(c);
        User u = store.user(c.longParam("id")).orElseThrow(() -> new ApiException(404, "User not found"));
        switch (c.param("action")) {
            case "suspend" -> u.suspended = true;
            case "unsuspend" -> u.suspended = false;
            case "reset-false-alarms" -> u.falseAlarms = 0;
            default -> throw new ApiException(400, "Unknown action");
        }
        store.save();
        c.json(200, u.adminView());
    }

    private void adminAssign(Ctx c) {
        admin(c);
        long stationId = Json.lng(c.body(), "authorityId", -1);
        c.json(200, dispatch.adminView(dispatch.manualAssign(c.longParam("id"), stationId)));
    }

    private void adminCloseIncident(Ctx c) {
        admin(c);
        boolean falseAlarm = Json.bool(c.body(), "falseAlarm", false);
        c.json(200, dispatch.adminView(dispatch.adminClose(c.longParam("id"), falseAlarm)));
    }

    // ================================================================ tracking

    private Incident shared(Ctx c) {
        String code = c.param("code");
        if (code == null || code.length() < 8) throw new ApiException(404, "Link not found");
        return store.incidentByShareCode(code).orElseThrow(() -> new ApiException(404, "Link not found or expired"));
    }

    private void track(Ctx c) {
        Incident inc = shared(c);
        // Tracking links stop working 24 h after the emergency closes.
        if (!inc.isOpen() && inc.closedAt < System.currentTimeMillis() - DAY) throw new ApiException(410, "This emergency has ended");
        c.json(200, dispatch.trackView(inc));
    }

    private void trackStream(Ctx c) {
        Incident inc = shared(c);
        hub.stream(c.ex, "track:" + inc.shareCode);
    }
}
