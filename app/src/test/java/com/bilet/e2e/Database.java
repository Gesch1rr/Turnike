package com.bilet.e2e;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

final class Database {

    private final JdbcClient jdbc;

    Database(PostgreSQLContainer postgres) {
        this.jdbc = JdbcClient.create(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    JdbcClient jdbc() {
        return jdbc;
    }

    long number(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    String text(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(String.class).single();
    }

    List<String> texts(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(String.class).list();
    }

    String orderStatus(UUID orderId) {
        return text("SELECT status FROM orders WHERE id = ?", orderId);
    }

    String closeReason(UUID orderId) {
        return text("SELECT close_reason FROM orders WHERE id = ?", orderId);
    }

    String holdStatus(UUID holdId) {
        return text("SELECT status FROM seat_hold WHERE id = ?", holdId);
    }

    List<String> attemptStatuses(UUID orderId) {
        return texts("SELECT status FROM payment_attempt WHERE order_id = ? ORDER BY created_at", orderId);
    }

    List<UUID> attemptIds(UUID orderId) {
        return jdbc.sql("SELECT id FROM payment_attempt WHERE order_id = ? ORDER BY created_at")
                .param(orderId).query(UUID.class).list();
    }

    List<String> refunds(UUID orderId) {
        return texts("SELECT reason || ' ' || status FROM refund WHERE order_id = ? ORDER BY created_at", orderId);
    }

    List<String> webhookTypes(UUID attemptId) {
        return texts("SELECT type FROM psp_webhook WHERE merchant_reference = ? ORDER BY received_at",
                attemptId.toString());
    }

    long seatCount(SeatedEvent event, String status) {
        return number("SELECT count(*) FROM event_seat WHERE event_id = ? AND status = ?", event.id(), status);
    }
}
