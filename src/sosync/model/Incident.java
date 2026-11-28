package sosync.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import sosync.emergency.ServiceType;
import sosync.util.Json;

/** One emergency request. Was emergency_requests in MySQL. */
public class Incident implements Json.Serializable {

    public enum Status { NEW, DISPATCHED, ON_SCENE, RESOLVED, CANCELLED }

    public long id;
    /** Unguessable code for the public tracking link sent to emergency contacts. */
    public String shareCode;
    public long userId;
    public String type;
    public Status status = Status.NEW;
    public Double lat;
    public Double lng;
    public Double accuracy;
    public long locationAt;
    public String note;
    public String district;
    public long createdAt;
    public long updatedAt;
    public long closedAt;
    /** No station accepted in time — the control room has been alerted to dispatch manually. */
    public boolean escalated;
    /** Why a closed incident was closed, e.g. "False alarm (marked by responder)". */
    public String closeReason;
    /** Warnings for responders, e.g. UNVERIFIED_PHONE, REPEAT_FALSE_ALARMS. */
    public List<String> flags = new ArrayList<>();
    public List<Assignment> assignments = new ArrayList<>();
    public List<Notice> notices = new ArrayList<>();
    public List<Event> timeline = new ArrayList<>();

    public boolean isOpen() {
        return status != Status.RESOLVED && status != Status.CANCELLED;
    }

    public void log(String text) {
        Event e = new Event();
        e.at = System.currentTimeMillis();
        e.text = text;
        timeline.add(e);
        updatedAt = e.at;
    }

    // ------------------------------------------------------------ nested types

    /** One service (ambulance / fire / police) assigned to this incident. */
    public static class Assignment implements Json.Serializable {
        public enum State { PENDING, EN_ROUTE, ON_SCENE, DONE, CANCELLED, UNAVAILABLE }

        public ServiceType service;
        public Long authorityId;
        public String authorityName;
        public String authorityPhone;
        public Double stationLat;
        public Double stationLng;
        public Double distanceKm;
        public Integer etaMin;
        public State state = State.PENDING;
        public long updatedAt;
        /** Stations that declined, so re-dispatch skips them. */
        public List<Long> declined = new ArrayList<>();

        public boolean isActive() {
            return state == State.PENDING || state == State.EN_ROUTE || state == State.ON_SCENE;
        }

        public Map<String, Object> toJson() {
            return Json.map(
                    "service", service, "serviceLabel", service == null ? null : service.label,
                    "authorityId", authorityId, "authorityName", authorityName, "authorityPhone", authorityPhone,
                    "stationLat", stationLat, "stationLng", stationLng,
                    "distanceKm", distanceKm, "etaMin", etaMin, "state", state, "updatedAt", updatedAt,
                    "declined", declined);
        }

        public static Assignment from(Map<String, Object> m) {
            Assignment a = new Assignment();
            a.service = ServiceType.fromInstitution(Json.str(m, "service"));
            long aid = Json.lng(m, "authorityId", -1);
            a.authorityId = aid < 0 ? null : aid;
            a.authorityName = Json.str(m, "authorityName");
            a.authorityPhone = Json.str(m, "authorityPhone");
            a.stationLat = Json.dbl(m, "stationLat");
            a.stationLng = Json.dbl(m, "stationLng");
            a.distanceKm = Json.dbl(m, "distanceKm");
            long eta = Json.lng(m, "etaMin", -1);
            a.etaMin = eta < 0 ? null : (int) eta;
            a.state = State.valueOf(Json.str(m, "state"));
            a.updatedAt = Json.lng(m, "updatedAt", 0);
            for (Object o : Json.list(m, "declined")) a.declined.add(((Number) o).longValue());
            return a;
        }
    }

    /** A message or call sent to an emergency contact. */
    public static class Notice implements Json.Serializable {
        public String channel; // SMS | CALL
        public String name;
        public String to;
        public String status;  // SENT | FAILED | SIMULATED
        public String detail;
        public long at;

        public Map<String, Object> toJson() {
            return Json.map("channel", channel, "name", name, "to", to, "status", status, "detail", detail, "at", at);
        }

        public static Notice from(Map<String, Object> m) {
            Notice n = new Notice();
            n.channel = Json.str(m, "channel");
            n.name = Json.str(m, "name");
            n.to = Json.str(m, "to");
            n.status = Json.str(m, "status");
            n.detail = Json.str(m, "detail");
            n.at = Json.lng(m, "at", 0);
            return n;
        }
    }

    public static class Event implements Json.Serializable {
        public long at;
        public String text;

        public Map<String, Object> toJson() {
            return Json.map("at", at, "text", text);
        }

        public static Event from(Map<String, Object> m) {
            Event e = new Event();
            e.at = Json.lng(m, "at", 0);
            e.text = Json.str(m, "text");
            return e;
        }
    }

    // ------------------------------------------------------------- serialise

    public Map<String, Object> toJson() {
        return Json.map(
                "id", id, "shareCode", shareCode, "userId", userId, "type", type, "status", status,
                "lat", lat, "lng", lng, "accuracy", accuracy, "locationAt", locationAt, "note", note,
                "district", district, "createdAt", createdAt, "updatedAt", updatedAt, "closedAt", closedAt,
                "escalated", escalated, "closeReason", closeReason, "flags", flags,
                "assignments", assignments, "notices", notices, "timeline", timeline);
    }

    public static Incident from(Map<String, Object> m) {
        Incident i = new Incident();
        i.id = Json.lng(m, "id", 0);
        i.shareCode = Json.str(m, "shareCode");
        i.userId = Json.lng(m, "userId", 0);
        i.type = Json.str(m, "type");
        i.status = Status.valueOf(Json.str(m, "status"));
        i.lat = Json.dbl(m, "lat");
        i.lng = Json.dbl(m, "lng");
        i.accuracy = Json.dbl(m, "accuracy");
        i.locationAt = Json.lng(m, "locationAt", 0);
        i.note = Json.str(m, "note");
        i.district = Json.str(m, "district");
        i.createdAt = Json.lng(m, "createdAt", 0);
        i.updatedAt = Json.lng(m, "updatedAt", 0);
        i.closedAt = Json.lng(m, "closedAt", 0);
        i.escalated = Json.bool(m, "escalated", false);
        i.closeReason = Json.str(m, "closeReason");
        for (Object o : Json.list(m, "flags")) i.flags.add(String.valueOf(o));
        for (Object o : Json.list(m, "assignments")) i.assignments.add(Assignment.from(Json.obj(o)));
        for (Object o : Json.list(m, "notices")) i.notices.add(Notice.from(Json.obj(o)));
        for (Object o : Json.list(m, "timeline")) i.timeline.add(Event.from(Json.obj(o)));
        return i;
    }
}
