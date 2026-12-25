package com.bilet.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import com.bilet.ticketing.api.TicketLine;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("db")
class TicketingCodeCollisionDbIT extends IntegrationTest {

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TransactionTemplate txTemplate;

    @Test
    void bilet_kodu_cakismasinda_yeni_kodla_tekrar_dener() {
        var existingPaid = testData.paidOrder();
        String existingCode = existingPaid.ticketCodes().getFirst();
        var secondOrder = testData.paidOrder(testData.pendingOrder(testData.activeHold(
                existingPaid.order().hold().event(),
                testData.u2(),
                List.of(existingPaid.order().hold().event().seatId(3)))));
        jdbc.sql("DELETE FROM ticket WHERE order_id = :id").param("id", secondOrder.orderId()).update();

        AtomicInteger calls = new AtomicInteger();
        TicketCodeGenerator collidingGenerator = new TicketCodeGenerator() {
            @Override
            String generate() {
                if (calls.getAndIncrement() == 0) {
                    return existingCode;
                }
                return super.generate();
            }
        };
        TicketingApiImpl api = new TicketingApiImpl(ticketRepository, collidingGenerator);
        Instant now = clock.instant();
        long itemId = secondOrder.order().orderItemIds().getFirst();
        long seatId = secondOrder.order().hold().seatIds().getFirst();

        txTemplate.executeWithoutResult(s -> api.issue(
                secondOrder.orderId(),
                secondOrder.eventId(),
                List.of(new TicketLine(itemId, seatId, "A / 1 / 3")),
                now));

        assertThat(calls.get()).isEqualTo(2);
        String issuedCode = jdbc.sql("SELECT code FROM ticket WHERE order_id = :id")
                .param("id", secondOrder.orderId())
                .query(String.class)
                .single();
        assertThat(issuedCode).isNotEqualTo(existingCode);
        assertThat(issuedCode).matches("^[A-Z2-7]{26}$");
    }
}
