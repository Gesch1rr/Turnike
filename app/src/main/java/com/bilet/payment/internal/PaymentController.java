package com.bilet.payment.internal;

import com.bilet.common.api.CurrentUser;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders/{orderId}/payments")
class PaymentController {

    private final PaymentService paymentService;

    PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "202", useReturnTypeSchema = true)
    ResponseEntity<StartPaymentResponse> startPayment(
            CurrentUser user,
            @PathVariable UUID orderId,
            @Parameter(required = true)
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody StartPaymentRequest request) {
        PaymentService.PaymentStartOutcome outcome =
                paymentService.startPayment(user.id(), orderId, idempotencyKey, request.cardToken());
        return ResponseEntity.status(outcome.httpStatus()).body(outcome.body());
    }

    @GetMapping
    PaymentListResponse listPayments(CurrentUser user, @PathVariable UUID orderId) {
        return paymentService.listPayments(user.id(), orderId);
    }
}
