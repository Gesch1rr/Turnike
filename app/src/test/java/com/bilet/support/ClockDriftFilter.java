package com.bilet.support;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.web.filter.OncePerRequestFilter;

public final class ClockDriftFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Test-Drift";

    private final MutableClock clock;

    public ClockDriftFilter(MutableClock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String raw = request.getHeader(HEADER);
        if (raw == null || raw.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        Duration drift = parseDuration(raw.trim());
        try {
            clock.withDrift(drift, () -> {
                filterChain.doFilter(request, response);
                return null;
            });
        } catch (ServletException | IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
        }
    }

    static Duration parseDuration(String value) {
        if (value.startsWith("P") || value.startsWith("-P") || value.startsWith("+P")) {
            return Duration.parse(value);
        }
        return Duration.ofMillis(Long.parseLong(value));
    }
}
