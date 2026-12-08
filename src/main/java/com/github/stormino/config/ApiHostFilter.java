package com.github.stormino.config;

import com.github.stormino.service.auth.ApiTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The API host ({@code API_HOST}): no SSO in front, so every request needs a personal API token
 * ({@code Authorization: Bearer hos_...}) and acts as the token's user. Only {@code /api/v1} is served
 * there, tokens cannot be managed with a token, and whatever identity headers the client sent
 * ({@code Remote-User}, {@code Remote-Groups}, ...) are replaced, so they cannot be forged. Requests to
 * any other host pass through untouched (Authelia authenticates them).
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiHostFilter extends OncePerRequestFilter {

    static final String USER_HEADER = "Remote-User";
    /** Identity headers Authelia sets; on the API host they come from the token only. */
    static final Set<String> IDENTITY_HEADERS = Set.of("remote-user", "remote-groups", "remote-email", "remote-name");
    static final String API_PREFIX = "/api/v1/";
    static final String TOKENS_PATH = "/api/v1/tokens";

    private final Set<String> hosts;
    private final ApiTokenService tokens;

    public ApiHostFilter(AppProperties properties, ApiTokenService tokens) {
        this.hosts = properties.getApi().hosts();
        this.tokens = tokens;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return hosts.isEmpty() || !hosts.contains(request.getServerName().toLowerCase(Locale.ROOT));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith(API_PREFIX)) {
            problem(response, HttpServletResponse.SC_NOT_FOUND, "Not Found", "Only /api/v1 is available on this host");
            return;
        }
        Optional<String> user = bearer(request).flatMap(tokens::authenticate);
        if (user.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"HoS\"");
            problem(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized",
                    "A valid API token is required: Authorization: Bearer hos_... (create one in Settings)");
            return;
        }
        if (path.equals(TOKENS_PATH) || path.startsWith(TOKENS_PATH + "/")) {
            problem(response, HttpServletResponse.SC_FORBIDDEN, "Forbidden", "API tokens are managed in the app, not with a token");
            return;
        }
        chain.doFilter(new AsUser(request, user.get()), response);
    }

    static Optional<String> bearer(HttpServletRequest request) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = auth.substring(7).strip();
        return token.isEmpty() ? Optional.empty() : Optional.of(token);
    }

    private static void problem(HttpServletResponse response, int status, String title, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail.replace("\"", "'") + "\"}");
    }

    /** The request as the token's user: Remote-User is the user, the other identity headers are gone. */
    static final class AsUser extends HttpServletRequestWrapper {
        private final String user;

        AsUser(HttpServletRequest request, String user) {
            super(request);
            this.user = user;
        }

        private static boolean identity(String name) {
            return name != null && IDENTITY_HEADERS.contains(name.toLowerCase(Locale.ROOT));
        }

        @Override
        public String getHeader(String name) {
            if (identity(name)) {
                return USER_HEADER.equalsIgnoreCase(name) ? user : null;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (identity(name)) {
                return USER_HEADER.equalsIgnoreCase(name) ? Collections.enumeration(List.of(user)) : Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>();
            for (Enumeration<String> e = super.getHeaderNames(); e.hasMoreElements(); ) {
                String n = e.nextElement();
                if (!identity(n)) {
                    names.add(n);
                }
            }
            names.add(USER_HEADER);
            return Collections.enumeration(names);
        }
    }
}
