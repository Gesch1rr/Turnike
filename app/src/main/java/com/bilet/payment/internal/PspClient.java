package com.bilet.payment.internal;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
class PspClient {

    record CreatePaymentPayload(
            String merchantReference,
            long amountMinor,
            String currency,
            String cardToken) {
        @Override
        public String toString() {
            return "CreatePaymentPayload[merchantReference=" + merchantReference
                    + ", amountMinor=" + amountMinor + ", currency=" + currency + "]";
        }
    }

    record CreateRefundPayload(String merchantReference, long amountMinor) {}

    record PspPaymentResponse(
            String paymentId,
            String merchantReference,
            PaymentAttemptStatus status,
            long amountMinor,
            String declineCode) {}

    record PspRefundResponse(String refundId, String status) {}

    static final class PspUnavailableException extends RuntimeException {
        PspUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final RestClient restClient;

    PspClient(PaymentProperties properties, RestClient.Builder builder) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.pspConnectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.pspReadTimeout());
        this.restClient = builder
                .baseUrl(properties.pspBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    PspPaymentResponse createPayment(UUID attemptId, long amountMinor, String cardToken) {
        CreatePaymentPayload payload = new CreatePaymentPayload(
                attemptId.toString(), amountMinor, "TRY", cardToken);
        try {
            PspPaymentResponse response = restClient.post()
                    .uri("/psp/v1/payments")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", attemptId.toString())
                    .body(payload)
                    .retrieve()
                    .body(PspPaymentResponse.class);
            if (response == null || response.status() == null) {
                throw new PspUnavailableException("PSP createPayment failed: empty_response", null);
            }
            return response;
        } catch (RestClientException ex) {
            throw new PspUnavailableException("PSP createPayment failed: " + describeFailure(ex), ex);
        }
    }

    Optional<PspPaymentResponse> getPaymentByReference(UUID attemptId) {
        try {
            PspPaymentResponse response = restClient.get()
                    .uri("/psp/v1/payments/by-reference/{ref}", attemptId.toString())
                    .retrieve()
                    .body(PspPaymentResponse.class);
            if (response == null || response.status() == null) {
                throw new PspUnavailableException("PSP getPaymentByReference failed: empty_response", null);
            }
            return Optional.of(response);
        } catch (HttpClientErrorException.NotFound ex) {
            return Optional.empty();
        } catch (RestClientException ex) {
            throw new PspUnavailableException("PSP getPaymentByReference failed: " + describeFailure(ex), ex);
        }
    }

    PspPaymentResponse cancelPayment(UUID attemptId) {
        try {
            PspPaymentResponse response = restClient.post()
                    .uri("/psp/v1/payments/by-reference/{ref}/cancel", attemptId.toString())
                    .retrieve()
                    .body(PspPaymentResponse.class);
            if (response == null || response.status() == null) {
                throw new PspUnavailableException("PSP cancelPayment failed: empty_response", null);
            }
            return response;
        } catch (RestClientException ex) {
            throw new PspUnavailableException("PSP cancelPayment failed: " + describeFailure(ex), ex);
        }
    }

    PspRefundResponse createRefund(UUID refundId, UUID attemptId, long amountMinor) {
        CreateRefundPayload payload = new CreateRefundPayload(attemptId.toString(), amountMinor);
        try {
            PspRefundResponse response = restClient.post()
                    .uri("/psp/v1/refunds")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", refundId.toString())
                    .body(payload)
                    .retrieve()
                    .body(PspRefundResponse.class);
            if (response == null || response.refundId() == null) {
                throw new PspUnavailableException("PSP createRefund failed: empty_response", null);
            }
            return response;
        } catch (RestClientException ex) {
            throw new PspUnavailableException("PSP createRefund failed: " + describeFailure(ex), ex);
        }
    }

    private static String describeFailure(RestClientException ex) {
        if (ex instanceof RestClientResponseException respEx) {
            return "HTTP " + respEx.getStatusCode().value();
        }
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur instanceof HttpTimeoutException || cur instanceof SocketTimeoutException) {
                return "timeout";
            }
            if (cur instanceof ConnectException) {
                return "connection_error";
            }
        }
        if (ex instanceof ResourceAccessException) {
            return "io_error";
        }
        return ex.getClass().getSimpleName();
    }
}
