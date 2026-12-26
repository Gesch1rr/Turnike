package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderClosed;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentFlowDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_04a_cevap_zaman_asimina_ugrar_webhook_tamamlar() {
        var order = testData.pendingOrder();
        psp.captureWithoutReply();

        long start = System.nanoTime();
        var first = postPayment(order.userId(), order.id(), "timeout-key-01", "tok_timeout_ok");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(elapsedMs).isBetween(2_800L, 5_500L);
        assertThat(first.status()).isEqualTo(202);
        assertThat(first.json().get("status").asString()).isEqualTo("INITIATED");
        assertThat(first.json().get("orderStatus").asString()).isEqualTo("PENDING_PAYMENT");
        UUID attemptId = UUID.fromString(first.json().get("attemptId").asString());

        var hook = psp.webhook("payment.captured", attemptId.toString(), "psp_" + attemptId, order.totalMinor());
        assertThat(hook.status()).isEqualTo(200);
        assertThat(attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        assertThat(validTicketCount(order.id())).isEqualTo(2);

        var repeat = postPayment(order.userId(), order.id(), "timeout-key-01", "tok_timeout_ok");
        assertThat(repeat.status()).isEqualTo(201);
        assertThat(repeat.json().get("attemptId").asString()).isEqualTo(attemptId.toString());
        assertThat(repeat.json().get("status").asString()).isEqualTo("CAPTURED");
        assertThat(psp.capturedMinor()).isEqualTo(order.totalMinor());
    }

    @Test
    void PAY_04a_zaman_asimi_sirasinda_webhook_gelirse_guncel_durum_doner() {
        var order = testData.pendingOrder();
        psp.captureWithoutReply();
        psp.onPaymentRequest(ref -> {
            var hr = psp.webhook("evt-during-timeout-" + ref, "payment.captured", ref, "psp_" + ref,
                    order.totalMinor(), Map.of(), clock.instant());
            assertThat(hr.status()).isEqualTo(200);
        });

        var resp = postPayment(order.userId(), order.id(), "timeout-hook-01", "tok_timeout_ok");
        assertThat(resp.status()).isEqualTo(201);
        assertThat(resp.json().get("status").asString()).isEqualTo("CAPTURED");
        assertThat(resp.json().get("orderStatus").asString()).isEqualTo("PAID");
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void PAY_04b_webhook_gelmez_mutabakat_tamamlar() {
        var order = testData.pendingOrder();
        Instant t0 = clock.instant();
        psp.captureWithoutReply();

        var first = postPayment(order.userId(), order.id(), "reconcile-key-01", "tok_timeout_ok");
        assertThat(first.status()).isEqualTo(202);
        UUID attemptId = UUID.fromString(first.json().get("attemptId").asString());

        psp.capture();
        jobs.run("PaymentReconcileJob", t0.plusSeconds(10).minusMillis(1));
        assertThat(psp.calls("status", attemptId.toString())).isZero();

        jobs.run("PaymentReconcileJob", t0.plusSeconds(10));
        assertThat(psp.calls("status", attemptId.toString())).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        assertThat(attemptStatus(attemptId)).isEqualTo("CAPTURED");
        int checkCount = jdbc.sql("SELECT check_count FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(Integer.class).single();
        assertThat(checkCount).isEqualTo(1);
    }

    @Test
    void PAY_05a_psp_istegi_hic_almamis() throws Exception {
        var order = testData.pendingOrder();
        Instant t0 = clock.instant();
        psp.hang();

        var first = postPayment(order.userId(), order.id(), "lost-key-0001", "tok_timeout_lost");
        assertThat(first.status()).isEqualTo(202);
        UUID attemptId = UUID.fromString(first.json().get("attemptId").asString());

        psp.capture();
        jobs.run("PaymentReconcileJob", t0.plusSeconds(10));
        assertThat(attemptStatus(attemptId)).isEqualTo("INITIATED");
        Instant nextCheck = jdbc.sql("SELECT next_check_at FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(Timestamp.class).single().toInstant();
        assertThat(nextCheck).isEqualTo(t0.plusSeconds(40));

        jobs.run("PaymentReconcileJob", t0.plusSeconds(40));
        assertThat(attemptStatus(attemptId)).isEqualTo("CANCELLED");

        HttpClient http = HttpClient.newHttpClient();
        String lateBody = "{\"merchantReference\":\"" + attemptId + "\",\"amountMinor\":"
                + order.totalMinor() + ",\"currency\":\"TRY\",\"cardToken\":\"tok_ok\"}";
        HttpResponse<String> lateResp = http.send(
                HttpRequest.newBuilder(URI.create(psp.baseUrl() + "/psp/v1/payments"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(lateBody, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(lateResp.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(lateResp.body()).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(psp.capturedMinor()).isZero();

        var second = postPayment(order.userId(), order.id(), "lost-key-0002", "tok_ok");
        assertThat(second.status()).isEqualTo(201);
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void PAY_06a_deneme_yazildi_psp_cagrilmadi() {
        var attempt = testData.orderWithOpenAttempt();
        Instant t0 = clock.instant();

        jobs.run("PaymentReconcileJob", t0.plusSeconds(10));
        assertThat(attemptStatus(attempt.id())).isEqualTo("INITIATED");

        jobs.run("PaymentReconcileJob", t0.plusSeconds(40));
        assertThat(attemptStatus(attempt.id())).isEqualTo("CANCELLED");
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PENDING_PAYMENT");
        assertThat(psp.calls("payments")).isZero();
    }

    @Test
    void PAY_07a_psp_cevabi_alindi_sonuc_yazilamadi() {
        var order = testData.pendingOrder();
        Instant t0 = clock.instant();
        psp.capture();
        faults.once("orders", "BEFORE UPDATE", "NEW.status = 'PAID'");

        var resp = postPayment(order.userId(), order.id(), "crash-key-001", "tok_ok");
        assertThat(resp.status()).isGreaterThanOrEqualTo(500);

        UUID attemptId = jdbc.sql("SELECT id FROM payment_attempt WHERE order_id = :id")
                .param("id", order.id()).query(UUID.class).single();
        assertThat(attemptStatus(attemptId)).isEqualTo("INITIATED");
        assertThat(orderStatus(order.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(ticketCount(order.id())).isZero();

        jobs.run("PaymentReconcileJob", t0.plusSeconds(10));
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        assertThat(validTicketCount(order.id())).isEqualTo(2);
        assertThat(psp.capturedMinor()).isEqualTo(order.totalMinor());
    }

    @Test
    void PAY_08_webhook_http_cevabindan_once_gelir() {
        var order = testData.pendingOrder();
        psp.capture();
        String[] hookEventId = new String[1];
        psp.onPaymentRequest(ref -> {
            hookEventId[0] = "evt-early-" + ref;
            var hr = psp.webhook(hookEventId[0], "payment.captured", ref, "psp_" + ref,
                    order.totalMinor(), Map.of(), clock.instant());
            assertThat(hr.status()).isEqualTo(200);
        });

        var resp = postPayment(order.userId(), order.id(), "early-hook-01", "tok_ok");
        assertThat(resp.status()).isEqualTo(201);
        assertThat(resp.json().get("status").asString()).isEqualTo("CAPTURED");
        assertThat(resp.json().get("orderStatus").asString()).isEqualTo("PAID");
        assertThat(webhookOutcome(hookEventId[0])).isEqualTo("APPLIED");
        assertThat(validTicketCount(order.id())).isEqualTo(2);
        int paidEvents = jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'order.paid' AND aggregate_id = :id")
                .param("id", order.id()).query(Integer.class).single();
        assertThat(paidEvents).isEqualTo(1);
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_08b_ret_webhooku_once_gelse_de_ret_nedeni_kaybolmaz() {
        var order = testData.pendingOrder();
        psp.decline("insufficient_funds");
        psp.onPaymentRequest(ref -> assertThat(psp.webhook("evt-early-" + ref, "payment.declined", ref, "psp_" + ref,
                order.totalMinor(), Map.of(), clock.instant()).status()).isEqualTo(200));

        var declined = postPayment(order.userId(), order.id(), "early-decline-01", "tok_declined");

        assertThat(declined.status()).isEqualTo(201);
        assertThat(declined.json().get("status").asString()).isEqualTo("DECLINED");
        assertThat(declined.json().get("declineCode").asString()).isEqualTo("insufficient_funds");
        assertThat(jdbc.sql("SELECT decline_code FROM payment_attempt WHERE order_id = :id")
                .param("id", order.id()).query(String.class).single()).isEqualTo("insufficient_funds");
    }

    @Test
    void payment_order_closed_tuketicisi_acik_denemeyi_iptal_eder() {
        var attempt = testData.orderWithOpenAttempt();
        Instant t0 = clock.instant();
        psp.seedPending(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', close_reason = 'USER_CANCELLED', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", attempt.orderId()).update();
        jdbc.sql("UPDATE seat_hold SET status = 'RELEASED', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", attempt.order().holdId()).update();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL "
                        + "WHERE hold_id = :id")
                .param("id", attempt.order().holdId()).update();

        messages.deliver("order.closed", UUID.randomUUID(), "order.closed",
                new OrderClosed(attempt.orderId(), CloseReason.USER_CANCELLED));
        messages.awaitIdle(List.of(QueueNames.PAYMENT_ORDER_CLOSED));

        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CANCELLED");
        assertThat(refundCount()).isZero();
    }
}
