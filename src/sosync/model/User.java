package sosync.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import sosync.util.Json;

/** A citizen who can raise emergencies. Was user_info in MySQL. */
public class User implements Json.Serializable {

    public long id;
    public String username;
    public String passwordHash;
    public String name;
    public String gender;
    public String age;
    public String phone;
    public String nid;
    public String email;
    public String bloodGroup;
    public String allergies;
    public String medicalNotes;
    public String district;
    public List<Contact> contacts = new ArrayList<>();
    /** Open the phone dialer to 999 automatically when SOS is sent. */
    public boolean autoDial = true;
    /** Seconds the user has to cancel an accidental tap (original app: 10). */
    public int countdown = 10;
    public boolean voiceGuide = true;
    public long createdAt;

    // --- trust & safety
    /** Proved ownership of {@link #phone} with a one-time SMS code. */
    public boolean phoneVerified;
    public String otpHash;
    public long otpExpiresAt;
    public long otpSentAt;
    public int otpAttempts;
    /** Emergencies cancelled by the citizen or flagged as false alarms by responders. */
    public int falseAlarms;
    /** Suspended by an administrator after abuse. Suspended users are told to call 999. */
    public boolean suspended;

    public static class Contact implements Json.Serializable {
        public String name;
        public String phone;
        public String relation;
        /** Place a voice call as well as an SMS. */
        public boolean call = true;

        public Map<String, Object> toJson() {
            return Json.map("name", name, "phone", phone, "relation", relation, "call", call);
        }

        public static Contact from(Map<String, Object> m) {
            Contact c = new Contact();
            c.name = Json.str(m, "name");
            c.phone = Json.str(m, "phone");
            c.relation = Json.str(m, "relation");
            c.call = Json.bool(m, "call", true);
            return c;
        }
    }

    /** Copies every editable field (not id, username, password or trust flags) from a validated draft. */
    public void copyProfileFrom(User d) {
        if (d.phone != null && !d.phone.equals(phone)) phoneVerified = false; // new number must be re-verified
        name = d.name; gender = d.gender; age = d.age; phone = d.phone; nid = d.nid; email = d.email;
        bloodGroup = d.bloodGroup; allergies = d.allergies; medicalNotes = d.medicalNotes; district = d.district;
        contacts = d.contacts; autoDial = d.autoDial; countdown = d.countdown; voiceGuide = d.voiceGuide;
    }

    /** Storage form — includes secrets. */
    public Map<String, Object> toJson() {
        Map<String, Object> m = publicView();
        m.put("passwordHash", passwordHash);
        m.put("otpHash", otpHash);
        m.put("otpExpiresAt", otpExpiresAt);
        m.put("otpSentAt", otpSentAt);
        m.put("otpAttempts", otpAttempts);
        return m;
    }

    /** What the API returns to the citizen — never secrets. */
    public Map<String, Object> publicView() {
        return Json.map(
                "id", id, "role", "user", "username", username, "name", name, "gender", gender, "age", age,
                "phone", phone, "nid", nid, "email", email, "bloodGroup", bloodGroup, "allergies", allergies,
                "medicalNotes", medicalNotes, "district", district, "contacts", contacts,
                "autoDial", autoDial, "countdown", countdown, "voiceGuide", voiceGuide, "createdAt", createdAt,
                "phoneVerified", phoneVerified, "falseAlarms", falseAlarms, "suspended", suspended);
    }

    /** The slice of a citizen's data a responder needs on scene. */
    public Map<String, Object> responderView() {
        return Json.map(
                "id", id, "name", name, "gender", gender, "age", age, "phone", phone,
                "phoneVerified", phoneVerified, "falseAlarms", falseAlarms,
                "bloodGroup", bloodGroup, "allergies", allergies, "medicalNotes", medicalNotes,
                "district", district, "contacts", contacts);
    }

    /** Admin console row. */
    public Map<String, Object> adminView() {
        return Json.map(
                "id", id, "username", username, "name", name, "phone", phone, "district", district,
                "phoneVerified", phoneVerified, "falseAlarms", falseAlarms, "suspended", suspended,
                "contacts", contacts.size(), "createdAt", createdAt);
    }

    public static User from(Map<String, Object> m) {
        User u = new User();
        u.id = Json.lng(m, "id", 0);
        u.username = Json.str(m, "username");
        u.passwordHash = Json.str(m, "passwordHash");
        u.name = Json.str(m, "name");
        u.gender = Json.str(m, "gender");
        u.age = Json.str(m, "age");
        u.phone = Json.str(m, "phone");
        u.nid = Json.str(m, "nid");
        u.email = Json.str(m, "email");
        u.bloodGroup = Json.str(m, "bloodGroup");
        u.allergies = Json.str(m, "allergies");
        u.medicalNotes = Json.str(m, "medicalNotes");
        u.district = Json.str(m, "district");
        for (Object o : Json.list(m, "contacts")) u.contacts.add(Contact.from(Json.obj(o)));
        u.autoDial = Json.bool(m, "autoDial", true);
        u.countdown = (int) Json.lng(m, "countdown", 10);
        u.voiceGuide = Json.bool(m, "voiceGuide", true);
        u.createdAt = Json.lng(m, "createdAt", 0);
        u.phoneVerified = Json.bool(m, "phoneVerified", false);
        u.otpHash = Json.str(m, "otpHash");
        u.otpExpiresAt = Json.lng(m, "otpExpiresAt", 0);
        u.otpSentAt = Json.lng(m, "otpSentAt", 0);
        u.otpAttempts = (int) Json.lng(m, "otpAttempts", 0);
        u.falseAlarms = (int) Json.lng(m, "falseAlarms", 0);
        u.suspended = Json.bool(m, "suspended", false);
        return u;
    }
}
