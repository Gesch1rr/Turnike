package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.RaceRunner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class PaymentRaceIT extends PaymentIntegrationTest {

    @Test
    void PAY_01a_ayni_anahtarla_eszamanli_odeme() throws Exception {
        int tours = 40 * raceScale();
        var event = testData.standardEvent();
        var u1 = testData.u1();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderAndPaymentTables();
            }
            var order = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2))));
            psp.reset();
            psp.capture();
            Set<String> attemptIds = ConcurrentHashMap.newKeySet();

            int tour = t;
            Map<String, Integer> counts = RaceRunner.race(6, i -> {
                var r = postPayment(u1.id(), order.id(), "same-key-tour-" + tour, "tok_ok");
                if (r.status() == 201 || r.status() == 202) {
                    attemptIds.add(r.json().get("attemptId").asString());
                }
                return r.summary();
            });

            assertThat(counts.keySet()).as("tour=%d counts=%s", t, counts)
                    .allSatisfy(k -> assertThat(k).isIn("201", "202"));
            assertThat(counts.getOrDefault("201", 0)).isGreaterThanOrEqualTo(1);
            assertThat(attemptIds).hasSize(1);
            assertThat(attemptCount(order.id())).isEqualTo(1);
            assertThat(psp.calls("payments")).isEqualTo(1);
            assertThat(orderStatus(order.id())).isEqualTo("PAID");
            assertThat(refundCount()).isZero();

            var again = postPayment(u1.id(), order.id(), "same-key-tour-" + t, "tok_ok");
            assertThat(again.status()).isEqualTo(201);
            assertThat(again.json().get("attemptId").asString()).isIn(attemptIds);
            assertThat(again.json().get("status").asString()).isEqualTo("CAPTURED");
        }
    }

    @Test
    void PAY_02_acik_deneme_varken_ikinci_anahtar() throws Exception {
        int tours = 40 * raceScale();
        var event = testData.standardEvent();
        var u1 = testData.u1();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderAndPaymentTables();
            }
            var order = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1))));
            psp.reset();
            psp.pending();

            int tour = t;
            Map<String, Integer> counts = RaceRunner.race(4, i ->
                    postPayment(u1.id(), order.id(), "diff-key-" + tour + "-" + i, "tok_async_ok").summary());

            assertThat(counts).as("tour=%d counts=%s", t, counts)
                    .containsExactlyInAnyOrderEntriesOf(Map.of("202", 1, "409 PAYMENT_IN_PROGRESS", 3));
            assertThat(attemptCount(order.id())).isEqualTo(1);
            String st = jdbc.sql("SELECT status FROM payment_attempt WHERE order_id = :id")
                    .param("id", order.id()).query(String.class).single();
            assertThat(st).isEqualTo("PENDING");
            assertThat(psp.calls("payments")).isEqualTo(1);
        }
    }

    @Test
    void PAY_09_ayni_webhook_20_kez_ayni_anda() throws Exception {
        int tours = 40 * raceScale();
        var event = testData.standardEvent();
        var u1 = testData.u1();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderAndPaymentTables();
            }
            var order = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2))));
            var attempt = testData.orderWithOpenAttempt(order);
            psp.reset();
            psp.configureWebhook("http://127.0.0.1:" + port + "/api/v1/psp/webhooks",
                    "test-psp-webhook-secret-key-32-bytes-long!!", clock);
            psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
            String eventId = "evt-race-" + t;

            Map<String, Integer> counts = RaceRunner.race(20, i ->
                    psp.webhook(eventId, "payment.captured", attempt.id().toString(),
                            "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant()).summary());

            assertThat(counts).as("tour=%d counts=%s", t, counts).containsExactlyInAnyOrderEntriesOf(Map.of("200", 20));
            assertThat(webhookCount()).isEqualTo(1);
            assertThat(webhookOutcome(eventId)).isEqualTo("APPLIED");
            assertThat(orderStatus(order.id())).isEqualTo("PAID");
            assertThat(validTicketCount(order.id())).isEqualTo(2);
            assertThat(refundCount()).isZero();
        }
    }

}
