package com.universal.messenger.shared.security;

import com.universal.messenger.shared.error.ApiException;
import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Resolves {@link AuthUser} controller parameters from the security context.
 * Parameters typed {@code AuthUser} are required; an anonymous request gets 401.
 * Use {@code @Nullable}-style handling by declaring {@code java.util.Optional<AuthUser>}.
 */
public class AuthUserArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType().equals(AuthUser.class)
                || (parameter.getParameterType().equals(java.util.Optional.class)
                && parameter.getGenericParameterType().getTypeName().contains(AuthUser.class.getName()));
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        AuthUser user = current();
        if (parameter.getParameterType().equals(java.util.Optional.class)) {
            return java.util.Optional.ofNullable(user);
        }
        if (user == null) {
            throw ApiException.unauthorized("unauthorized", "Authentication is required");
        }
        return user;
    }

    public static AuthUser current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken token) {
            Jwt jwt = token.getToken();
            String session = jwt.getClaimAsString(AuthUser.SESSION_CLAIM);
            return new AuthUser(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("email"),
                    jwt.getId(), jwt.getExpiresAt(),
                    session == null ? null : UUID.fromString(session));
        }
        return null;
    }
}
