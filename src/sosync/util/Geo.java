package sosync.util;

public final class Geo {

    private Geo() {}

    /** Great-circle distance in kilometres. */
    public static double km(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

    /** Rough city-traffic ETA: 25 km/h average plus 3 minutes to roll out. */
    public static int etaMinutes(double km) {
        return (int) Math.round(3 + km / 25.0 * 60.0);
    }

    public static boolean valid(Double lat, Double lng) {
        return lat != null && lng != null && lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180;
    }

    public static String mapsLink(Double lat, Double lng) {
        if (!valid(lat, lng)) return null;
        return String.format(java.util.Locale.ROOT, "https://maps.google.com/?q=%.6f,%.6f", lat, lng);
    }
}
