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
 * The heart of the upgrade: when a citizen taps SOS, this decides WHICH services are
 * needed (from the emergency type), finds the NEAREST station of each with free units
 * (from GPS), assigns them, pushes the alert to their dashboards in real time and
 * alerts the citizen's emergency contacts.
 */
public class DispatchService {

    private final Store store;
    private final SseHub hub;
    private final NotificationService notifier;

    public DispatchService(Store store, SseHub hub, NotificationService notifier) {
        this.store = store;
        this.hub = hub;
        this.notifier = notifier;
    }

    // ------------------------------------------------------------------ create

    public synchronized Incident raise(User user, Structure type, Double lat, Double lng, Double accuracy, String note) {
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
        if (Geo.valid(lat, lng)) {
            inc.lat = lat;
            inc.lng = lng;
            inc.accuracy = accuracy;
            inc.locationAt = inc.createdAt;
        }
        inc.log(type.label() + " emergency reported" + (Geo.valid(lat, lng) ? " with GPS location" : " (no GPS — using home district)"));

        for (ServiceType service : type.services()) {
            Assignment a = new Assignment();
            a.service = service;
            assignNearest(inc, a);
            inc.assignments.add(a);
        }
        store.addIncident(inc);

        for (Assignment a : inc.assignments) {
            if (a.authorityId != null) {
                store.authority(a.authorityId).ifPresent(st ->
                        notifier.callStation(st.name, st.phone, user, type, n -> appendNotices(inc.id, List.of(n))));
            }
        }
        broadcast(inc, "incident.new");

        if (!user.contacts.isEmpty()) {
            notifier.alertContacts(user, inc, type, notices -> appendNotices(inc.id, notices));
        }
        return inc;
    }

    /** Picks the closest station of the right service that still has a free unit. */
    private void assignNearest(Incident inc, Assignment a) {
        List<Authority> candidates = new ArrayList<>(store.authorities(st ->
                st.service == a.service && !a.declined.contains(st.id)));
        Comparator<Authority> byDistance;
        if (Geo.valid(inc.lat, inc.lng)) {
            byDistance = Comparator.comparingDouble(st -> Geo.valid(st.lat, st.lng)
                    ? Geo.km(inc.lat, inc.lng, st.lat, st.lng) : Double.MAX_VALUE);
        } else {
            byDistance = Comparator.comparingInt(st -> st.district != null && st.district.equalsIgnoreCase(inc.district) ? 0 : 1);
        }
        // Stations with free units first, then nearest.
        candidates.sort(Comparator.comparingInt((Authority st) -> availableUnits(st) > 0 ? 0 : 1).thenComparing(byDistance));

        a.updatedAt = System.currentTimeMillis();
        if (candidates.isEmpty()) {
            a.authorityId = null;
            a.authorityName = null;
            a.authorityPhone = null;
            a.state = State.UNAVAILABLE;
            a.distanceKm = null;
            a.etaMin = null;
            inc.log("No " + a.service.label + " station available on SOSync — call 999");
            return;
        }
        Authority st = candidates.get(0);
        a.authorityId = st.id;
        a.authorityName = st.name;
        a.authorityPhone = st.phone;
        a.stationLat = st.lat;
        a.stationLng = st.lng;
        a.state = State.PENDING;
        refreshEta(inc, a);
        inc.log(a.service.label + " alert sent to " + st.name + (a.distanceKm != null ? String.format(" (%.1f km away)", a.distanceKm) : ""));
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
                .filter(a -> st.id == (a.authorityId == null ? -1 : a.authorityId))
                .filter(a -> a.state == State.EN_ROUTE || a.state == State.ON_SCENE)
                .count();
        return (int) Math.max(0, st.totalUnits - busy);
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
        for (Assignment a : inc.assignments) {
            // Alert went out before GPS locked: re-route anything not yet accepted to the truly nearest station.
            if (first && (a.state == State.UNAVAILABLE || a.state == State.PENDING)) {
                Long before = a.authorityId;
                assignNearest(inc, a);
                if (before != null && !before.equals(a.authorityId)) {
                    hub.publish("authority:" + before, "incident.removed", Json.map("id", inc.id));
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
            }
            case "ARRIVED" -> {
                if (a.state != State.EN_ROUTE) throw new ApiException(409, "Accept the incident first");
                a.state = State.ON_SCENE;
                inc.log(st.name + " unit arrived on scene");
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
            }
            default -> throw new ApiException(400, "Unknown action " + action);
        }
        a.updatedAt = now;
        recomputeStatus(inc);
        store.save();
        broadcast(inc, "incident.update");
        return inc;
    }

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
                long ok = notices.stream().filter(n -> !"FAILED".equals(n.status)).count();
                if (!notices.isEmpty()) inc.log("Emergency contacts alerted (" + ok + "/" + notices.size() + " messages & calls)");
                store.save();
                broadcast(inc, "incident.update");
            });
        }
    }

    // ------------------------------------------------------------------- views

    private void broadcast(Incident inc, String event) {
        hub.publish("user:" + inc.userId, event, citizenView(inc));
        hub.publish("track:" + inc.shareCode, event, trackView(inc));
        for (Assignment a : inc.assignments) {
            if (a.authorityId != null) {
                long aid = a.authorityId;
                store.authority(aid).ifPresent(st -> hub.publish("authority:" + aid, event, responderView(inc, st)));
            }
        }
    }

    public Map<String, Object> citizenView(Incident inc) {
        Map<String, Object> m = inc.toJson();
        Structure t = EmergencyTypes.get(inc.type);
        if (t != null) m.put("guide", EmergencyTypes.describe(t));
        m.put("trackingUrl", notifier.trackingUrl(inc));
        return m;
    }

    public Map<String, Object> responderView(Incident inc, Authority st) {
        Map<String, Object> m = inc.toJson();
        m.remove("shareCode");
        store.user(inc.userId).ifPresent(u -> m.put("citizen", u.responderView()));
        inc.assignments.stream().filter(a -> a.authorityId != null && a.authorityId == st.id).findFirst()
                .ifPresent(a -> m.put("mine", a));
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
