package com.bilet.order.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.inventory.api.HeldSeat;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderTest {

    private static final Instant T0 = Instant.parse("2027-06-01T10:00:00Z");

    @Test
    void ORD_03a_odeme_suresi_hesabi() {
        Instant holdExpiresAt = T0.plus(Duration.ofMinutes(10));
        Duration minWindow = Duration.ofMinutes(5);

        assertThat(OrderPolicy.computePaymentDeadline(holdExpiresAt, T0.plusSeconds(60), minWindow))
                .isEqualTo(T0.plus(Duration.ofMinutes(10)));
        assertThat(OrderPolicy.computePaymentDeadline(holdExpiresAt, T0.plus(Duration.ofMinutes(5)), minWindow))
                .isEqualTo(T0.plus(Duration.ofMinutes(10)));
        assertThat(OrderPolicy.computePaymentDeadline(holdExpiresAt, T0.plus(Duration.ofMinutes(5)).plusMillis(1), minWindow))
                .isEqualTo(T0.plus(Duration.ofMinutes(10)).plusMillis(1));
        assertThat(OrderPolicy.computePaymentDeadline(holdExpiresAt, T0.plusSeconds(590), minWindow))
                .isEqualTo(T0.plusSeconds(890));
    }

    @Test
    void ORD_04a_siparis_toplami_ve_tasma_kontrolu() {
        List<HeldSeat> seats = List.of(
                new HeldSeat(1L, "A / 1 / 1", 10_000L),
                new HeldSeat(2L, "A / 1 / 2", 10_100L),
                new HeldSeat(3L, "A / 1 / 3", 25_050L));
        assertThat(OrderPolicy.computeTotalMinor(seats)).isEqualTo(45_150L);

        List<HeldSeat> overflow = List.of(
                new HeldSeat(1L, "A / 1 / 1", Long.MAX_VALUE),
                new HeldSeat(2L, "A / 1 / 2", 1L));
        assertThatThrownBy(() -> OrderPolicy.computeTotalMinor(overflow))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void ORD_08a_iade_penceresi_sinirlari() {
        Instant startsAt = T0.plus(Duration.ofDays(30));
        Duration cutoff = Duration.ofHours(24);
        Instant boundary = startsAt.minus(cutoff);

        assertThat(OrderPolicy.isRefundWindowOpen(startsAt, boundary.minusMillis(1), cutoff)).isTrue();
        assertThatCode(() -> OrderPolicy.requireRefundWindowOpen(startsAt, boundary.minusMillis(1), cutoff))
                .doesNotThrowAnyException();

        assertThat(OrderPolicy.isRefundWindowOpen(startsAt, boundary, cutoff)).isFalse();
        assertThatThrownBy(() -> OrderPolicy.requireRefundWindowOpen(startsAt, boundary, cutoff))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.REFUND_WINDOW_CLOSED);

        assertThat(OrderPolicy.isRefundWindowOpen(startsAt, boundary.plusMillis(1), cutoff)).isFalse();
        assertThatThrownBy(() -> OrderPolicy.requireRefundWindowOpen(startsAt, boundary.plusMillis(1), cutoff))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.REFUND_WINDOW_CLOSED);
    }
}
