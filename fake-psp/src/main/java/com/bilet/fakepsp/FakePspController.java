package com.bilet.fakepsp;

import java.util.Map;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/psp/v1")
class FakePspController {

    private final PaymentStore store;

    FakePspController(PaymentStore store) {
        this.store = store;
    }

    @PostMapping("/payments")
    PaymentResponse createPayment(@Valid @RequestBody CreatePaymentRequest request) {
        return store.createPayment(request);
    }

    @GetMapping("/payments/by-reference/{ref}")
    PaymentResponse getPayment(@PathVariable String ref) {
        return store.getPayment(ref);
    }

    @PostMapping("/payments/by-reference/{ref}/cancel")
    PaymentResponse cancelPayment(@PathVariable String ref) {
        return store.cancelPayment(ref);
    }

    @PostMapping("/refunds")
    RefundResponse createRefund(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody RefundRequest request) {
        return store.createRefund(idempotencyKey, request);
    }

    @GetMapping("/test/balance")
    BalanceResponse balance() {
        return store.balance();
    }

    @ExceptionHandler(PspException.class)
    ResponseEntity<Map<String, String>> handlePspException(PspException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, String>> handleBadRequest() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "Invalid request"));
    }
}
