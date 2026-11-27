package sosync.util;

import java.util.regex.Pattern;

/**
 * Input validation, carried over from the original ExceptionHandling package
 * (InvalidEmailException / InvalidPhoneException / InvalidNIDException).
 */
public final class Validation {

    private static final Pattern EMAIL = Pattern.compile("^[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+$");
    /** Bangladeshi mobile: 01XXXXXXXXX, optionally with +88 / 88 prefix. */
    private static final Pattern BD_PHONE = Pattern.compile("^(\\+?88)?01[3-9]\\d{8}$");
    /** International E.164 as a fallback for contacts abroad. */
    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    /** 010XXXXXXXX is not assigned to any BD operator — used for demo data, never actually dialled. */
    private static final Pattern DEMO = Pattern.compile("^(\\+?88)?010\\d{8}$");
    private static final Pattern NID = Pattern.compile("^(\\d{10}|\\d{13}|\\d{17})$");
    private static final Pattern USERNAME = Pattern.compile("^[a-zA-Z0-9_.]{3,32}$");

    private Validation() {}

    public static class ValidationException extends RuntimeException {
        public final String field;

        public ValidationException(String field, String message) {
            super(message);
            this.field = field;
        }
    }

    public static String required(String value, String field, String label) {
        if (value == null || value.isBlank()) throw new ValidationException(field, label + " is required");
        return value.trim();
    }

    public static String email(String v, boolean required) {
        if (v == null || v.isBlank()) {
            if (required) throw new ValidationException("email", "Email is required");
            return null;
        }
        if (!EMAIL.matcher(v.trim()).matches()) throw new ValidationException("email", "Please enter a valid email address");
        return v.trim().toLowerCase();
    }

    public static String phone(String v, String field) {
        if (v == null || v.isBlank()) throw new ValidationException(field, "Phone number is required");
        String clean = v.replaceAll("[\\s()-]", "");
        if (BD_PHONE.matcher(clean).matches() || DEMO.matcher(clean).matches() || E164.matcher(clean).matches()) return clean;
        throw new ValidationException(field, "Use a valid phone number, e.g. 01712345678");
    }

    /** Normalise to E.164 so SMS / voice gateways accept it. */
    public static String toE164(String phone) {
        if (phone == null) return null;
        String p = phone.replaceAll("[\\s()-]", "");
        if (p.startsWith("+")) return p;
        if (p.startsWith("88")) return "+" + p;
        if (p.startsWith("01")) return "+88" + p;
        return p;
    }

    public static boolean isDemoNumber(String phone) {
        return phone != null && DEMO.matcher(phone.replaceAll("[\\s()-]", "")).matches();
    }

    public static String nid(String v) {
        if (v == null || v.isBlank()) return null;
        if (!NID.matcher(v.trim()).matches()) throw new ValidationException("nid", "NID must be 10, 13 or 17 digits");
        return v.trim();
    }

    public static String username(String v) {
        String u = required(v, "username", "Username");
        if (!USERNAME.matcher(u).matches())
            throw new ValidationException("username", "Username: 3–32 letters, numbers, dot or underscore");
        return u.toLowerCase();
    }

    public static String password(String v) {
        if (v == null || v.length() < 6) throw new ValidationException("password", "Password must be at least 6 characters");
        return v;
    }
}
