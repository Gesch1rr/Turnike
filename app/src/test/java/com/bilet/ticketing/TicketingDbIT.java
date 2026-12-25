package com.bilet.ticketing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.RefundReason;
import com.bilet.support.IntegrationTest;
import com.bilet.ticketing.api.TicketLine;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("db")
class TicketingDbIT extends IntegrationTest {

    @Autowired
    private OrderPaymentApi orderPaymentApi;

    @Autowired
    private TicketingApi ticketingApi;

    @Autowired
    private TransactionTemplate txTemplate;

    @Test
    void TIC_01_onay_ayni_odeme_icin_iki_kez_cagrilir() {
        var attempt = testData.orderWithOpenAttempt();
        Instant now = clock.instant();
        jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                .param("amt", attempt.amountMinor())
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("id", attempt.id())
                .update();

        ConfirmResult first = txTemplate.execute(s -> {
            orderPaymentApi.lock(attempt.orderId());
            return orderPaymentApi.confirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), now);
        });
        ConfirmResult second = txTemplate.execute(s -> {
            orderPaymentApi.lock(attempt.orderId());
            return orderPaymentApi.confirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), now);
        });

        assertThat(first).isEqualTo(new ConfirmResult.Confirmed());
        assertThat(second).isEqualTo(new ConfirmResult.Rejected(RefundReason.DUPLICATE_PAYMENT));
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id")
                .param("id", attempt.orderId()).query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'order.paid' AND aggregate_id = :id")
                .param("id", attempt.orderId()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void TIC_06b_okutulmus_biletli_siparis_iptal_edilmez() {
        var paid = testData.paidOrder();
        Instant t0 = clock.instant();
        String firstCode = paid.ticketCodes().getFirst();
        jdbc.sql("UPDATE ticket SET status = 'USED', used_at = :now WHERE code = :code")
                .param("now", OffsetDateTime.ofInstant(t0, ZoneOffset.UTC))
                .param("code", firstCode)
                .update();
        int outboxBefore = jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single();

        clock.set(t0.plusSeconds(60));
        var resp = api.asUser(paid.userId())
                .post("/orders/" + paid.orderId() + "/cancel", Map.of("expectedStatus", "PAID"));

        assertThat(resp.summary()).isEqualTo("409 TICKET_ALREADY_USED");
        assertThat(Instant.parse(resp.json().get("usedAt").asString())).isEqualTo(t0);
        assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id").param("id", paid.orderId()).query(String.class).single())
                .isEqualTo("PAID");
        assertThat(jdbc.sql("SELECT count(*) FROM event_seat WHERE hold_id = :hid AND status = 'SOLD'")
                .param("hid", paid.holdId()).query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id AND status = 'VALID'")
                .param("id", paid.orderId()).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isEqualTo(outboxBefore);
    }

    @Test
    void ticketingApi_mandatory_kontrolu() {
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        List<TicketLine> lines = List.of();

        assertThatThrownBy(() -> ticketingApi.issue(orderId, eventId, lines, now))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> ticketingApi.voidForUser(orderId, now))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> ticketingApi.voidForEvent(orderId, now))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
