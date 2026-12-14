package kr.hscan.recorder;

import java.util.regex.Pattern;

/**
 * Turns a value into one CSV-safe line, and hides anything that looks personal even when
 * the method's name didn't say so (a VIN, a phone number, a long digit string, an email,
 * a MAC address). Plain Java (no Android) so test.sh checks it off the car.
 */
final class Values {
    private Values() {}

    static final String HIDDEN = "[가림]";
    private static final Pattern VIN = Pattern.compile("[A-HJ-NPR-Z0-9]{17}");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d[\\d -]{8,}\\d");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+");
    private static final Pattern MAC = Pattern.compile("(?i)([0-9a-f]{2}[:-]){5}[0-9a-f]{2}");

    static String text(Object v) {
        if (v == null) return "null";
        if (v instanceof String) return redact((String) v);
        if (v instanceof byte[]) {
            byte[] b = (byte[]) v;
            StringBuilder s = new StringBuilder("0x");
            for (byte x : b) s.append(String.format("%02x", x & 0xff));
            return s.toString();
        }
        if (v instanceof int[]) return java.util.Arrays.toString((int[]) v);
        if (v instanceof long[]) return java.util.Arrays.toString((long[]) v);
        if (v instanceof float[]) return java.util.Arrays.toString((float[]) v);
        if (v instanceof double[]) return java.util.Arrays.toString((double[]) v);
        if (v instanceof short[]) return java.util.Arrays.toString((short[]) v);
        if (v instanceof boolean[]) return java.util.Arrays.toString((boolean[]) v);
        if (v instanceof char[]) return redact(new String((char[]) v));
        return String.valueOf(v);
    }

    static String redact(String s) {
        String t = s.trim();
        if (VIN.matcher(t.toUpperCase(java.util.Locale.ROOT)).find() || LONG_DIGITS.matcher(t).find()
                || EMAIL.matcher(t).find() || MAC.matcher(t).find()) return HIDDEN;
        return s;
    }

    /** one CSV field */
    static String csv(String s) {
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) return s;
        return "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + "\"";
    }
}
