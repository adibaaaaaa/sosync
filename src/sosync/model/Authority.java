package sosync.model;

import java.util.Map;
import sosync.emergency.ServiceType;
import sosync.util.Json;

/** A hospital, police station or fire station. Was authority_info in MySQL. */
public class Authority implements Json.Serializable {

    public long id;
    public String username;
    public String passwordHash;
    public ServiceType service;
    public String name;
    public String phone;
    public String email;
    public String address;
    public String district;
    /** Station position — used to pick the nearest responder. */
    public Double lat;
    public Double lng;
    /** Fleet size: ambulances, fire engines or patrol cars. */
    public int totalUnits = 5;
    public long createdAt;

    public Map<String, Object> toJson() {
        Map<String, Object> m = publicView();
        m.put("passwordHash", passwordHash);
        return m;
    }

    public Map<String, Object> publicView() {
        return Json.map(
                "id", id, "role", "authority", "username", username, "service", service,
                "institution", service == null ? null : service.institution,
                "name", name, "phone", phone, "email", email, "address", address, "district", district,
                "lat", lat, "lng", lng, "totalUnits", totalUnits, "createdAt", createdAt);
    }

    public static Authority from(Map<String, Object> m) {
        Authority a = new Authority();
        a.id = Json.lng(m, "id", 0);
        a.username = Json.str(m, "username");
        a.passwordHash = Json.str(m, "passwordHash");
        a.service = ServiceType.fromInstitution(Json.str(m, "service"));
        a.name = Json.str(m, "name");
        a.phone = Json.str(m, "phone");
        a.email = Json.str(m, "email");
        a.address = Json.str(m, "address");
        a.district = Json.str(m, "district");
        a.lat = Json.dbl(m, "lat");
        a.lng = Json.dbl(m, "lng");
        a.totalUnits = (int) Json.lng(m, "totalUnits", 5);
        a.createdAt = Json.lng(m, "createdAt", 0);
        return a;
    }
}
