package com.bilet.payment.internal;

import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/refunds")
class AdminRefundController {

    private final AdminRefundService adminRefundService;

    AdminRefundController(AdminRefundService adminRefundService) {
        this.adminRefundService = adminRefundService;
    }

    @GetMapping
    AdminRefundListResponse list(@RequestParam(value = "status", required = false) RefundStatus status) {
        return adminRefundService.listRefunds(status);
    }

    @PostMapping("/{refundId}/retry")
    @ApiResponse(responseCode = "202", useReturnTypeSchema = true)
    ResponseEntity<RetryRefundResponse> retry(@PathVariable UUID refundId) {
        return ResponseEntity.accepted().body(adminRefundService.retryRefund(refundId));
    }
}
