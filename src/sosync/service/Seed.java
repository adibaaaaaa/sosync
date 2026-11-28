package sosync.service;

import sosync.emergency.ServiceType;
import sosync.model.Authority;
import sosync.model.User;
import sosync.util.Passwords;

/**
 * Demo data so the app is usable on first run. Phone numbers use the unassigned
 * 010 prefix on purpose so nothing real is ever called by accident.
 */
public final class Seed {

    private Seed() {}

    public static final String DEMO_PASSWORD = "demo123";

    public static void run(Store store) {
        if (store.userCount() > 0 || !store.authorities(a -> true).isEmpty()) return;
        System.out.println("[seed] empty database - adding demo citizen and Dhaka stations (password: " + DEMO_PASSWORD + ")");

        station(store, "dmch", ServiceType.AMBULANCE, "Dhaka Medical College Hospital", "Bakshibazar, Dhaka", 23.7257, 90.3976, 8);
        station(store, "square", ServiceType.AMBULANCE, "Square Hospital Emergency", "Panthapath, Dhaka", 23.7530, 90.3815, 5);
        station(store, "kurmitola", ServiceType.AMBULANCE, "Kurmitola General Hospital", "Cantonment, Dhaka", 23.8195, 90.4040, 6);
        station(store, "fire.hq", ServiceType.FIRE, "Fire Service HQ (Siddique Bazar)", "Kazi Alauddin Rd, Dhaka", 23.7215, 90.4088, 10);
        station(store, "fire.tejgaon", ServiceType.FIRE, "Tejgaon Fire Station", "Tejgaon, Dhaka", 23.7640, 90.3990, 6);
        station(store, "fire.mirpur", ServiceType.FIRE, "Mirpur Fire Station", "Mirpur 10, Dhaka", 23.8065, 90.3685, 5);
        station(store, "police.ramna", ServiceType.POLICE, "Ramna Model Police Station", "Ramna, Dhaka", 23.7445, 90.4040, 8);
        station(store, "police.gulshan", ServiceType.POLICE, "Gulshan Police Station", "Gulshan 2, Dhaka", 23.7925, 90.4160, 6);
        station(store, "police.dhanmondi", ServiceType.POLICE, "Dhanmondi Model Police Station", "Dhanmondi, Dhaka", 23.7465, 90.3760, 6);

        User u = new User();
        u.username = "demo";
        u.passwordHash = Passwords.hash(DEMO_PASSWORD);
        u.name = "Nazifah Rahman";
        u.gender = "Female";
        u.age = "21";
        u.phone = "01000000100";
        u.bloodGroup = "B+";
        u.allergies = "Penicillin";
        u.district = "Dhaka";
        u.phoneVerified = true;
        User.Contact mum = new User.Contact();
        mum.name = "Ammu";
        mum.relation = "Mother";
        mum.phone = "01000000101";
        User.Contact bro = new User.Contact();
        bro.name = "Rafi";
        bro.relation = "Brother";
        bro.phone = "01000000102";
        bro.call = false;
        u.contacts.add(mum);
        u.contacts.add(bro);
        store.addUser(u);
    }

    private static void station(Store store, String username, ServiceType svc, String name, String address,
                                double lat, double lng, int units) {
        Authority a = new Authority();
        a.username = username;
        a.passwordHash = Passwords.hash(DEMO_PASSWORD);
        a.service = svc;
        a.name = name;
        a.address = address;
        a.district = "Dhaka";
        a.lat = lat;
        a.lng = lng;
        a.totalUnits = units;
        a.status = Authority.Status.APPROVED;
        a.phone = String.format("0100000%04d", store.authorities(x -> true).size() + 1);
        store.addAuthority(a);
    }
}
