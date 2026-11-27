package sosync.emergency;

import static sosync.emergency.ServiceType.AMBULANCE;
import static sosync.emergency.ServiceType.FIRE;
import static sosync.emergency.ServiceType.POLICE;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Registry of all emergency types. Guide text comes from the original project. */
public final class EmergencyTypes {

    private EmergencyTypes() {}

    public static final class Medical implements Structure {
        public String code() { return "MEDICAL"; }
        public String label() { return "Medical"; }
        public String tagline() { return "An ambulance is being dispatched to you."; }
        public List<String> toDo() {
            return List.of(
                    "Stay calm and sit or lie down somewhere safe.",
                    "If someone is unconscious but breathing, turn them on their side.",
                    "Keep your phone on and unlock the door for responders.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Do not give food, drink or medicine unless a doctor tells you to.",
                    "Do not move a person with a possible neck or back injury.",
                    "Do not leave the patient alone.");
        }
        public List<ServiceType> services() { return List.of(AMBULANCE); }
        public String audio() { return "red.mp3"; }
    }

    public static final class Accident implements Structure {
        public String code() { return "ACCIDENT"; }
        public String label() { return "Accident"; }
        public String tagline() { return "Ambulance and police have your location."; }
        public List<String> toDo() {
            return List.of(
                    "Please stay calm and breathe slowly.",
                    "Kindly ask someone nearby to help and keep traffic away from you.",
                    "Please try to stay still and avoid moving too much.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Please do not panic or try to walk.",
                    "Kindly avoid taking food, drink, or medication.",
                    "Please do not ignore your injuries or delay getting help.");
        }
        public List<ServiceType> services() { return List.of(AMBULANCE, POLICE); }
        public String audio() { return "accident.mp3"; }
    }

    public static final class Fire implements Structure {
        public String code() { return "FIRE"; }
        public String label() { return "Fire"; }
        public String tagline() { return "Fire Service has been alerted with your location."; }
        public List<String> toDo() {
            return List.of(
                    "Please stay calm and raise the alarm immediately.",
                    "Evacuate using the nearest safe exit and use the stairs, not elevators.",
                    "Stay low to avoid smoke and move to a safe assembly point once outside.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Do not run without direction or go back for belongings.",
                    "Avoid using elevators or opening hot doors.",
                    "Do not use water on electrical or oil fires.");
        }
        public List<ServiceType> services() { return List.of(FIRE, AMBULANCE); }
        public String audio() { return "fire.mp3"; }
    }

    public static final class Crime implements Structure {
        public String code() { return "CRIME"; }
        public String label() { return "Crime"; }
        public String tagline() { return "Police have your live location."; }
        public List<String> toDo() {
            return List.of(
                    "Move to a safe place and stay calm.",
                    "Observe and remember key details (suspect, vehicle, direction).",
                    "Follow police instructions and assist if asked.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Do not confront or chase the criminal.",
                    "Avoid touching evidence or risking your safety.",
                    "Do not spread unverified info or panic others.");
        }
        public List<ServiceType> services() { return List.of(POLICE); }
        public String audio() { return "crime.mp3"; }
    }

    public static final class Earthquake implements Structure {
        public String code() { return "EARTHQUAKE"; }
        public String label() { return "Earthquake"; }
        public String tagline() { return "Rescue teams have been alerted."; }
        public List<String> toDo() {
            return List.of(
                    "Drop, cover and hold on under a sturdy table or against an interior wall.",
                    "Protect your head and neck and stay away from windows.",
                    "Wait until the shaking stops before moving to a safe open place.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Do not run during the shaking.",
                    "Avoid elevators, glass and tall furniture.",
                    "Do not rush outside until it is safe to do so.");
        }
        public List<ServiceType> services() { return List.of(FIRE, AMBULANCE); }
        public String audio() { return "earthquake.mp3"; }
    }

    /** The big red button — type unknown, so everyone is alerted. Was Emergency.Red. */
    public static final class General implements Structure {
        public String code() { return "SOS"; }
        public String label() { return "SOS"; }
        public String tagline() { return "All nearby services have been alerted."; }
        public List<String> toDo() {
            return List.of(
                    "Stay calm and move to the nearest safe, open area.",
                    "Keep a safe distance from fire, unstable structures, traffic, or suspicious activity.",
                    "Stay alert and follow official emergency instructions.");
        }
        public List<String> notToDo() {
            return List.of(
                    "Do not panic or run blindly.",
                    "Do not enter damaged buildings or unsafe areas.",
                    "Do not spread unverified information or create crowding.");
        }
        public List<ServiceType> services() { return List.of(POLICE, AMBULANCE, FIRE); }
        public String audio() { return "red.mp3"; }
    }

    private static final Map<String, Structure> ALL = new LinkedHashMap<>();

    static {
        for (Structure s : List.of(new General(), new Medical(), new Accident(), new Fire(), new Crime(), new Earthquake())) {
            ALL.put(s.code(), s);
        }
    }

    public static Structure get(String code) {
        if (code == null) return null;
        return ALL.get(code.trim().toUpperCase());
    }

    public static List<Structure> all() {
        return List.copyOf(ALL.values());
    }

    public static Map<String, Object> describe(Structure s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", s.code());
        m.put("label", s.label());
        m.put("tagline", s.tagline());
        m.put("toDo", s.toDo());
        m.put("notToDo", s.notToDo());
        m.put("services", s.services().stream().map(Enum::name).toList());
        m.put("audio", "/audio/" + s.audio());
        return m;
    }
}
