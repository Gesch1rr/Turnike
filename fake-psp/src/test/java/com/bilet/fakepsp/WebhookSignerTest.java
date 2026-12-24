package com.bilet.fakepsp;

import java.util.Locale;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignerTest {

    @Test
    void signHeader_matches_independent_hmac_sha256_even_under_turkish_locale() {
        Locale previous = Locale.getDefault();
        Locale.setDefault(Locale.of("tr", "TR"));
        try {
            String secret = "secret-key-1234567890";
            String body = "{\"eventId\":\"evt_1\",\"type\":\"payment.captured\"}";
            long timestamp = 1_800_000_000L;

            String header = WebhookSigner.signHeader(timestamp, body, secret);

            assertThat(header).startsWith("t=1800000000,v1=");
            assertThat(WebhookReceiver.verifyHmac(secret, body, header)).isTrue();
            assertThat(WebhookReceiver.parseV1(header))
                    .isEqualTo(WebhookReceiver.expectedHmac(secret, timestamp, body));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void createPaymentRequest_toString_does_not_expose_card_token() {
        String secretToken = "tok_secret_value_1234";
        CreatePaymentRequest req = new CreatePaymentRequest("ref-1", 10_000, "TRY", secretToken);

        assertThat(req.toString()).doesNotContain(secretToken);
    }

    @Test
    void cardToken_rejects_unknown_value_with_400() {
        assertThatThrownBy(() -> CardToken.fromValue("tok_unknown"))
                .isInstanceOf(PspException.class)
                .hasMessage("Unknown card token");
    }
}
