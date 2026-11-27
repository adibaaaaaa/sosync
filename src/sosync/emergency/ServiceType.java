package sosync.emergency;

/** The three responder services. Matches the authority "Institution type" from the old signup form. */
public enum ServiceType {
    AMBULANCE("Hospital", "Ambulance"),
    FIRE("Fire Service", "Fire Service"),
    POLICE("Police Station", "Police");

    /** Institution type an authority registers as. */
    public final String institution;
    /** What a citizen sees. */
    public final String label;

    ServiceType(String institution, String label) {
        this.institution = institution;
        this.label = label;
    }

    public static ServiceType fromInstitution(String s) {
        if (s == null) return null;
        for (ServiceType t : values()) {
            if (t.institution.equalsIgnoreCase(s) || t.name().equalsIgnoreCase(s) || t.label.equalsIgnoreCase(s)) return t;
        }
        return null;
    }
}
