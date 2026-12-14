package com.example.fitapp.diagnostics;

import java.util.Set;

final class SafeFields {
    private static final String FRAME = "(?:TransientRetry|JwtInterceptor|AdminInterceptor|GlobalExceptionHandler):-?[0-9]{1,9}";

    static String frames(String route, String frames) {
        return !"private".equals(route) && frames != null && frames.matches(FRAME + "(?:," + FRAME + "){0,2}")
                ? frames : null;
    }

    static String id(String id) { return id != null && id.matches("[0-9a-f]{32}") ? id : null; }

    static String reason(String reason) {
        return reason != null && Set.of("DB_AUTH","DB_TIMEOUT","DB_CONNECTION").contains(reason) ? reason : "UNKNOWN";
    }
}
