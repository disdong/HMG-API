package kr.hscan.recorder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Which hscan methods may be called. Read-only by name and by shape: the name starts
 * with get/is/has (or navi_get), has none of the words below (anything that sends, changes or starts
 * something, and anything personal), takes no argument or one unit byte (called with 0),
 * and returns a plain value. Everything else is only listed, never called.
 * Plain Java (no Android) so test.sh checks it off the car.
 */
final class SafeFilter {
    private SafeFilter() {}

    static final String[] READ_PREFIXES = { "get", "is", "has", "navi_get" };

    /** whole words (from camelCase and snake_case) that keep a method from being called */
    static final Set<String> BLOCK = new HashSet<String>(Arrays.asList(
        // sends, changes or asks the car for something (status words like start, open, gear
        // position stay: "isEngineStart", "getDoorOpen" only report)
        "set", "put", "request", "req", "reset", "send", "clear", "update", "write", "save",
        "register", "unregister", "listener", "callback", "diag", "dtc", "modem", "sms", "call",
        "dump", "log", "file", "delete", "remove", "ota", "download", "upload", "trigger", "toggle",
        // personal or secret (phone numbers in a value are hidden by Values too)
        "vin", "serial", "imei", "imsi", "iccid", "msisdn", "phone", "tel", "telno", "mdn",
        "account", "user", "token", "secret", "crypt", "cert", "certificate", "password", "passwd", "pass",
        "pin", "auth", "identification", "location", "gps", "latitude", "longitude",
        "address", "addr", "mac", "email", "contact", "profile", "owner", "nickname", "plate"));

    /** why a method is only listed ("" when it may be read) */
    static String whyNot(String name, Class<?>[] params, Class<?> ret) {
        String lower = name.toLowerCase(Locale.ROOT);
        boolean prefix = false;
        for (String p : READ_PREFIXES) if (lower.startsWith(p)) prefix = true;
        if (!prefix) return "읽기 함수 이름(get/is/has)이 아님";
        for (String w : words(name)) if (BLOCK.contains(w)) return "제외 단어: " + w;
        if (params.length > 1 || (params.length == 1 && params[0] != byte.class)) return "입력값이 필요함";
        if (!plain(ret)) return "반환형이 단순 값이 아님: " + ret.getName();
        return "";
    }

    static boolean plain(Class<?> c) {
        if (c == void.class) return false;
        if (c.isPrimitive() || c == String.class || Number.class.isAssignableFrom(c) || c == Boolean.class || c == Character.class) return true;
        return c.isArray() && c.getComponentType().isPrimitive();
    }

    /** "getXEV_Bms_GDS_SOH" -> [get, xev, bms, gds, soh]; "getVINNumber" -> [get, vin, number] */
    static List<String> words(String name) {
        List<String> out = new ArrayList<String>();
        StringBuilder w = new StringBuilder();
        int n = name.length();
        for (int i = 0; i < n; i++) {
            char c = name.charAt(i);
            if (c == '_' || c == '$' || Character.isDigit(c)) { flush(w, out); continue; }
            if (Character.isUpperCase(c) && w.length() > 0) {
                char prev = name.charAt(i - 1);
                boolean nextLower = i + 1 < n && Character.isLowerCase(name.charAt(i + 1));
                if (Character.isLowerCase(prev) || (Character.isUpperCase(prev) && nextLower)) flush(w, out);
            }
            w.append(c);
        }
        flush(w, out);
        return out;
    }

    private static void flush(StringBuilder w, List<String> out) {
        if (w.length() > 0) out.add(w.toString().toLowerCase(Locale.ROOT));
        w.setLength(0);
    }
}
