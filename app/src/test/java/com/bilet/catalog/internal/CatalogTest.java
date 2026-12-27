package com.bilet.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.SaleWindow;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CatalogTest {

    @Test
    void CAT_08a_satis_penceresi_sinirlari() {
        Instant open = Instant.parse("2027-06-01T10:00:00Z");
        Instant close = Instant.parse("2027-06-10T10:00:00Z");

        assertThat(new SaleWindow(EventStatus.PUBLISHED, open, close).isOpenAt(open.minusMillis(1))).isFalse();
        assertThat(new SaleWindow(EventStatus.PUBLISHED, open, close).isOpenAt(open)).isTrue();
        assertThat(new SaleWindow(EventStatus.PUBLISHED, open, close).isOpenAt(close.minusMillis(1))).isTrue();
        assertThat(new SaleWindow(EventStatus.PUBLISHED, open, close).isOpenAt(close)).isFalse();
        assertThat(new SaleWindow(EventStatus.DRAFT, open, close).isOpenAt(open)).isFalse();
        assertThat(new SaleWindow(EventStatus.CANCELLED, open, close).isOpenAt(open)).isFalse();
    }
}
