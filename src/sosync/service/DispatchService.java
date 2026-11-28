package sosync.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import sosync.emergency.EmergencyTypes;
import sosync.emergency.ServiceType;
import sosync.emergency.Structure;
import sosync.http.Ctx.ApiException;
import sosync.http.SseHub;
import sosync.model.Authority;
import sosync.model.Incident;
import sosync.model.Incident.Assignment;
import sosync.model.Incident.Assignment.State;
import sosync.model.Incident.Status;
import sosync.model.User;
import sosync.util.Geo;
import sosync.util.Json;
import sosync.util.Passwords;

/**
 * The heart of SOSync. When a citizen taps SOS this decides WHICH services are needed
 * (from the emergency type), finds the NEAREST approved station of each that is online
 * and has a free unit, alerts it (dashboard + push + SMS), and keeps watching: if nobody
 * accepts in time the alert moves to the next station, and if every station is exhausted
 * the control room is told to dispatch by hand.
 */
public class DispatchService {

    private final Store store;
    private final SseHub hub;
    private final NotificationService notifier;
    private final PushService push;
    private final long acceptTimeoutMs;
    private final double maxKm;

    public DispatchService(Store store, SseHub hub, NotificationService notifier, PushService push, Config cfg) {
        this.store = store;
        this.hub = hub;
        this.notifier = notifier;
        this.push = push;
        this.acceptTimeoutMs = cfg.getInt("ACCEPT_TIMEOUT_SEC", 60) * 1000L;
        this.maxKm = cfg.getInt("MAX_DISPATCH_KM", 60);
    }

    // ------------------------------------------------------------------ create

    public synchronized Incident raise(User user, Structure type, Double lat, Double lng, Double accuracy, String note) {
        if (user.suspended) {
            throw new ApiException(403, "Your SOSync account is suspended. If you are in danger, call 999 now.");
        }
        // One open emergency at a time: a second tap updates the first instead of spamming responders.
        Optional<Incident> open = store.incidents(i -> i.userId == user.id && i.isOpen()).stream().findFirst();
        if (open.isPresent()) {
            Incident existing = open.get();
            if (Geo.valid(lat, lng)) updateLocation(user, existing.id, lat, lng, accuracy);
            return existing;
        }

        Incident inc = new Incident();
        inc.userId = user.id;
        inc.type = type.code();
        inc.shareCode = Passwords.token(9);
        inc.createdAt = System.currentTimeMillis();
        inc.district = user.district;
        inc.note = note == null || note.isBlank() ? null : note.substring(0, Math.min(note.length(), 500));
        if (!user.phoneVerified) inc.flags.add("UNVERIFIED_PHONE");
        if (user.falseAlarms >= 3) inc.flags.add("REPEAT_FALSE_ALARMS");
        if (Geo.valid(lat, lng)) {
            inc.lat = lat;
            inc.lng = lng;
            inc.accuracy = accuracy;
            inc.locationAt = inc.createdAt;
        }
        inc.log(type.label() + " emergency reported" + (Geo.valid(lat, lng) ? " with GPS location" : " (no GPS yet — using home district)"));

        for (ServiceType service : type.services()) {
            Assignment a = new Assignment();
            a.service = service;
            inc.assignments.add(a);
            assignNearest(inc, a);
        }
        if (inc.assignments.stream().allMatch(a -> a.state == State.UNAVAILABLE)) escalate(inc, "No approved station is available nearby");
        store.addIncident(inc);
        for (Assignment a : inc.assignments) alertStation(inc, a, user, type);
        broadcast(inc, "incident.new");

        if (!user.contacts.isEmpty()) {
            notifier.alertContacts(user, inc, type, notices -> appendNotices(inc.id, notices));
        }
        return inc;
    }

    /**
     * Picks the best station for one service: approved, not already tried, within range;
     * prefer stations whose dashboard is open, then ones with free units, then the closest.
     */
    private void assignNearest(Incident inc, Assignment a) {
        List<Authority> pool = new ArrayList<>(store.authorities(st ->
                st.service == a.service && st.approved() && !a.declined.contains(st.id)));
        if (Geo.valid(inc.lat, inc.lng)) {
            List<Authority> inRange = pool.stream().filter(st -> !Geo.valid(st.lat, st.lng)
                    || Geo.km(inc.lat, inc.lng, st.lat, st.lng) <= maxKm).toList();
            if (!inRange.isEmpty()) pool = new ArrayList<>(inRange);
        }
        Comparator<Authority> byDistance = Geo.valid(inc.lat, inc.lng)
                ? Comparator.comparingDouble(st -> Geo.valid(st.lat, st.lng) ? Geo.km(inc.lat, inc.lng, st.lat, st.lng) : Double.MAX_VALUE)
                : Comparator.comparingInt(st -> st.district != null && st.district.equalsIgnoreCase(inc.district) ? 0 : 1);
        pool.sort(Comparator.comparingInt((Authority st) -> hub.isOnline("authority:" + st.id) ? 0 : 1)
                .thenComparingInt(st -> availableUnits(st) > 0 ? 0 : 1)
                .thenComparing(byDistance));

        a.updatedAt = System.currentTimeMillis();
        if (pool.isEmpty()) {
            a.authorityId = null;
            a.authorityName = null;
            a.authorityPhone = null;
            a.stationLat = null;
            a.stationLng = null;
            a.state = State.UNAVAILABLE;
            a.distanceKm = null;
            a.etaMin = null;
            inc.log("No " + a.service.label + " station left to alert — call 999");
            return;
        }
        Authority st = pool.get(0);
        a.authorityId = st.id;
        a.authorityName = st.name;
        a.authorityPhone = st.phone;
        a.stationLat = st.lat;
        a.stationLng = st.lng;
        a.state = State.PENDING;
        refreshEta(inc, a);
        inc.log(a.service.label + " alert sent to " + st.name + (a.distanceKm != null ? String.format(" (%.1f km away)", a.distanceKm) : ""));
    }

    /** Push + SMS to a newly assigned station, so it hears about it even with the dashboard closed. */
    private void alertStation(Incident inc, Assignment a, User user, Structure type) {
        if (a.authorityId == null || a.state != State.PENDING) return;
        long aid = a.authorityId;
        store.authority(aid).ifPresent(st -> {
            push.send("authority:" + aid, "🚨 New " + type.label() + " emergency",
                    (user.name == null ? "A citizen" : user.name) + (a.distanceKm != null ? " · " + a.distanceKm + " km away" : "") + " — tap to respond",
                    "/dashboard?incident=" + inc.id, true);
            notifier.smsStation(st.name, st.phone, type, inc, n -> appendNotices(inc.id, List.of(n)));
            notifier.callStation(st.name, st.phone, user, type, n -> appendNotices(inc.id, List.of(n)));
        });
    }

    private void refreshEta(Incident inc, Assignment a) {
        if (Geo.valid(inc.lat, inc.lng) && Geo.valid(a.stationLat, a.stationLng)) {
            a.distanceKm = Math.round(Geo.km(inc.lat, inc.lng, a.stationLat, a.stationLng) * 10) / 10.0;
            a.etaMin = Geo.etaMinutes(a.distanceKm);
        }
    }

    public int availableUnits(Authority st) {
        long busy = store.incidents(Incident::isOpen).stream()
                .flatMap(i -> i.assignments.stream())
                .filter(a -> a.authorityId != null && a.authorityId == st.id)
                .filter(a -> a.state == State.EN_ROUTE || a.state == State.ON_SCENE)
                .count();
        return (int) Math.max(0, st.totalUnits - busy);
    }

    private void escalate(Incident inc, String why) {
        if (inc.escalated) return;
        inc.escalated = true;
        inc.log("Escalated to the control room: " + why);
        push.send("admin", "⚠️ Emergency needs manual dispatch", why + " — incident #" + inc.id, "/admin?incident=" + inc.id, true);
    }

    // -------------------------------------------------------------- watchdog

    /**
     * Runs every few seconds. Any alert a station has not accepted within the timeout is
     * moved to the next nearest station; when none are left the control room is alerted.
     */
    public synchronized void tick() {
        long now = System.currentTimeMillis();
        for (Incident inc : store.incidents(Incident::isOpen)) {
            boolean changed = false;
            User user = store.user(inc.userId).orElse(null);
            Structure type = EmergencyTypes.get(inc.type);
            for (Assignment a : inc.assignments) {
                if (a.state != State.PENDING || a.authorityId == null || now - a.updatedAt < acceptTimeoutMs) continue;
                long timedOut = a.authorityId;
                String name = a.authorityName;
                a.declined.add(timedOut);
                inc.log("No answer from " + name + " in " + acceptTimeoutMs / 1000 + " s — trying the next station");
                hub.publish("authority:" + timedOut, "incident.removed", Json.map("id", inc.id));
                assignNearest(inc, a);
                if (user != null && type != null) alertStation(inc, a, user, type);
                changed = true;
            }
            if (!inc.escalated && inc.assignments.stream().noneMatch(Assignment::isActive)
                    && inc.assignments.stream().anyMatch(a -> a.state == State.UNAVAILABLE)) {
                escalate(inc, "No station accepted the alert");
                changed = true;
            }
            if (changed) {
                inc.updatedAt = now;
                store.save();
                broadcast(inc, "incident.update");
            }
        }
    }

    // ----------------------------------------------------------------- citizen

    public synchronized Incident updateLocation(User user, long id, Double lat, Double lng, Double accuracy) {
        Incident inc = owned(user, id);
        if (!inc.isOpen() || !Geo.valid(lat, lng)) return inc;
        boolean first = !Geo.valid(inc.lat, inc.lng);
        inc.lat = lat;
        inc.lng = lng;
        inc.accuracy = accuracy;
        inc.locationAt = System.currentTimeMillis();
        inc.updatedAt = inc.locationAt;
        if (first) inc.log("GPS location received");
        Structure type = EmergencyTypes.get(inc.type);
        for (Assignment a : inc.assignments) {
            // Alert went out before GPS locked: re-route anything not yet accepted to the truly nearest station.
            if (first && (a.state == State.UNAVAILABLE || a.state == State.PENDING)) {
                Long before = a.authorityId;
                assignNearest(inc, a);
                if (before != null && !before.equals(a.authorityId)) {
                    hub.publish("authority:" + before, "incident.removed", Json.map("id", inc.id));
                    if (type != null) alertStation(inc, a, user, type);
                }
            } else {
                refreshEta(inc, a);
            }
        }
        store.save();
        broadcast(inc, "incident.location");
        return inc;
    }

    /** "Have you received help?  YES" from the original app. */
    public synchronized Incident resolveByCitizen(User user, long id) {
        Incident inc = owned(user, id);
        if (!inc.isOpen()) return inc;
        for (Assignment a : inc.assignments) if (a.isActive()) { a.state = State.DONE; a.updatedAt = System.currentTimeMillis(); }
        close(inc, Status.RESOLVED, "Citizen confirmed help was received");
        return inc;
    }

    public synchronized Incident cancelByCitizen(User user, long id) {
        Incident inc = owned(user, id);
        if (!inc.isOpen()) return inc;
        for (Assignment a : inc.assignments) if (a.isActive()) { a.state = State.CANCELLED; a.updatedAt = System.currentTimeMillis(); }
        user.falseAlarms++;
        inc.closeReason = "Cancelled by citizen";
        close(inc, Status.CANCELLED, "Cancelled by citizen (false alarm)");
        return inc;
    }

    private Incident owned(User user, long id) {
        Incident inc = store.incident(id).orElseThrow(() -> new ApiException(404, "Emergency not found"));
        if (inc.userId != user.id) throw new ApiException(404, "Emergency not found");
        return inc;
    }

    // --------------------------------------------------------------- responder

    public synchronized Incident respond(Authority st, long id, String action) {
        if (!st.approved()) throw new ApiException(403, "Your station is not approved yet");
        Incident inc = store.incident(id).orElseThrow(() -> new ApiException(404, "Incident not found"));
        Assignment a = inc.assignments.stream()
                .filter(x -> x.authorityId != null && x.authorityId == st.id)
                .findFirst().orElseThrow(() -> new ApiException(403, "This incident is not assigned to your station"));
        if (!inc.isOpen()) throw new ApiException(409, "This incident is already closed");

        long now = System.currentTimeMillis();
        switch (action.toUpperCase()) {
            case "ACCEPT" -> {
                if (a.state != State.PENDING) throw new ApiException(409, "Already accepted");
                if (availableUnits(st) <= 0) throw new ApiException(409, "No free units — decline so the next station is alerted");
                a.state = State.EN_ROUTE;
                refreshEta(inc, a);
                inc.log(st.name + " dispatched a unit" + (a.etaMin != null ? " — ETA " + a.etaMin + " min" : ""));
                push.send("user:" + inc.userId, "🚑 " + a.service.label + " is on the way",
                        st.name + (a.etaMin != null ? " · about " + a.etaMin + " min" : ""), "/app", true);
            }
            case "ARRIVED" -> {
                if (a.state != State.EN_ROUTE) throw new ApiException(409, "Accept the incident first");
                a.state = State.ON_SCENE;
                inc.log(st.name + " unit arrived on scene");
                push.send("user:" + inc.userId, a.service.label + " has arrived", "Look out for the responders.", "/app", true);
            }
            case "RESOLVE" -> {
                a.state = State.DONE;
                inc.log(st.name + " marked their part complete");
            }
            case "DECLINE" -> {
                if (a.state != State.PENDING) throw new ApiException(409, "Only new alerts can be declined");
                a.declined.add(st.id);
                inc.log(st.name + " could not respond — re-dispatching");
                assignNearest(inc, a);
                hub.publish("authority:" + st.id, "incident.removed", Json.map("id", inc.id));
                store.user(inc.userId).ifPresent(u -> alertStation(inc, a, u, EmergencyTypes.get(inc.type)));
            }
            case "FALSE_ALARM" -> {
                for (Assignment x : inc.assignments) if (x.isActive()) { x.state = State.CANCELLED; x.updatedAt = now; }
                store.user(inc.userId).ifPresent(u -> u.falseAlarms++);
                inc.closeReason = "False alarm (reported by " + st.name + ")";
                close(inc, Status.CANCELLED, inc.closeReason);
                return inc;
            }
            default -> throw new ApiException(400, "Unknown action " + action);
        }
        a.updatedAt = now;
        recomputeStatus(inc);
        store.save();
        broadcast(inc, "incident.update");
        return inc;
    }

    // ----------------------------------------------------------- control room

    /** Admin hand-picks a station for one service of an incident (e.g. after escalation). */
    public synchronized Incident manualAssign(long incidentId, long authorityId) {
        Incident inc = store.incident(incidentId).orElseThrow(() -> new ApiException(404, "Incident not found"));
        if (!inc.isOpen()) throw new ApiException(409, "This incident is already closed");
        Authority st = store.authority(authorityId).orElseThrow(() -> new ApiException(404, "Station not found"));
        if (!st.approved()) throw new ApiException(409, "That station is not approved");
        Assignment a = inc.assignments.stream().filter(x -> x.service == st.service).findFirst().orElseGet(() -> {
            Assignment n = new Assignment();
            n.service = st.service;
            inc.assignments.add(n);
            return n;
        });
        if (a.state == State.EN_ROUTE || a.state == State.ON_SCENE) throw new ApiException(409, a.service.label + " is already on the way");
        Long before = a.authorityId;
        a.authorityId = st.id;
        a.authorityName = st.name;
        a.authorityPhone = st.phone;
        a.stationLat = st.lat;
        a.stationLng = st.lng;
        a.state = State.PENDING;
        a.updatedAt = System.currentTimeMillis();
        a.declined.remove(st.id);
        refreshEta(inc, a);
        inc.escalated = false;
        inc.log("Control room assigned " + st.name);
        if (before != null && before != st.id) hub.publish("authority:" + before, "incident.removed", Json.map("id", inc.id));
        recomputeStatus(inc);
        store.save();
        store.user(inc.userId).ifPresent(u -> alertStation(inc, a, u, EmergencyTypes.get(inc.type)));
        broadcast(inc, "incident.update");
        return inc;
    }

    public synchronized Incident adminClose(long incidentId, boolean falseAlarm) {
        Incident inc = store.incident(incidentId).orElseThrow(() -> new ApiException(404, "Incident not found"));
        if (!inc.isOpen()) return inc;
        long now = System.currentTimeMillis();
        for (Assignment x : inc.assignments) if (x.isActive()) { x.state = falseAlarm ? State.CANCELLED : State.DONE; x.updatedAt = now; }
        if (falseAlarm) store.user(inc.userId).ifPresent(u -> u.falseAlarms++);
        inc.closeReason = falseAlarm ? "False alarm (control room)" : "Closed by control room";
        close(inc, falseAlarm ? Status.CANCELLED : Status.RESOLVED, inc.closeReason);
        return inc;
    }

    // ----------------------------------------------------------------- status

    private void recomputeStatus(Incident inc) {
        boolean anyActive = inc.assignments.stream().anyMatch(Assignment::isActive);
        boolean anyDone = inc.assignments.stream().anyMatch(x -> x.state == State.DONE);
        if (!anyActive && anyDone) {
            close(inc, Status.RESOLVED, "All responders finished — incident resolved");
            return;
        }
        if (inc.assignments.stream().anyMatch(x -> x.state == State.ON_SCENE)) inc.status = Status.ON_SCENE;
        else if (inc.assignments.stream().anyMatch(x -> x.state == State.EN_ROUTE)) inc.status = Status.DISPATCHED;
        else inc.status = Status.NEW;
    }

    private void close(Incident inc, Status status, String why) {
        inc.status = status;
        inc.closedAt = System.currentTimeMillis();
        inc.log(why);
        store.save();
        broadcast(inc, "incident.update");
    }

    private void appendNotices(long incidentId, List<Incident.Notice> notices) {
        synchronized (this) {
            store.incident(incidentId).ifPresent(inc -> {
                inc.notices.addAll(notices);
                boolean contacts = notices.stream().anyMatch(n -> inc.assignments.stream().noneMatch(a -> n.name != null && n.name.equals(a.authorityName)));
                long ok = notices.stream().filter(n -> !"FAILED".equals(n.status)).count();
                if (contacts) inc.log("Emergency contacts alerted (" + ok + "/" + notices.size() + " messages & calls)");
                store.save();
                broadcast(inc, "incident.update");
            });
        }
    }

    // ------------------------------------------------------------------- views

    private void broadcast(Incident inc, String event) {
        hub.publish("user:" + inc.userId, event, citizenView(inc));
        hub.publish("track:" + inc.shareCode, event, trackView(inc));
        hub.publish("admin", event, adminView(inc));
        for (Assignment a : inc.assignments) {
            if (a.authorityId != null) {
                long aid = a.authorityId;
                store.authority(aid).ifPresent(st -> hub.publish("authority:" + aid, event, responderView(inc, st)));
            }
        }
    }

    public Map<String, Object> citizenView(Incident inc) {
        Map<String, Object> m = inc.toJson();
        m.remove("flags");
        // Citizens only see contact notices, not station SMS.
        m.put("notices", inc.notices.stream().filter(n -> inc.assignments.stream().noneMatch(a -> n.name != null && n.name.equals(a.authorityName))).toList());
        Structure t = EmergencyTypes.get(inc.type);
        if (t != null) m.put("guide", EmergencyTypes.describe(t));
        m.put("trackingUrl", notifier.trackingUrl(inc));
        return m;
    }

    public Map<String, Object> responderView(Incident inc, Authority st) {
        Map<String, Object> m = inc.toJson();
        m.remove("shareCode");
        m.remove("notices");
        store.user(inc.userId).ifPresent(u -> m.put("citizen", u.responderView()));
        inc.assignments.stream().filter(a -> a.authorityId != null && a.authorityId == st.id).findFirst()
                .ifPresent(a -> m.put("mine", a));
        Structure t = EmergencyTypes.get(inc.type);
        if (t != null) m.put("typeLabel", t.label());
        m.put("acceptTimeoutSec", acceptTimeoutMs / 1000);
        return m;
    }

    public Map<String, Object> adminView(Incident inc) {
        Map<String, Object> m = inc.toJson();
        store.user(inc.userId).ifPresent(u -> m.put("citizen", u.responderView()));
        Structure t = EmergencyTypes.get(inc.type);
        if (t != null) m.put("typeLabel", t.label());
        return m;
    }

    /** Public, limited view for the tracking link sent to emergency contacts. */
    public Map<String, Object> trackView(Incident inc) {
        String first = store.user(inc.userId).map(u -> u.name == null ? "Your contact" : u.name.split(" ")[0]).orElse("Your contact");
        Structure t = EmergencyTypes.get(inc.type);
        List<Map<String, Object>> services = inc.assignments.stream().map(a -> Json.map(
                "service", a.service, "serviceLabel", a.service.label, "authorityName", a.authorityName,
                "authorityPhone", a.authorityPhone, "state", a.state, "etaMin", a.etaMin)).toList();
        return Json.map(
                "name", first, "type", inc.type, "typeLabel", t == null ? inc.type : t.label(), "status", inc.status,
                "lat", inc.lat, "lng", inc.lng, "accuracy", inc.accuracy, "locationAt", inc.locationAt,
                "createdAt", inc.createdAt, "updatedAt", inc.updatedAt, "services", services,
                "timeline", inc.timeline);
    }
}
