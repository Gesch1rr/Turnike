package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ScriptedPsp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class PaymentWebhookHttpIT extends PaymentIntegrationTest {

    private static final String SECRET = "test-psp-webhook-secret-key-32-bytes-long!!";

    @Test
    void PAY_12a_bozuk_imza_cesitleri() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        Instant now = clock.instant();
        String body = "{\"eventId\":\"evt-bad-1\",\"type\":\"payment.captured\",\"merchantReference\":\""
                + attempt.id() + "\",\"paymentId\":\"psp_" + attempt.id() + "\",\"amountMinor\":"
                + attempt.amountMinor() + ",\"occurredAt\":\"" + now + "\"}";
        String validSig = ScriptedPsp.signWebhook(body, now.getEpochSecond(), SECRET);
        int v1Pos = validSig.indexOf("v1=") + 3;
        char flipped = validSig.charAt(v1Pos) == 'a' ? 'b' : 'a';
        String badV1 = validSig.substring(0, v1Pos) + flipped + validSig.substring(v1Pos + 1);

        var r1 = api.anonymous().withHeader("Psp-Signature", badV1).postRaw("/psp/webhooks", body);
        assertThat(r1.summary()).isEqualTo("401 BAD_SIGNATURE");

        String tamperedBody = body.replace(String.valueOf(attempt.amountMinor()), "100");
        var r2 = api.anonymous().withHeader("Psp-Signature", validSig).postRaw("/psp/webhooks", tamperedBody);
        assertThat(r2.summary()).isEqualTo("401 BAD_SIGNATURE");

        String wrongTimestamp = "t=" + (now.getEpochSecond() - 5) + validSig.substring(validSig.indexOf(",v1="));
        var r3 = api.anonymous().withHeader("Psp-Signature", wrongTimestamp).postRaw("/psp/webhooks", body);
        assertThat(r3.summary()).isEqualTo("401 BAD_SIGNATURE");

        Instant expiredTs = now.minusSeconds(301);
        String expiredSig = ScriptedPsp.signWebhook(body, expiredTs.getEpochSecond(), SECRET);
        var r4 = api.anonymous().withHeader("Psp-Signature", expiredSig).postRaw("/psp/webhooks", body);
        assertThat(r4.summary()).isEqualTo("401 BAD_SIGNATURE");

        var r5 = api.anonymous().postRaw("/psp/webhooks", body);
        assertThat(r5.summary()).isEqualTo("401 BAD_SIGNATURE");

        var r6 = api.anonymous().withHeader("Psp-Signature", "abc").postRaw("/psp/webhooks", body);
        assertThat(r6.summary()).isEqualTo("401 BAD_SIGNATURE");

        assertThat(webhookCount()).isZero();
        assertThat(attemptStatus(attempt.id())).isEqualTo("INITIATED");
    }

    @Test
    void PAY_12b_imza_ham_govdeden_hesaplanir() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        Instant now = clock.instant();
        String rawBody = "{\n  \"amountMinor\" : " + attempt.amountMinor() + ",\n"
                + "  \"merchantReference\" : \"" + attempt.id() + "\",\n"
                + "  \"type\" : \"payment.captured\",\n"
                + "  \"eventId\" : \"evt-raw-1\",\n"
                + "  \"paymentId\" : \"psp_" + attempt.id() + "\",\n"
                + "  \"occurredAt\" : \"" + now + "\"\n}";

        var resp = psp.sendRawWebhook(rawBody, now.minusSeconds(300));
        assertThat(resp.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-raw-1")).isEqualTo("APPLIED");
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
    }

    @Test
    void PAY_13_bilinmeyen_referans() {
        Instant now = clock.instant();
        String eventId1 = "evt-unk-1";
        String eventId2 = "evt-unk-2";

        var r1 = psp.webhook(eventId1, "payment.captured", UUID.randomUUID().toString(), "psp_unk_1", 10_000L, Map.of(), now);
        var r2 = psp.webhook(eventId2, "payment.captured", "abc", "psp_unk_2", 10_000L, Map.of(), now);
        var r3 = psp.webhook(eventId1, "payment.captured", UUID.randomUUID().toString(), "psp_unk_1", 10_000L, Map.of(), now);

        assertThat(r1.status()).isEqualTo(200);
        assertThat(r2.status()).isEqualTo(200);
        assertThat(r3.status()).isEqualTo(200);
        assertThat(webhookCount()).isEqualTo(2);
        assertThat(webhookOutcome(eventId1)).isEqualTo("UNKNOWN_REFERENCE");
        assertThat(webhookOutcome(eventId2)).isEqualTo("UNKNOWN_REFERENCE");
        assertThat(totalAttemptCount()).isZero();
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_32_webhook_tekrari_yeni_zaman_damgasiyla_kabul_edilir() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        Instant t0 = clock.instant();
        String rawBody = "{\"eventId\":\"evt-retry-32\",\"type\":\"payment.captured\",\"merchantReference\":\""
                + attempt.id() + "\",\"paymentId\":\"psp_" + attempt.id() + "\",\"amountMinor\":"
                + attempt.amountMinor() + ",\"occurredAt\":\"" + t0 + "\"}";

        Instant sixthAttemptTime = t0.plus(Duration.ofSeconds(756));
        String firstSig = ScriptedPsp.signWebhook(rawBody, t0.getEpochSecond(), SECRET);
        String sixthSig = ScriptedPsp.signWebhook(rawBody, sixthAttemptTime.getEpochSecond(), SECRET);

        clock.set(sixthAttemptTime);
        var staleResp = api.anonymous().withHeader("Psp-Signature", firstSig).postRaw("/psp/webhooks", rawBody);
        assertThat(staleResp.summary()).isEqualTo("401 BAD_SIGNATURE");

        var freshResp = api.anonymous().withHeader("Psp-Signature", sixthSig).postRaw("/psp/webhooks", rawBody);
        assertThat(freshResp.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-retry-32")).isEqualTo("APPLIED");
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
    }

    @Test
    void GEN_09b_webhookta_bilinmeyen_alan() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        var resp = psp.webhook(
                "evt-extra-1",
                "payment.captured",
                attempt.id().toString(),
                "psp_" + attempt.id(),
                attempt.amountMinor(),
                Map.of("riskScore", 12, "installments", Map.of("count", 1)),
                clock.instant());

        assertThat(resp.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-extra-1")).isEqualTo("APPLIED");
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
    }
}
