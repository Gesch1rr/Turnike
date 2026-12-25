package com.bilet.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class TicketingRaceIT extends IntegrationTest {

    @Test
    void TIC_03_ayni_bilet_20_kapida_ayni_anda_okutulur() throws Exception {
        var admin = testData.admin("admin-tic3@test.local");
        var u1 = testData.u1();
        int tours = 40 * Math.max(1, Integer.getInteger("yaris.kat", 1));

        for (int t = 0; t < tours; t++) {
            var event = testData.standardEvent();
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, u1, List.of(event.seatId(1)))));
            String code = paid.ticketCodes().getFirst();
            clock.set(event.startsAt().minus(Duration.ofHours(1)));
            var adminClient = api.asAdmin(admin.id());
            Set<Instant> seenUsedAt = ConcurrentHashMap.newKeySet();
            String[] seatLabel = new String[1];

            Map<String, Integer> counts = RaceRunner.race(20, i -> {
                var r = adminClient.post("/admin/tickets/check-in",
                        Map.of("eventId", event.id().toString(), "code", code));
                if (r.status() == 200) {
                    seatLabel[0] = r.json().get("seatLabel").asString();
                    seenUsedAt.add(Instant.parse(r.json().get("usedAt").asString()));
                } else if ("TICKET_ALREADY_USED".equals(r.code())) {
                    seenUsedAt.add(Instant.parse(r.json().get("usedAt").asString()));
                }
                return r.summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("200", 1, "409 TICKET_ALREADY_USED", 19));
            assertThat(seatLabel[0]).isEqualTo("A / 1 / 1");
            Instant dbUsedAt = jdbc.sql("SELECT used_at FROM ticket WHERE code = :code")
                    .param("code", code)
                    .query((rs, rn) -> rs.getTimestamp("used_at").toInstant())
                    .single();
            assertThat(seenUsedAt).containsExactly(dbUsedAt);
            assertThat(jdbc.sql("SELECT status FROM ticket WHERE code = :code")
                    .param("code", code).query(String.class).single()).isEqualTo("USED");
        }
    }
}
