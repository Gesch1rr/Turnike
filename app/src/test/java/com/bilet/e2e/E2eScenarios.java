package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bilet.support.ApiClient.ApiResponse;
import java.time.Duration;
import java.util.UUID;
import org.awaitility.core.ConditionFactory;

abstract class E2eScenarios {

    protected static final Duration WAIT_LIMIT = Duration.ofSeconds(30);
    protected static final Duration LATE_CAPTURE_LIMIT = Duration.ofSeconds(60);

    protected final Database database = new Database(E2eEnvironment.POSTGRES);
    protected final Mailbox mailbox = new Mailbox(E2eEnvironment.mailUrl());
    protected final PspLedger psp = new PspLedger(E2eEnvironment.pspUrl());
    protected final SettlementAudit audit =
            new SettlementAudit(database, new BrokerQueues(E2eEnvironment.RABBIT), psp);
    protected final Admin admin = Admin.signIn();

    protected static ConditionFactory within(Duration limit) {
        return await().atMost(limit).pollInterval(Duration.ofMillis(250));
    }

    protected static void assertAnswer(ApiResponse response, String summary) {
        assertThat(response.summary()).as(response.body()).isEqualTo(summary);
    }

    protected static void assertPayment(ApiResponse response, String summary, String status, String orderStatus) {
        assertAnswer(response, summary);
        assertThat(response.json().get("status").asString()).isEqualTo(status);
        assertThat(response.json().get("orderStatus").asString()).isEqualTo(orderStatus);
    }

    protected void awaitOrderStatus(UUID orderId, String status, Duration limit) {
        within(limit).untilAsserted(() -> assertThat(database.orderStatus(orderId)).isEqualTo(status));
    }

    protected void awaitRefund(UUID orderId, String refund, Duration limit) {
        within(limit).untilAsserted(() -> assertThat(database.refunds(orderId)).containsExactly(refund));
    }

    protected void awaitTicketMail(Customer customer) {
        within(WAIT_LIMIT).untilAsserted(() -> assertThat(mailbox.ticketMails(customer)).hasSize(1));
    }
}
