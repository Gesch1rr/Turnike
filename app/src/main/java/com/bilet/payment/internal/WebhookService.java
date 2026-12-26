package com.bilet.payment.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
class WebhookService {

    private final WebhookSignatureVerifier signatureVerifier;
    private final JsonMapper jsonMapper;
    private final PaymentResultApplier resultApplier;
    private final Clock clock;

    WebhookService(
            WebhookSignatureVerifier signatureVerifier,
            JsonMapper jsonMapper,
            PaymentResultApplier resultApplier,
            Clock clock) {
        this.signatureVerifier = signatureVerifier;
        this.jsonMapper = jsonMapper;
        this.resultApplier = resultApplier;
        this.clock = clock;
    }

    void handleWebhook(String signatureHeader, byte[] rawBody) {
        signatureVerifier.verify(signatureHeader, rawBody);
        String rawText = new String(rawBody, StandardCharsets.UTF_8);
        WebhookPayloadDto dto;
        try {
            dto = jsonMapper.readValue(rawText, WebhookPayloadDto.class);
        } catch (JacksonException ex) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    Map.of("errors", List.of(new InvalidField("body", "malformed webhook payload"))));
        }
        if (dto == null || dto.eventId() == null || dto.eventId().isBlank()
                || dto.type() == null || dto.type().isBlank()
                || dto.merchantReference() == null || dto.merchantReference().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    Map.of("errors", List.of(new InvalidField("body", "missing required webhook fields"))));
        }

        UUID attemptId = tryParseUuid(dto.merchantReference());
        PaymentAttemptStatus incomingStatus = mapWebhookType(dto.type());
        Instant now = clock.instant();
        WebhookRecord record = new WebhookRecord(dto.eventId(), dto.type(), dto.merchantReference(), rawText);
        PspPaymentResult result = new PspPaymentResult(
                attemptId, incomingStatus, dto.amountMinor(), dto.paymentId(), dto.declineCode());

        resultApplier.applyWebhook(record, result, now);
    }

    private static UUID tryParseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static PaymentAttemptStatus mapWebhookType(String type) {
        return switch (type) {
            case "payment.pending" -> PaymentAttemptStatus.PENDING;
            case "payment.captured" -> PaymentAttemptStatus.CAPTURED;
            case "payment.declined" -> PaymentAttemptStatus.DECLINED;
            case "payment.cancelled" -> PaymentAttemptStatus.CANCELLED;
            default -> null;
        };
    }
}
