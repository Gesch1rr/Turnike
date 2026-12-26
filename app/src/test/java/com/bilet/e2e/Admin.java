package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

final class Admin {

    private final BalancedApi api;

    private Admin(BalancedApi api) {
        this.api = api;
    }

    static Admin signIn() {
        BalancedApi anonymous = E2eEnvironment.api();
        ApiResponse login = anonymous.post("/auth/login",
                Map.of("email", E2eEnvironment.ADMIN_EMAIL, "password", E2eEnvironment.ADMIN_PASSWORD));
        assertThat(login.summary()).isEqualTo("200");
        return new Admin(anonymous.withToken(login.json().get("accessToken").asString()));
    }

    SeatedEvent openEvent(Duration startsIn) {
        String name = "Konser " + UUID.randomUUID();
        UUID eventId = createDraft(name, startsIn);
        expect("201", api.post("/admin/events/" + eventId + "/seats", Map.of("seats", seatPlan())));
        expect("200", api.post("/admin/events/" + eventId + "/publish", null));
        return new SeatedEvent(eventId, name, seatIds(eventId));
    }

    ApiResponse cancelEvent(SeatedEvent event) {
        return api.post("/admin/events/" + event.id() + "/cancel", null);
    }

    ApiResponse checkIn(SeatedEvent event, String ticketCode) {
        return api.post("/admin/tickets/check-in", Map.of("eventId", event.id(), "code", ticketCode));
    }

    ApiResponse refundsInManualReview() {
        return api.get("/admin/refunds?status=MANUAL_REVIEW");
    }

    ApiResponse retryRefund(String refundId) {
        return api.post("/admin/refunds/" + refundId + "/retry", null);
    }

    private UUID createDraft(String name, Duration startsIn) {
        Instant now = Clock.systemUTC().instant();
        Instant startsAt = now.plus(startsIn);
        ApiResponse created = expect("201", api.post("/admin/events", Map.of(
                "name", name,
                "venueName", "Harbiye",
                "startsAt", startsAt,
                "salesOpenAt", now.minus(Duration.ofDays(1)),
                "salesCloseAt", startsAt.minus(Duration.ofHours(1)),
                "maxSeatsPerUser", 6)));
        return UUID.fromString(created.json().get("eventId").asString());
    }

    private static List<Map<String, Object>> seatPlan() {
        return IntStream.rangeClosed(1, SeatedEvent.SEAT_COUNT)
                .mapToObj(number -> Map.<String, Object>of(
                        "section", "A",
                        "row", "1",
                        "number", number,
                        "priceMinor", SeatedEvent.SEAT_PRICE,
                        "blocked", false))
                .toList();
    }

    private List<Long> seatIds(UUID eventId) {
        return expect("200", api.get("/events/" + eventId + "/seats")).json().get("seats").valueStream()
                .sorted((left, right) -> Integer.compare(left.get("number").asInt(), right.get("number").asInt()))
                .map(seat -> seat.get("id").asLong())
                .toList();
    }

    private static ApiResponse expect(String summary, ApiResponse response) {
        assertThat(response.summary()).as(response.body()).isEqualTo(summary);
        return response;
    }
}
