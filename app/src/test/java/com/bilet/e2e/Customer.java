package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bilet.common.api.Role;
import com.bilet.support.ApiClient.ApiResponse;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class Customer {

    private static final String PASSWORD = "e2e-customer-password";
    private static final Duration CONTENTION_LIMIT = Duration.ofSeconds(6);
    private static final Duration EXPIRED_SINCE = Duration.ofMinutes(2);
    private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(60);

    private final String email;
    private final String token;
    private final BalancedApi api;

    private Customer(String email, String token) {
        this.email = email;
        this.token = token;
        this.api = E2eEnvironment.api().withToken(token);
    }

    static Customer signUp() {
        String email = "musteri-" + UUID.randomUUID() + "@e2e.local";
        ApiResponse registered = E2eEnvironment.api().post("/auth/register", credentials(email));
        assertThat(registered.summary()).isEqualTo("201");
        return signIn(email);
    }

    Customer signInAgain() {
        return signIn(email);
    }

    Customer withExpiredToken() {
        try {
            JWTClaimsSet claims = SignedJWT.parse(token).getJWTClaimsSet();
            Instant expiresAt = Clock.systemUTC().instant().minus(EXPIRED_SINCE);
            String expired = api.next().signToken(
                    UUID.fromString(claims.getSubject()),
                    Role.valueOf(claims.getStringClaim("role")),
                    claims.getIssuer(),
                    expiresAt.minus(TOKEN_LIFETIME),
                    expiresAt);
            return new Customer(email, expired);
        } catch (ParseException e) {
            throw new IllegalStateException("Login returned an unreadable token", e);
        }
    }

    String email() {
        return email;
    }

    ApiResponse listEvents() {
        return api.get("/events?limit=100");
    }

    ApiResponse seatMap(SeatedEvent event) {
        return api.get("/events/" + event.id() + "/seats");
    }

    boolean seesAvailable(SeatedEvent event, long seatId) {
        return seatMap(event).json().get("seats").valueStream()
                .filter(seat -> seat.get("id").asLong() == seatId)
                .allMatch(seat -> seat.get("available").asBoolean());
    }

    ApiResponse hold(SeatedEvent event, int... seatNumbers) {
        Map<String, List<Long>> body = Map.of("seatIds", event.seats(seatNumbers));
        return await().atMost(CONTENTION_LIMIT)
                .pollDelay(Duration.ZERO)
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> api.post("/events/" + event.id() + "/holds", body),
                        response -> !"SEAT_CONTENDED".equals(response.code()));
    }

    UUID holdSeats(SeatedEvent event, int... seatNumbers) {
        ApiResponse held = hold(event, seatNumbers);
        assertThat(held.summary()).as(held.body()).isEqualTo("201");
        return UUID.fromString(held.json().get("holdId").asString());
    }

    ApiResponse order(UUID holdId) {
        return api.post("/orders", Map.of("holdId", holdId));
    }

    UUID openOrder(SeatedEvent event, int... seatNumbers) {
        ApiResponse opened = order(holdSeats(event, seatNumbers));
        assertThat(opened.summary()).as(opened.body()).isEqualTo("201");
        return orderIdOf(opened);
    }

    UUID buy(SeatedEvent event, String card, int... seatNumbers) {
        UUID orderId = openOrder(event, seatNumbers);
        ApiResponse paid = pay(orderId, card);
        assertThat(paid.summary()).as(paid.body()).isEqualTo("201");
        assertThat(paid.json().get("orderStatus").asString()).isEqualTo("PAID");
        return orderId;
    }

    ApiResponse pay(UUID orderId, String card) {
        return pay(orderId, card, UUID.randomUUID().toString());
    }

    ApiResponse pay(UUID orderId, String card, String idempotencyKey) {
        return api.withHeader("Idempotency-Key", idempotencyKey)
                .post("/orders/" + orderId + "/payments", Map.of("cardToken", card));
    }

    ApiResponse cancel(UUID orderId, String expectedStatus) {
        return api.post("/orders/" + orderId + "/cancel", Map.of("expectedStatus", expectedStatus));
    }

    String orderStatus(UUID orderId) {
        return api.get("/orders/" + orderId).json().get("status").asString();
    }

    ApiResponse tickets(UUID orderId) {
        return api.get("/orders/" + orderId + "/tickets");
    }

    List<String> ticketValues(UUID orderId, String field) {
        return tickets(orderId).json().get("tickets").valueStream()
                .map(ticket -> ticket.get(field).asString())
                .toList();
    }

    static UUID orderIdOf(ApiResponse response) {
        return UUID.fromString(response.json().get("orderId").asString());
    }

    private static Customer signIn(String email) {
        ApiResponse login = E2eEnvironment.api().post("/auth/login", credentials(email));
        assertThat(login.summary()).isEqualTo("200");
        return new Customer(email, login.json().get("accessToken").asString());
    }

    private static Map<String, String> credentials(String email) {
        return Map.of("email", email, "password", PASSWORD);
    }
}
