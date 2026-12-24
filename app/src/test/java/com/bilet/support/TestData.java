package com.bilet.support;

import com.bilet.common.api.Role;
import com.bilet.support.TestFixtures.AttemptFixture;
import com.bilet.support.TestFixtures.EventFixture;
import com.bilet.support.TestFixtures.HoldFixture;
import com.bilet.support.TestFixtures.OrderFixture;
import com.bilet.support.TestFixtures.PaidOrderFixture;
import com.bilet.support.TestFixtures.UserFixture;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

public final class TestData {

    public static final long DEFAULT_SEAT_PRICE = 10_000L;
    private static final String DEFAULT_HASH = new BCryptPasswordEncoder(4).encode("parola-12345");
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final MutableClock clock;
    private final ScriptedPsp psp;

    public TestData(JdbcClient jdbc, JdbcTemplate jdbcTemplate, MutableClock clock, ScriptedPsp psp) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.psp = psp;
    }

    public UserFixture user(String email) { return user(email, Role.USER); }
    public UserFixture admin(String email) { return user(email, Role.ADMIN); }
    public UserFixture u1() { return findOrCreateUser("u1@test.local", Role.USER); }
    public UserFixture u2() { return findOrCreateUser("u2@test.local", Role.USER); }

    public UserFixture user(String email, Role role) {
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO app_user (id, email, password_hash, role, created_at) VALUES (:id, :email, :hash, :role, :now)")
                .param("id", id).param("email", normalized).param("hash", DEFAULT_HASH)
                .param("role", role.name()).param("now", ts(clock.instant())).update();
        return new UserFixture(id, normalized, role);
    }

    public List<UserFixture> users(int count) {
        List<UserFixture> list = new ArrayList<>(count);
        String prefix = "bulk-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        OffsetDateTime now = ts(clock.instant());
        for (int i = 0; i < count; i++) {
            list.add(new UserFixture(UUID.randomUUID(), prefix + i + "@test.local", Role.USER));
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO app_user (id, email, password_hash, role, created_at) VALUES (?, ?, ?, 'USER', ?)",
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        UserFixture u = list.get(i);
                        ps.setObject(1, u.id()); ps.setString(2, u.email());
                        ps.setString(3, DEFAULT_HASH); ps.setObject(4, now);
                    }
                    @Override
                    public int getBatchSize() { return list.size(); }
                });
        return list;
    }

    public EventFixture standardEvent() {
        Instant t0 = clock.instant();
        return createEvent("Standart Etkinlik", "Ana Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "PUBLISHED", 12);
    }

    public EventFixture draftEvent(int seatCount) {
        Instant t0 = clock.instant();
        return createEvent("Taslak Etkinlik", "Ana Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "DRAFT", seatCount);
    }

    public EventFixture createEvent(String name, String venue, Instant startsAt,
            Instant salesOpenAt, Instant salesCloseAt, int maxSeatsPerUser, String status, int seatCount) {
        UUID eventId = UUID.randomUUID();
        OffsetDateTime pub = "PUBLISHED".equals(status) ? ts(salesOpenAt) : null;
        jdbc.sql("INSERT INTO event (id, name, venue_name, starts_at, sales_open_at, sales_close_at, "
                        + "max_seats_per_user, status, created_at, published_at) "
                        + "VALUES (:id, :name, :venue, :starts, :open, :close, :limit, :status, :now, :pub)")
                .param("id", eventId).param("name", name).param("venue", venue)
                .param("starts", ts(startsAt)).param("open", ts(salesOpenAt)).param("close", ts(salesCloseAt))
                .param("limit", maxSeatsPerUser).param("status", status).param("now", ts(clock.instant())).param("pub", pub)
                .update();
        List<Long> seatIds = new ArrayList<>(seatCount);
        for (int n = 1; n <= seatCount; n++) {
            Long id = jdbc.sql("INSERT INTO event_seat (event_id, section, row_label, seat_number, price_minor, status) "
                            + "VALUES (:eventId, 'A', '1', :num, :price, 'AVAILABLE') RETURNING id")
                    .param("eventId", eventId).param("num", n).param("price", DEFAULT_SEAT_PRICE)
                    .query(Long.class).single();
            seatIds.add(id);
        }
        return new EventFixture(eventId, name, startsAt, salesOpenAt, salesCloseAt, maxSeatsPerUser, List.copyOf(seatIds));
    }

    public HoldFixture activeHold() {
        EventFixture event = standardEvent();
        return activeHold(event, u1(), List.of(event.seatId(1), event.seatId(2)));
    }

    public HoldFixture activeHold(EventFixture event, UserFixture user, List<Long> seatIds) {
        Instant t0 = clock.instant();
        Instant expiresAt = t0.plus(Duration.ofMinutes(10));
        UUID holdId = UUID.randomUUID();
        jdbc.sql("INSERT INTO seat_hold (id, event_id, user_id, seat_count, status, expires_at, created_at, updated_at) "
                        + "VALUES (:id, :eventId, :userId, :count, 'ACTIVE', :exp, :now, :now)")
                .param("id", holdId).param("eventId", event.id()).param("userId", user.id())
                .param("count", seatIds.size()).param("exp", ts(expiresAt)).param("now", ts(t0)).update();
        for (Long seatId : seatIds) {
            jdbc.sql("UPDATE event_seat SET status = 'HELD', hold_id = :holdId, owner_user_id = :userId, "
                            + "hold_expires_at = :exp WHERE id = :seatId")
                    .param("holdId", holdId).param("userId", user.id()).param("exp", ts(expiresAt)).param("seatId", seatId)
                    .update();
        }
        return new HoldFixture(holdId, event, user, List.copyOf(seatIds), expiresAt);
    }

    public OrderFixture pendingOrder() { return pendingOrder(activeHold()); }

    public OrderFixture pendingOrder(HoldFixture hold) {
        Instant t0 = clock.instant();
        UUID orderId = UUID.randomUUID();
        long total = hold.seatIds().size() * DEFAULT_SEAT_PRICE;
        jdbc.sql("UPDATE seat_hold SET status = 'CHECKED_OUT', updated_at = :now WHERE id = :holdId")
                .param("now", ts(t0)).param("holdId", hold.id()).update();
        jdbc.sql("UPDATE event_seat SET hold_expires_at = NULL WHERE hold_id = :holdId")
                .param("holdId", hold.id()).update();
        jdbc.sql("INSERT INTO orders (id, user_id, event_id, hold_id, status, total_minor, currency, "
                        + "payment_deadline, created_at, updated_at) "
                        + "VALUES (:id, :userId, :eventId, :holdId, 'PENDING_PAYMENT', :total, 'TRY', :deadline, :now, :now)")
                .param("id", orderId).param("userId", hold.user().id()).param("eventId", hold.event().id())
                .param("holdId", hold.id()).param("total", total).param("deadline", ts(hold.expiresAt())).param("now", ts(t0))
                .update();
        List<Long> itemIds = new ArrayList<>();
        for (Long seatId : hold.seatIds()) {
            var row = jdbc.sql("SELECT section, row_label, seat_number, price_minor FROM event_seat WHERE id = :id")
                    .param("id", seatId)
                    .query((rs, rn) -> new Object[]{
                            rs.getString("section") + " / " + rs.getString("row_label") + " / " + rs.getInt("seat_number"),
                            rs.getLong("price_minor")
                    }).single();
            itemIds.add(jdbc.sql("INSERT INTO order_item (order_id, event_seat_id, seat_label, price_minor) "
                            + "VALUES (:orderId, :seatId, :label, :price) RETURNING id")
                    .param("orderId", orderId).param("seatId", seatId)
                    .param("label", (String) row[0]).param("price", (Long) row[1]).query(Long.class).single());
        }
        return new OrderFixture(orderId, hold, total, hold.expiresAt(), List.copyOf(itemIds));
    }

    public AttemptFixture orderWithOpenAttempt() { return orderWithOpenAttempt(pendingOrder()); }

    public AttemptFixture orderWithOpenAttempt(OrderFixture order) {
        Instant t0 = clock.instant();
        UUID attemptId = UUID.randomUUID();
        String clientKey = "key-" + attemptId.toString().substring(0, 12);
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :orderId, :key, :hash, 'INITIATED', :amount, 0, :next, false, :now, :now)")
                .param("id", attemptId).param("orderId", order.id()).param("key", clientKey)
                .param("hash", sha256("tok_ok")).param("amount", order.totalMinor())
                .param("next", ts(t0.plusSeconds(10))).param("now", ts(t0)).update();
        return new AttemptFixture(attemptId, order, clientKey, order.totalMinor());
    }

    public PaidOrderFixture paidOrder() { return paidOrder(pendingOrder()); }

    public PaidOrderFixture paidOrder(OrderFixture order) {
        Instant t0 = clock.instant();
        UUID attemptId = UUID.randomUUID();
        String pspPaymentId = "psp_" + attemptId;
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "captured_minor, psp_payment_id, check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :orderId, :key, :hash, 'CAPTURED', :amount, :amount, :pspId, 0, :now, false, :now, :now)")
                .param("id", attemptId).param("orderId", order.id()).param("key", "paid-" + attemptId.toString().substring(0, 12))
                .param("hash", sha256("tok_ok")).param("amount", order.totalMinor()).param("pspId", pspPaymentId).param("now", ts(t0)).update();
        jdbc.sql("UPDATE seat_hold SET status = 'CONSUMED', updated_at = :now WHERE id = :holdId").param("now", ts(t0)).param("holdId", order.holdId()).update();
        jdbc.sql("UPDATE event_seat SET status = 'SOLD', hold_expires_at = NULL WHERE hold_id = :holdId").param("holdId", order.holdId()).update();
        jdbc.sql("UPDATE orders SET status = 'PAID', paid_attempt_id = :attemptId, updated_at = :now WHERE id = :orderId")
                .param("attemptId", attemptId).param("now", ts(t0)).param("orderId", order.id()).update();
        List<String> codes = issueTicketsSql(order, t0);
        UUID outboxId = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                        + "VALUES (:id, 'order.paid', :aggId, CAST(:payload AS jsonb), :now, :now, 0, :now)")
                .param("id", outboxId).param("aggId", order.id())
                .param("payload", "{\"orderId\":\"" + order.id() + "\"}").param("now", ts(t0)).update();
        psp.seedCaptured(attemptId.toString(), pspPaymentId, order.totalMinor());
        return new PaidOrderFixture(order, attemptId, pspPaymentId, codes, outboxId);
    }

    private List<String> issueTicketsSql(OrderFixture order, Instant t0) {
        List<String> codes = new ArrayList<>();
        var items = jdbc.sql("SELECT id, event_seat_id, seat_label FROM order_item WHERE order_id = :orderId ORDER BY id")
                .param("orderId", order.id())
                .query((rs, rn) -> new Object[]{rs.getLong("id"), rs.getLong("event_seat_id"), rs.getString("seat_label")}).list();
        for (Object[] item : items) {
            String code = randomTicketCode();
            codes.add(code);
            jdbc.sql("INSERT INTO ticket (id, order_id, order_item_id, event_id, event_seat_id, seat_label, code, status, issued_at) "
                            + "VALUES (:id, :orderId, :itemId, :eventId, :seatId, :label, :code, 'VALID', :now)")
                    .param("id", UUID.randomUUID()).param("orderId", order.id()).param("itemId", (Long) item[0])
                    .param("eventId", order.eventId()).param("seatId", (Long) item[1])
                    .param("label", (String) item[2]).param("code", code).param("now", ts(t0)).update();
        }
        return List.copyOf(codes);
    }

    private UserFixture findOrCreateUser(String email, Role role) {
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        return jdbc.sql("SELECT id FROM app_user WHERE email = :email").param("email", normalized).query(UUID.class).optional()
                .map(id -> new UserFixture(id, normalized, role)).orElseGet(() -> user(normalized, role));
    }

    private static OffsetDateTime ts(Instant instant) { return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC); }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String randomTicketCode() {
        StringBuilder sb = new StringBuilder(26);
        for (int i = 0; i < 26; i++) sb.append(BASE32.charAt(RANDOM.nextInt(32)));
        return sb.toString();
    }
}
