package com.bilet.payment.internal;

import jakarta.validation.constraints.NotBlank;

record StartPaymentRequest(@NotBlank String cardToken) {

    @Override
    public String toString() {
        return "StartPaymentRequest[cardToken=REDACTED]";
    }
}
