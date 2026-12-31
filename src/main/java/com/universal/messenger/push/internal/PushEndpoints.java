package com.universal.messenger.push.internal;

import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Checks what a browser says its push address is. The server later sends requests there, so only the
 * browsers' own push services are accepted: anything else could aim those requests at our network.
 */
public final class PushEndpoints {

    private static final List<String> SERVICES = List.of("fcm.googleapis.com", ".push.services.mozilla.com",
            ".push.apple.com", ".notify.windows.com");

    private PushEndpoints() {
    }

    public static boolean isValid(String endpoint, String p256dh, String auth) {
        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean known = SERVICES.stream().anyMatch(s -> s.startsWith(".") ? host.endsWith(s) : host.equals(s));
            if (!known || !"https".equals(uri.getScheme()) || uri.getPort() != -1 || uri.getRawUserInfo() != null) {
                return false;
            }
            P256.publicKey(Base64.getUrlDecoder().decode(p256dh));
            return Base64.getUrlDecoder().decode(auth).length == 16;
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return false;
        }
    }
}
