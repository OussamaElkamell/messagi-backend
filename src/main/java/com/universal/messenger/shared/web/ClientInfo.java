package com.universal.messenger.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Network details of the calling client. The remote address honours X-Forwarded-For only
 * when {@code server.forward-headers-strategy} is enabled (i.e. behind a trusted proxy).
 */
public record ClientInfo(String ipAddress, String userAgent) {

    private static final int MAX_UA = 512;

    public static ClientInfo from(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        if (ua != null && ua.length() > MAX_UA) {
            ua = ua.substring(0, MAX_UA);
        }
        return new ClientInfo(compactIpv6(request.getRemoteAddr()), ua);
    }

    /** Writes a full IPv6 literal (as Tomcat reports it) in its short form, e.g. {@code 0:0:0:0:0:0:0:1} as {@code ::1}. */
    static String compactIpv6(String address) {
        if (address == null || address.indexOf(':') < 0 || address.contains("::") || address.contains("%")) {
            return address;
        }
        String[] groups = address.split(":", -1);
        if (groups.length != 8) {
            return address;
        }
        int bestStart = -1;
        int bestLength = 0;
        for (int i = 0; i < 8; ) {
            if (isZero(groups[i])) {
                int j = i;
                while (j < 8 && isZero(groups[j])) {
                    j++;
                }
                if (j - i > bestLength) {
                    bestStart = i;
                    bestLength = j - i;
                }
                i = j;
            } else {
                i++;
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (bestLength >= 2 && i == bestStart) {
                out.append(i == 0 ? "::" : ":");
                i += bestLength - 1;
                continue;
            }
            out.append(groups[i].replaceFirst("^0+(?=.)", "").toLowerCase());
            if (i < 7) {
                out.append(':');
            }
        }
        return out.toString();
    }

    private static boolean isZero(String group) {
        return group.matches("0+");
    }

    /** Client of the request bound to the current thread, or an empty value outside a request. */
    public static ClientInfo current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return from(attrs.getRequest());
        }
        return new ClientInfo(null, null);
    }
}
