package com.bilet.identity.internal;

import com.bilet.common.api.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final AuthService authService;
    private final RateLimiter rateLimiter;
    private final AuthRateLimitProperties rateLimits;

    AuthController(
            AuthService authService,
            RateLimiter rateLimiter,
            AuthRateLimitProperties rateLimits
    ) {
        this.authService = authService;
        this.rateLimiter = rateLimiter;
        this.rateLimits = rateLimits;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    RegisterResponse register(@RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
        String ip = clientIp(httpRequest);
        rateLimiter.check("auth:ip:" + ip, rateLimits.authIp().limit(), rateLimits.authIp().window());
        UUID userId = authService.register(request.email(), request.password());
        return new RegisterResponse(userId);
    }

    @PostMapping("/login")
    LoginResponse login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String ip = clientIp(httpRequest);
        rateLimiter.check("auth:ip:" + ip, rateLimits.authIp().limit(), rateLimits.authIp().window());
        String normalizedEmail = EmailNormalizer.normalize(request.email());
        if (!normalizedEmail.isEmpty()) {
            String accountKey = "auth:login:" + ip + ":" + EmailNormalizer.sha256Hex(normalizedEmail);
            rateLimiter.check(accountKey, rateLimits.loginAccount().limit(), rateLimits.loginAccount().window());
        }
        JwtTokenIssuer.IssuedToken token = authService.login(request.email(), request.password());
        return new LoginResponse(token.accessToken(), token.expiresAt());
    }

    private static String clientIp(HttpServletRequest request) {
        String addr = request.getRemoteAddr();
        return (addr == null || addr.isBlank()) ? "unknown" : addr;
    }

    record RegisterRequest(String email, String password) {}

    record RegisterResponse(UUID userId) {}

    record LoginRequest(String email, String password) {}

    record LoginResponse(String accessToken, Instant expiresAt) {}
}
