package com.universal.messenger.auth.internal;

import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Defence in depth for the endpoints authenticated by the refresh cookie: besides the
 * SameSite=Strict cookie, the request must come from an allowed web-app origin.
 */
@Component
public class OriginGuard {

    private final List<String> allowedOrigins;

    OriginGuard(AppProperties props) {
        this.allowedOrigins = props.cors().allowedOrigins();
    }

    public void require(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null) {
            String referer = request.getHeader("Referer");
            if (referer != null) {
                try {
                    URI uri = URI.create(referer);
                    origin = uri.getScheme() + "://" + uri.getAuthority();
                } catch (IllegalArgumentException ignored) {
                    origin = null;
                }
            }
        }
        if (origin == null || !allowedOrigins.contains(origin)) {
            throw ApiException.forbidden("origin_not_allowed", "Request origin is not allowed");
        }
    }
}
