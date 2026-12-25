package com.bilet.inventory.internal;

import com.bilet.inventory.internal.InventoryDtos.SeatItem;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class SeatPlanRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    SeatPlanRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    boolean hasAnySeat(UUID eventId) {
        Boolean exists = jdbc.sql("SELECT EXISTS(SELECT 1 FROM event_seat WHERE event_id = :eventId)")
                .param("eventId", eventId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    int replaceSeats(UUID eventId, List<SeatItem> seats) {
        jdbc.sql("DELETE FROM event_seat WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();

        int n = seats.size();
        String[] sections = new String[n];
        String[] rows = new String[n];
        Integer[] numbers = new Integer[n];
        Long[] prices = new Long[n];
        String[] statuses = new String[n];
        for (int i = 0; i < n; i++) {
            SeatItem item = seats.get(i);
            sections[i] = item.section();
            rows[i] = item.row();
            numbers[i] = item.number();
            prices[i] = item.priceMinor();
            statuses[i] = Boolean.TRUE.equals(item.blocked()) ? "BLOCKED" : "AVAILABLE";
        }

        Integer inserted = jdbcTemplate.execute((Connection conn) -> {
            String sql = """
                    INSERT INTO event_seat (event_id, section, row_label, seat_number, price_minor, status)
                    SELECT ?, u.section, u.row_label, u.seat_number, u.price_minor, u.status
                    FROM unnest(?::text[], ?::text[], ?::int4[], ?::int8[], ?::text[])
                        AS u(section, row_label, seat_number, price_minor, status)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                Array aSec = conn.createArrayOf("text", sections);
                Array aRow = conn.createArrayOf("text", rows);
                Array aNum = conn.createArrayOf("int4", numbers);
                Array aPri = conn.createArrayOf("int8", prices);
                Array aSta = conn.createArrayOf("text", statuses);
                try {
                    ps.setObject(1, eventId);
                    ps.setArray(2, aSec);
                    ps.setArray(3, aRow);
                    ps.setArray(4, aNum);
                    ps.setArray(5, aPri);
                    ps.setArray(6, aSta);
                    return ps.executeUpdate();
                } finally {
                    aSec.free();
                    aRow.free();
                    aNum.free();
                    aPri.free();
                    aSta.free();
                }
            }
        });
        return inserted != null ? inserted : 0;
    }
}
