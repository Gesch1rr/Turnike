package com.bilet.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.junit.jupiter.SpringExtension;

public final class InvariantsCheck implements AfterTestExecutionCallback {

    private static final String SQL = loadSql();

    public record Violation(String rule, String record, String detail) {}

    @Override
    public void afterTestExecution(ExtensionContext context) {
        if (context.getExecutionException().isPresent()) {
            return;
        }
        ApplicationContext app = SpringExtension.getApplicationContext(context);
        JdbcClient jdbc = app.getBean(JdbcClient.class);
        Clock clock = app.getBean(Clock.class);
        assertClean(jdbc, clock.instant());
    }

    public static List<Violation> check(JdbcClient jdbc, Instant now) {
        return jdbc.sql(SQL)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((rs, rowNum) -> new Violation(
                        rs.getString("kural"),
                        rs.getString("kayit"),
                        rs.getString("detay")))
                .list();
    }

    public static void assertClean(JdbcClient jdbc, Instant now) {
        List<Violation> violations = check(jdbc, now);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .map(v -> v.rule() + " | " + v.record() + " | " + v.detail())
                    .collect(Collectors.joining(System.lineSeparator()));
            throw new AssertionError("InvariantsCheck violations:" + System.lineSeparator() + detail);
        }
    }

    private static String loadSql() {
        try {
            return new ClassPathResource("invariants.sql").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
