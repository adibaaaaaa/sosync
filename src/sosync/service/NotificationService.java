package sosync.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import sosync.emergency.Structure;
import sosync.model.Incident;
import sosync.model.Incident.Notice;
import sosync.model.User;
import sosync.util.Geo;
import sosync.util.Json;
import sosync.util.Validation;

/**
 * Alerts a citizen's emergency contacts with an SMS (location + live tracking link)
 * and an automated voice call, through Twilio's REST API.
 *
 * Without Twilio credentials it runs in DEMO mode: nothing is sent, every notice is
 * recorded as SIMULATED so the whole flow can still be shown end-to-end.
 */
public class NotificationService {

    private final String sid, token, from, baseUrl;
    private final boolean callStations;
    private final boolean stationSms;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "notify");
        t.setDaemon(true);
        return t;
    });

    public NotificationService(Config cfg) {
        this.sid = cfg.get("TWILIO_ACCOUNT_SID", null);
        this.token = cfg.get("TWILIO_AUTH_TOKEN", null);
        this.from = cfg.get("TWILIO_FROM_NUMBER", null);
        this.baseUrl = stripSlash(cfg.get("PUBLIC_BASE_URL", "http://localhost:" + cfg.getInt("PORT", 8080)));
        this.callStations = cfg.getBool("CALL_STATIONS", false);
        this.stationSms = cfg.getBool("STATION_SMS", true);
    }

    public boolean live() {
        return sid != null && token != null && from != null;
    }

    public String trackingUrl(Incident i) {
        return baseUrl + "/track?c=" + i.shareCode;
    }

    /** Runs in the background; {@code onDone} receives the notices to append to the incident. */
    public void alertContacts(User user, Incident incident, Structure type, Consumer<List<Notice>> onDone) {
        final String sms = smsText(user, incident, type);
        final String voice = voiceText(user, type);
        final List<User.Contact> contacts = List.copyOf(user.contacts);
        pool.submit(() -> {
            List<Notice> out = new ArrayList<>();
            for (User.Contact c : contacts) {
                String to = Validation.toE164(c.phone);
                out.add(send("SMS", c.name, to, () -> twilio("Messages.json", Map.of("To", to, "From", from, "Body", sms))));
                if (c.call) {
                    out.add(send("CALL", c.name, to, () -> twilio("Calls.json", Map.of("To", to, "From", from, "Twiml", twiml(voice)))));
                }
            }
            onDone.accept(out);
        });
    }

    /**
     * Sends a phone-verification code. Returns true if it went out by SMS; false in demo mode
     * (the caller then shows the code on screen so the flow can still be tried).
     */
    public boolean sendOtp(String phone, String code) {
        String to = Validation.toE164(phone);
        if (!live() || Validation.isDemoNumber(to)) {
            System.out.println("[notify] (demo) verification code for " + to + ": " + code);
            return false;
        }
        Notice n = send("SMS", "verify", to, () -> twilio("Messages.json", Map.of("To", to, "From", from,
                "Body", "Your SOSync code is " + code + ". It expires in 10 minutes. Never share it.")));
        return "SENT".equals(n.status);
    }

    /** Text the station's direct line too, in case nobody is watching the dashboard (STATION_SMS, default on). */
    public void smsStation(String stationName, String phone, Structure type, Incident inc, Consumer<Notice> onDone) {
        if (!stationSms || phone == null) return;
        String to = Validation.toE164(phone);
        String map = Geo.mapsLink(inc.lat, inc.lng);
        String body = "SOSync DISPATCH: " + type.label() + " emergency assigned to " + stationName
                + (map != null ? ". Location: " + map : "") + ". Accept it on your SOSync dashboard: " + baseUrl + "/dashboard";
        pool.submit(() -> onDone.accept(send("SMS", stationName, to, () -> twilio("Messages.json",
                Map.of("To", to, "From", from, "Body", body)))));
    }

    public String baseUrl() { return baseUrl; }

    /** Optional: robo-call the assigned station's own line (CALL_STATIONS=true). */
    public void callStation(String stationName, String phone, User user, Structure type, Consumer<Notice> onDone) {
        if (!callStations || phone == null) return;
        String to = Validation.toE164(phone);
        String text = "This is an automated SOSync dispatch. A " + type.label() + " emergency has been assigned to "
                + stationName + ". Patient " + safe(user.name) + ". Open your SOSync dashboard now for the live location.";
        pool.submit(() -> onDone.accept(send("CALL", stationName, to, () -> twilio("Calls.json",
                Map.of("To", to, "From", from, "Twiml", twiml(text))))));
    }

    // -------------------------------------------------------------- internal

    private interface Call { String run() throws Exception; }

    private Notice send(String channel, String name, String to, Call call) {
        Notice n = new Notice();
        n.channel = channel;
        n.name = name;
        n.to = to;
        n.at = System.currentTimeMillis();
        if (!live() || Validation.isDemoNumber(to)) {
            n.status = "SIMULATED";
            n.detail = live() ? "Demo number (010…) — not dialled" : "Demo mode — add Twilio keys to send for real";
            System.out.println("[notify] (demo) " + channel + " -> " + to);
            return n;
        }
        try {
            n.detail = call.run();
            n.status = "SENT";
        } catch (Exception e) {
            n.status = "FAILED";
            n.detail = e.getMessage();
            System.err.println("[notify] " + channel + " to " + to + " failed: " + e.getMessage());
        }
        return n;
    }

    private String twilio(String resource, Map<String, String> form) throws Exception {
        StringJoiner body = new StringJoiner("&");
        form.forEach((k, v) -> body.add(enc(k) + "=" + enc(v)));
        String auth = Base64.getEncoder().encodeToString((sid + ":" + token).getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.twilio.com/2010-04-01/Accounts/" + sid + "/" + resource))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Basic " + auth)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        Map<String, Object> json = Json.parseObject(res.body());
        if (res.statusCode() >= 300) throw new IllegalStateException(String.valueOf(json.getOrDefault("message", "HTTP " + res.statusCode())));
        return "id " + json.get("sid");
    }

    private String smsText(User u, Incident i, Structure type) {
        String when = new SimpleDateFormat("h:mm a").format(new Date(i.createdAt));
        StringBuilder sb = new StringBuilder();
        sb.append("SOSync EMERGENCY: ").append(safe(u.name)).append(" sent a ").append(type.label())
          .append(" alert at ").append(when).append(".\n");
        String map = Geo.mapsLink(i.lat, i.lng);
        if (map != null) sb.append("Location: ").append(map).append('\n');
        sb.append("Live status: ").append(trackingUrl(i)).append('\n');
        sb.append("Services alerted: ").append(String.join(", ", type.services().stream().map(s -> s.label).toList())).append('\n');
        if (u.bloodGroup != null && !u.bloodGroup.isBlank()) sb.append("Blood group: ").append(u.bloodGroup).append('\n');
        if (u.phone != null) sb.append("Call them: ").append(u.phone);
        return sb.toString();
    }

    private String voiceText(User u, Structure type) {
        return "This is an automated emergency alert from SOSync. " + safe(u.name) + " has reported a "
                + type.label() + " emergency and needs help. Their live location has been sent to you by text message. "
                + "Emergency services have already been notified.";
    }

    private static String twiml(String text) {
        String t = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<Response><Say voice=\"alice\">" + t + "</Say><Pause length=\"1\"/><Say voice=\"alice\">" + t + "</Say></Response>";
    }

    private static String safe(String s) { return s == null || s.isBlank() ? "A SOSync user" : s; }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private static String stripSlash(String s) { return s.endsWith("/") ? s.substring(0, s.length() - 1) : s; }
}
