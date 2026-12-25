package com.bilet.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.order.internal.OrderPolicyBridge;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TicketingTest {

    private static final Instant STARTS_AT = Instant.parse("2027-06-15T18:00:00Z");
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z2-7]{26}$");

    @Test
    void TIC_02a_bilet_kodu_bicimi_ve_tekilligi() {
        TicketCodeGenerator generator = new TicketCodeGenerator();
        int count = 100_000;
        Set<String> codes = new HashSet<>(count);
        for (int i = 0; i < count; i++) {
            String code = generator.generate();
            assertThat(CODE_PATTERN.matcher(code).matches()).isTrue();
            assertThat(codes.add(code)).isTrue();
        }
        assertThat(codes).hasSize(count);
    }

    @Test
    void TIC_05_kapinin_acilis_ani() {
        Duration openBefore = Duration.ofHours(3);
        Instant openAt = STARTS_AT.minus(openBefore);

        assertThat(CheckInPolicy.isOpen(STARTS_AT, openAt.minusMillis(1), openBefore)).isFalse();
        assertThatThrownBy(() -> CheckInPolicy.requireOpen(STARTS_AT, openAt.minusMillis(1), openBefore))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.CHECKIN_NOT_OPEN);

        assertThat(CheckInPolicy.isOpen(STARTS_AT, openAt, openBefore)).isTrue();
        assertThatCode(() -> CheckInPolicy.requireOpen(STARTS_AT, openAt, openBefore))
                .doesNotThrowAnyException();

        assertThat(CheckInPolicy.isOpen(STARTS_AT, STARTS_AT.minusMillis(1), openBefore)).isTrue();
        assertThatCode(() -> CheckInPolicy.requireOpen(STARTS_AT, STARTS_AT.minusMillis(1), openBefore))
                .doesNotThrowAnyException();
    }

    @Test
    void TIC_06a_iade_ve_giris_pencereleri_kesismez() {
        Duration refundCutoff = Duration.ofHours(24);
        Duration checkInOpenBefore = Duration.ofHours(3);
        Instant refundClosedAt = STARTS_AT.minus(refundCutoff);
        Instant checkInOpenAt = STARTS_AT.minus(checkInOpenBefore);

        for (long minutesBefore = 48 * 60; minutesBefore >= 0; minutesBefore--) {
            Instant now = STARTS_AT.minus(Duration.ofMinutes(minutesBefore));
            boolean refundOpen = OrderPolicyBridge.isRefundWindowOpen(STARTS_AT, now, refundCutoff);
            boolean checkInOpen = CheckInPolicy.isOpen(STARTS_AT, now, checkInOpenBefore);

            assertThat(refundOpen && checkInOpen).isFalse();
            if (!now.isBefore(refundClosedAt) && now.isBefore(checkInOpenAt)) {
                assertThat(refundOpen).isFalse();
                assertThat(checkInOpen).isFalse();
            }
        }
    }
}
