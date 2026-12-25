package com.bilet.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Tag("yaris")
@Import(NotificationNeighborStubs.class)
class NotificationRaceIT extends IntegrationTest {

    @Autowired
    private NotificationSender sender;

    @Test
    void MSG_04a_ayni_eposta_mesaji_iki_tuketicide() throws Exception {
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);
        var paid = testData.paidOrder();
        mail.delay(Duration.ofMillis(500));

        for (int round = 0; round < rounds; round++) {
            mail.reset();
            mail.delay(Duration.ofMillis(500));
            jdbc.sql("DELETE FROM processed_message").update();
            UUID messageId = UUID.randomUUID();

            Map<String, Integer> res = RaceRunner.race(2, i -> {
                sender.handleOrderPaid(messageId, paid.orderId());
                return "OK";
            });

            assertThat(res).as("round %d results", round).containsEntry("OK", 2);
            assertThat(res.keySet()).noneMatch(k -> k.startsWith("!!"));
            assertThat(mail.count()).as("round %d mail count", round).isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single())
                    .as("round %d processed_message count", round)
                    .isEqualTo(1);
        }
    }
}
