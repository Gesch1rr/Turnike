package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class PaymentHttpIT extends PaymentIntegrationTest {

    @Test
    void PAY_01b_odenmis_siparise_yeni_anahtarla_odeme() {
        var paid = testData.paidOrder();

        var resp = postPayment(paid.userId(), paid.orderId(), "yeni-anahtar-01", "tok_ok");
        assertThat(resp.summary()).isEqualTo("409 ORDER_ALREADY_PAID");
        assertThat(psp.calls("payments")).isZero();

        var list = api.asUser(paid.userId()).get("/orders/" + paid.orderId() + "/payments");
        assertThat(list.status()).isEqualTo(200);
        var attempts = list.json().get("attempts");
        assertThat(attempts.size()).isEqualTo(1);
        assertThat(attempts.get(0).get("attemptId").asString()).isEqualTo(paid.attemptId().toString());
        assertThat(attempts.get(0).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(attempts.get(0).get("createdAt").asString()).isNotBlank();
    }

    @Test
    void PAY_03a_ayni_anahtar_farkli_kartla() {
        var order = testData.pendingOrder();
        psp.decline();

        var first = postPayment(order.userId(), order.id(), "anahtar-0001", "tok_declined");
        assertThat(first.status()).isEqualTo(201);
        assertThat(first.json().get("status").asString()).isEqualTo("DECLINED");

        psp.capture();
        var second = postPayment(order.userId(), order.id(), "anahtar-0001", "tok_ok");
        assertThat(second.summary()).isEqualTo("422 IDEMPOTENCY_KEY_REUSED");
        assertThat(attemptStatus(UUID.fromString(first.json().get("attemptId").asString()))).isEqualTo("DECLINED");
        assertThat(psp.calls("payments")).isEqualTo(1);
    }

    @Test
    void PAY_03b_eksik_ve_gecersiz_anahtar() {
        var order = testData.pendingOrder();

        var missing = postPayment(order.userId(), order.id(), null, "tok_ok");
        assertThat(missing.summary()).isEqualTo("400 IDEMPOTENCY_KEY_REQUIRED");

        var tooShort = postPayment(order.userId(), order.id(), "1234567", "tok_ok");
        assertThat(tooShort.summary()).isEqualTo("400 VALIDATION_FAILED");

        var tooLong = postPayment(order.userId(), order.id(), "a".repeat(65), "tok_ok");
        assertThat(tooLong.summary()).isEqualTo("400 VALIDATION_FAILED");

        var valid = postPayment(order.userId(), order.id(), "12345678", "tok_ok");
        assertThat(valid.status()).isEqualTo(201);
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void PAY_14a_kart_reddedilir_ikinci_kart_gecer() {
        var order = testData.pendingOrder();
        psp.decline("insufficient_funds");

        var declined = postPayment(order.userId(), order.id(), "key-declined-01", "tok_declined");
        assertThat(declined.status()).isEqualTo(201);
        assertThat(declined.json().get("status").asString()).isEqualTo("DECLINED");
        assertThat(declined.json().get("declineCode").asString()).isEqualTo("insufficient_funds");
        assertThat(declined.json().get("orderStatus").asString()).isEqualTo("PENDING_PAYMENT");
        int held = jdbc.sql("SELECT count(*) FROM event_seat WHERE hold_id = :h AND status = 'HELD'")
                .param("h", order.holdId()).query(Integer.class).single();
        assertThat(held).isEqualTo(2);

        psp.capture();
        var captured = postPayment(order.userId(), order.id(), "key-captured-02", "tok_ok");
        assertThat(captured.status()).isEqualTo(201);
        assertThat(captured.json().get("status").asString()).isEqualTo("CAPTURED");
        assertThat(captured.json().get("orderStatus").asString()).isEqualTo("PAID");
        assertThat(attemptCount(order.id())).isEqualTo(2);
    }

    @Test
    void PAY_14b_altinci_deneme() {
        var order = testData.pendingOrder();
        psp.decline();
        for (int i = 1; i <= 5; i++) {
            var r = postPayment(order.userId(), order.id(), "declined-key-0" + i, "tok_declined");
            assertThat(r.status()).isEqualTo(201);
        }

        psp.capture();
        var sixth = postPayment(order.userId(), order.id(), "declined-key-06", "tok_ok");
        assertThat(sixth.summary()).isEqualTo("409 TOO_MANY_PAYMENT_ATTEMPTS");
        assertThat(attemptCount(order.id())).isEqualTo(5);
        assertThat(psp.calls("payments")).isEqualTo(5);
        assertThat(orderStatus(order.id())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void PAY_21_sure_bitince_yeni_odeme() {
        var event = testData.standardEvent();
        var order1 = testData.pendingOrder(testData.activeHold(event, testData.u1(), List.of(event.seatId(1))));
        var order2 = testData.pendingOrder(testData.activeHold(event, testData.u2(), List.of(event.seatId(2))));
        Instant deadline = order1.paymentDeadline();

        clock.set(deadline.minusMillis(1));
        var r1 = postPayment(order1.userId(), order1.id(), "deadline-ok-01", "tok_ok");
        assertThat(r1.status()).isEqualTo(201);

        clock.set(deadline);
        var r2 = postPayment(order2.userId(), order2.id(), "deadline-exp-01", "tok_ok");
        assertThat(r2.summary()).isEqualTo("409 ORDER_EXPIRED");
        assertThat(attemptCount(order2.id())).isZero();

        jobs.run("PaymentDeadlineJob", deadline);
        assertThat(orderStatus(order2.id())).isEqualTo("EXPIRED");

        var r3 = postPayment(order2.userId(), order2.id(), "deadline-exp-02", "tok_ok");
        assertThat(r3.summary()).isEqualTo("409 ORDER_CLOSED");
        assertThat(attemptCount(order2.id())).isZero();
    }

    @Test
    void GEN_10_baskasinin_siparis_odemesi() {
        var order = testData.pendingOrder();
        var u2 = testData.u2();
        UUID randomId = UUID.randomUUID();

        var postOther = postPayment(u2.id(), order.id(), "u2-attempt-001", "tok_ok");
        var postMissing = postPayment(u2.id(), randomId, "u2-attempt-002", "tok_ok");
        assertSameNotFound(postOther, postMissing);

        var getOther = api.asUser(u2.id()).get("/orders/" + order.id() + "/payments");
        var getMissing = api.asUser(u2.id()).get("/orders/" + randomId + "/payments");
        assertSameNotFound(getOther, getMissing);

        assertThat(orderStatus(order.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(attemptCount(order.id())).isZero();
    }

    private static void assertSameNotFound(ApiClient.ApiResponse actual, ApiClient.ApiResponse reference) {
        assertThat(actual.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(reference.summary()).isEqualTo("404 NOT_FOUND");
        var a = actual.json().deepCopy();
        var b = reference.json().deepCopy();
        ((tools.jackson.databind.node.ObjectNode) a).remove("instance");
        ((tools.jackson.databind.node.ObjectNode) b).remove("instance");
        assertThat(a).isEqualTo(b);
    }
}
