package com.bilet.notification;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.ticketing.api.TicketLine;
import com.bilet.ticketing.api.TicketStatus;
import com.bilet.ticketing.api.TicketView;
import com.bilet.ticketing.api.TicketingApi;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@TestConfiguration(proxyBeanMethods = false)
public class NotificationNeighborStubs {

    @Bean
    @Primary
    OrderQueryApi testOrderQueryApi(JdbcClient jdbc) {
        return orderId -> jdbc.sql(
                        "SELECT id, user_id, event_id, status, total_minor, payment_deadline, paid_attempt_id "
                                + "FROM orders WHERE id = :id")
                .param("id", orderId)
                .query((rs, rn) -> new OrderView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("event_id", UUID.class),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getLong("total_minor"),
                        rs.getTimestamp("payment_deadline").toInstant(),
                        rs.getObject("paid_attempt_id", UUID.class)))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    @Bean
    @Primary
    TicketingApi testTicketingApi(JdbcClient jdbc) {
        return new TicketingApi() {
            @Override
            public void issue(UUID orderId, UUID eventId, List<TicketLine> lines, Instant now) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void voidForUser(UUID orderId, Instant now) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void voidForEvent(UUID orderId, Instant now) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<TicketView> findByOrder(UUID orderId) {
                return jdbc.sql(
                                "SELECT code, seat_label, status, used_at FROM ticket "
                                        + "WHERE order_id = :id ORDER BY order_item_id")
                        .param("id", orderId)
                        .query((rs, rn) -> {
                            Timestamp usedAt = rs.getTimestamp("used_at");
                            return new TicketView(
                                    rs.getString("code"),
                                    rs.getString("seat_label"),
                                    TicketStatus.valueOf(rs.getString("status")),
                                    usedAt != null ? usedAt.toInstant() : null);
                        })
                        .list();
            }
        };
    }

    @RestController
    static class TestDbProbeController {
        private final JdbcClient jdbc;

        TestDbProbeController(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @GetMapping("/test/db")
        Map<String, Integer> db() {
            Integer one = jdbc.sql("SELECT 1").query(Integer.class).single();
            return Map.of("ok", one);
        }
    }
}
