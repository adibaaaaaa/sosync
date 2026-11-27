package sosync.api;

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
import sosync.service.Store;
import sosync.util.Geo;
import sosync.util.Json;
import sosync.util.Passwords;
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

    private final Store store;
    private final DispatchService dispatch;
    private final NotificationService notifier;
    private final SseHub hub;
    private final Config cfg;

    public Api(Store store, DispatchService dispatch, NotificationService notifier, SseHub hub, Config cfg) {
        this.store = store;
        this.dispatch = dispatch;
        this.notifier = notifier;
        this.hub = hub;
        this.cfg = cfg;
    }

    public void register(Router r) {
        r.on("GET", "/api/meta", this::meta)
         .on("POST", "/api/auth/register", this::register)
         .on("POST", "/api/auth/login", this::login)
         .on("POST", "/api/auth/logout", this::logout)
         .on("GET", "/api/me", this::me)
         .on("PUT", "/api/me", this::updateMe)
         .on("GET", "/api/stream", this::stream)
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
         // public tracking link for emergency contacts
         .on("GET", "/api/track/{code}", this::track)
         .on("GET", "/api/track/{code}/stream", this::trackStream);
    }

    // =================================================================== meta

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
                "notifications", notifier.live() ? "live" : "demo"));
    }

    // =================================================================== auth

    private void register(Ctx c) {
        Map<String, Object> b = c.body();
        String role = Json.str(b, "role");
        String username = Validation.username(Json.str(b, "username"));
        String password = Validation.password(Json.str(b, "password"));
        if (store.usernameTaken(username)) throw new ApiException(409, "That username is taken", "username");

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
            store.addAuthority(a);
            startSession(c, "authority", a.id);
            c.json(201, a.publicView());
        } else {
            User u = new User();
            u.username = username;
            u.passwordHash = Passwords.hash(password);
            applyProfile(u, b, true);
            store.addUser(u);
            startSession(c, "user", u.id);
            c.json(201, u.publicView());
        }
    }

    private void login(Ctx c) {
        Map<String, Object> b = c.body();
        String username = Json.str(b, "username");
        String password = Json.str(b, "password");
        if (username == null || password == null) throw new ApiException(400, "Enter your username and password");
        var u = store.userByUsername(username);
        if (u.isPresent() && Passwords.verify(password, u.get().passwordHash)) {
            startSession(c, "user", u.get().id);
            c.json(200, u.get().publicView());
            return;
        }
        var a = store.authorityByUsername(username);
        if (a.isPresent() && Passwords.verify(password, a.get().passwordHash)) {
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
        s.expiresAt = System.currentTimeMillis() + SESSION_DAYS * 86_400_000L;
        store.addSession(s);
        c.setCookie(COOKIE + "=" + s.token + "; Path=/; Max-Age=" + SESSION_DAYS * 86400 + "; HttpOnly; SameSite=Lax"
                + (c.isSecure() ? "; Secure" : ""));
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

    private void me(Ctx c) {
        Store.Session s = session(c);
        if (s.role.equals("user")) {
            c.json(200, citizen(c).publicView());
        } else {
            Authority a = station(c);
            Map<String, Object> v = a.publicView();
            v.put("availableUnits", dispatch.availableUnits(a));
            c.json(200, v);
        }
    }

    private void updateMe(Ctx c) {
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
        } else {
            Authority a = station(c);
            synchronized (store) {
                if (b.containsKey("name")) a.name = Validation.required(Json.str(b, "name"), "name", "Station name");
                if (b.containsKey("phone")) a.phone = Validation.phone(Json.str(b, "phone"), "phone");
                if (b.containsKey("email")) a.email = Validation.email(Json.str(b, "email"), false);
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
        hub.stream(c.ex, s.role + ":" + s.subjectId);
    }

    // ================================================================= citizen

    private void raise(Ctx c) {
        User u = citizen(c);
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
        Authority a = station(c);
        String scope = c.query("scope"); // open | all
        boolean all = "all".equals(scope);
        c.json(200, store.incidents(i -> assignedTo(i, a) && (all || i.isOpen() || i.closedAt > System.currentTimeMillis() - 3_600_000))
                .stream().limit(300).map(i -> dispatch.responderView(i, a)).toList());
    }

    private void respond(Ctx c) {
        Authority a = station(c);
        Incident inc = dispatch.respond(a, c.longParam("id"), c.param("action"));
        c.json(200, dispatch.responderView(inc, a));
    }

    private void stats(Ctx c) {
        Authority a = station(c);
        List<Incident> mine = store.incidents(i -> assignedTo(i, a));
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (Incident.Status s : Incident.Status.values()) byStatus.put(s.name(), 0);
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Structure s : EmergencyTypes.all()) byType.put(s.code(), 0);
        long dayMs = 86_400_000L;
        long today = (System.currentTimeMillis() / dayMs) * dayMs;
        int[] last14 = new int[14];
        long responseTotal = 0;
        int responseCount = 0;
        for (Incident i : mine) {
            byStatus.merge(i.status.name(), 1, Integer::sum);
            byType.merge(i.type, 1, Integer::sum);
            int ago = (int) ((today - (i.createdAt / dayMs) * dayMs) / dayMs);
            if (ago >= 0 && ago < 14) last14[13 - ago]++;
            // response time = from report to our unit accepting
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

    // ================================================================ tracking

    private Incident shared(Ctx c) {
        String code = c.param("code");
        if (code == null || code.length() < 8) throw new ApiException(404, "Link not found");
        return store.incidentByShareCode(code).orElseThrow(() -> new ApiException(404, "Link not found or expired"));
    }

    private void track(Ctx c) {
        Incident inc = shared(c);
        // Tracking links stop showing location 24 h after the emergency closes.
        if (!inc.isOpen() && inc.closedAt < System.currentTimeMillis() - 86_400_000L) throw new ApiException(410, "This emergency has ended");
        c.json(200, dispatch.trackView(inc));
    }

    private void trackStream(Ctx c) {
        Incident inc = shared(c);
        hub.stream(c.ex, "track:" + inc.shareCode);
    }
}
