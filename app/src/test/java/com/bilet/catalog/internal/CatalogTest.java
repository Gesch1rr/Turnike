package com.bilet.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.catalog.api.EventStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CatalogTest {

    @Test
    void CAT_08a_satis_penceresi_sinirlari() {
        Instant open = Instant.parse("2027-06-01T10:00:00Z");
        Instant close = Instant.parse("2027-06-10T10:00:00Z");

        assertThat(CatalogApiImpl.isOnSale(EventStatus.PUBLISHED, open, close, open.minusMillis(1))).isFalse();
        assertThat(CatalogApiImpl.isOnSale(EventStatus.PUBLISHED, open, close, open)).isTrue();
        assertThat(CatalogApiImpl.isOnSale(EventStatus.PUBLISHED, open, close, close.minusMillis(1))).isTrue();
        assertThat(CatalogApiImpl.isOnSale(EventStatus.PUBLISHED, open, close, close)).isFalse();
        assertThat(CatalogApiImpl.isOnSale(EventStatus.DRAFT, open, close, open)).isFalse();
        assertThat(CatalogApiImpl.isOnSale(EventStatus.CANCELLED, open, close, open)).isFalse();
    }
}
