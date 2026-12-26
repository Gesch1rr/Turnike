package com.bilet.e2e;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

final class PspLedger {

    private final String url;

    PspLedger(String url) {
        this.url = url;
    }

    Cash balance() {
        JsonNode balance = JsonHttp.get(url + "/psp/v1/test/balance");
        return new Cash(balance.get("capturedMinor").asLong(), balance.get("refundedMinor").asLong());
    }

    String paymentStatus(UUID attemptId) {
        return JsonHttp.get(url + "/psp/v1/payments/by-reference/" + attemptId).get("status").asString();
    }

    record Cash(long captured, long refunded) {

        Cash since(Cash earlier) {
            return new Cash(captured - earlier.captured, refunded - earlier.refunded);
        }

        long net() {
            return captured - refunded;
        }
    }
}
