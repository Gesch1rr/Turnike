package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bilet.support.InvariantsCheck;
import java.time.Clock;
import java.time.Duration;

final class SettlementAudit {

    private static final String REMAINING_WORK = ProjectFiles.read("chaos/kalan.sql");
    private static final Duration SETTLE_LIMIT = Duration.ofSeconds(30);
    private static final Duration QUIET_PERIOD = Duration.ofSeconds(1);

    private final Database database;
    private final BrokerQueues queues;
    private final PspLedger psp;

    SettlementAudit(Database database, BrokerQueues queues, PspLedger psp) {
        this.database = database;
        this.queues = queues;
        this.psp = psp;
    }

    void assertSettled() {
        await("remaining work").atMost(SETTLE_LIMIT)
                .during(QUIET_PERIOD)
                .until(() -> database.number(REMAINING_WORK) == 0 && queues.idle());
        assertConsistentWithCashGap(0);
    }

    void assertConsistentWithCashGap(long expectedGap) {
        InvariantsCheck.assertClean(database.jdbc(), Clock.systemUTC().instant());
        assertThat(queues.nonEmptyDeadLetters()).isEmpty();
        long paidTotal = database.number("SELECT coalesce(sum(total_minor), 0) FROM orders WHERE status = 'PAID'");
        assertThat(psp.balance().net() - paidTotal).as("PSP balance minus paid orders").isEqualTo(expectedGap);
    }
}
