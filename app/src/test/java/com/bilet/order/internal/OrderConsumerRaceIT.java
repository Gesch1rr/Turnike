package com.bilet.order.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("yaris")
class OrderConsumerRaceIT extends IntegrationTest {

    @Autowired
    private EventCancelledConsumer consumer;

    @Test
    @Tag("GEN-11")
    void MSG_04b_ayni_iptal_mesaji_iki_tuketicide() throws Exception {
        var users = testData.users(12);
        int rounds = 40 * Math.max(1, Integer.getInteger("yaris.kat", 1));

        for (int round = 0; round < rounds; round++) {
            var event = testData.standardEvent();
            for (int i = 0; i < 12; i++) {
                var hold = testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)));
                testData.paidOrder(testData.pendingOrder(hold));
            }
            jdbc.sql("UPDATE event SET status = 'CANCELLED', cancelled_at = :now WHERE id = :id")
                    .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .param("id", event.id())
                    .update();

            Map<String, Integer> res = RaceRunner.race(2, i -> {
                consumer.handle(event.id());
                return "OK";
            });

            assertThat(res).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 2));
            assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id AND status = 'REFUND_PENDING'")
                    .param("id", event.id()).query(Integer.class).single()).isEqualTo(12);
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM outbox_event
                    WHERE type = 'order.refund-requested'
                      AND aggregate_id IN (SELECT id FROM orders WHERE event_id = :id)
                    """)
                    .param("id", event.id()).query(Integer.class).single()).isEqualTo(12);
            assertThat(jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                    .param("id", event.id()).query(Integer.class).single()).isEqualTo(12);
            assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE event_id = :id AND status = 'VOID'")
                    .param("id", event.id()).query(Integer.class).single()).isEqualTo(12);
            assertThat(messages.dlqDepth(QueueNames.ORDER_EVENT_CANCELLED)).isZero();
        }
    }
}
