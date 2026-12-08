package org.mcrf.steerprep;

import java.util.*;

/** V2Ray DAT category and attribute names. ! is part of an attribute key, not negation. */
public final class GeoSiteSelector {
    private GeoSiteSelector() {}
    public static boolean valid(String kind, String code) {
        return ("geoip".equals(kind) && code.matches("[a-zA-Z0-9_-]{1,64}")) ||
            ("geosite".equals(kind) && code.length() <= 256 &&
                code.matches("[a-zA-Z0-9_-][a-zA-Z0-9_!-]{0,63}(?:@!?[a-zA-Z0-9_-]{1,64}){0,8}"));
    }
    public static String base(String code) { return code.split("@", -1)[0]; }
    public static Set<String> attributes(String code) {
        String[] parts=code.toLowerCase(Locale.ROOT).split("@", -1);
        return new LinkedHashSet<>(Arrays.asList(parts).subList(1,parts.length));
    }
}
