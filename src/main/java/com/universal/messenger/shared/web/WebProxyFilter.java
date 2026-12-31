package com.universal.messenger.shared.web;

import com.universal.messenger.shared.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The web app relays sign-in requests from its own server, so they all arrive from its address.
 * When a request proves it comes from the web app (shared secret), the visitor's address it
 * reports becomes the remote address, which keeps per-IP rate limits and the session list
 * accurate. Without a configured secret, or with a wrong one, the headers are ignored.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
class WebProxyFilter extends OncePerRequestFilter {

    static final String SECRET_HEADER = "X-Web-Proxy-Secret";
    static final String CLIENT_IP_HEADER = "X-Web-Client-IP";
    private static final Pattern IP = Pattern.compile("^[0-9A-Fa-f:.]{3,45}$");

    private final byte[] secret;

    WebProxyFilter(AppProperties props) {
        String value = props.web().proxySecret();
        this.secret = value == null ? new byte[0] : value.strip().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String ip = request.getHeader(CLIENT_IP_HEADER);
        if (ip == null || !IP.matcher(ip).matches() || !trusted(request.getHeader(SECRET_HEADER))) {
            chain.doFilter(request, response);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public String getRemoteAddr() {
                return ip;
            }
        }, response);
    }

    private boolean trusted(String provided) {
        return secret.length > 0 && provided != null
                && MessageDigest.isEqual(secret, provided.getBytes(StandardCharsets.UTF_8));
    }
}
