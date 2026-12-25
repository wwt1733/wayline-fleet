package io.github.wwt1733.wayline;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class ApiAccess extends OncePerRequestFilter {
    private final String key;
    private final String feedKey;
    private final boolean local;

    public ApiAccess(@Value("${wayline.key}") String key, @Value("${wayline.feed-key}") String feedKey,
                     @Value("${server.address}") String address) {
        this.local = Set.of("localhost","127.0.0.1","::1").contains(address);
        if ((!local || !key.isBlank()) && key.length() < 24)
            throw new IllegalStateException("Set API_KEY to at least 24 characters");
        if (!feedKey.isEmpty() && (feedKey.length()<24 || feedKey.equals(key)))
            throw new IllegalStateException("Use a separate FEED_KEY of at least 24 characters");
        this.key = key;
        this.feedKey = feedKey;
    }

    private static boolean matches(String expected, String supplied) {
        return !expected.isBlank() && supplied != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8));
    }
    public boolean operator(String token) { return (local && key.isEmpty()) || matches(key,token); }
    public boolean ingest(String token) { return matches(feedKey,token); }
    public boolean hasFeedKey() { return !feedKey.isBlank(); }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                              FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("X-Frame-Options","DENY");
        response.setHeader("Referrer-Policy","no-referrer");
        response.setHeader("Content-Security-Policy",
                "default-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'; style-src 'self' 'unsafe-inline'");
        String path = request.getRequestURI();
        String token = request.getHeader("X-API-Key");
        if (local && key.isEmpty() && !Set.of("localhost","127.0.0.1","::1","[::1]").contains(request.getServerName())) {
            response.sendError(403); return;
        }
        if (!(path.equals("/") || path.equals("/index.html") || path.startsWith("/assets/")
                || path.equals("/stream") || path.equals("/actuator/health"))) {
            response.setHeader("Cache-Control","no-store");
            if (!operator(token) && !(path.equals("/api/fixes") && "POST".equals(request.getMethod()) && ingest(token))) {
                response.setStatus(401); return;
            }
            if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod()) && token == null) {
                response.setStatus(403); return;
            }
        }
        chain.doFilter(request,response);
    }
}
