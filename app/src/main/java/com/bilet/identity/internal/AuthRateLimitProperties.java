package com.bilet.identity.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rate-limit")
record AuthRateLimitProperties(Limit loginAccount, Limit authIp) {

    AuthRateLimitProperties {
        loginAccount = loginAccount == null ? new Limit(5, Duration.ofMinutes(1)) : loginAccount;
        authIp = authIp == null ? new Limit(20, Duration.ofMinutes(1)) : authIp;
    }

    record Limit(int limit, Duration window) {}
}
