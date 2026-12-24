SELECT 'K01' AS kural, 'koltuk ' || event_seat_id AS kayit, count(*) || ' canlı bilet' AS detay
FROM ticket
WHERE status IN ('VALID', 'USED')
GROUP BY event_seat_id
HAVING count(*) > 1

UNION ALL
SELECT 'K02', 'koltuk ' || s.id, 'canlı bilet=' || count(t.id) || ', PAID sipariş=' || count(o.id)
FROM event_seat s
LEFT JOIN ticket t ON t.event_seat_id = s.id AND t.status IN ('VALID', 'USED')
LEFT JOIN orders o ON o.id = t.order_id AND o.status = 'PAID' AND o.hold_id = s.hold_id
WHERE s.status = 'SOLD'
GROUP BY s.id
HAVING count(t.id) <> 1 OR count(o.id) <> 1

UNION ALL
SELECT 'K03', 'bilet ' || t.id, 'koltuk=' || s.status || ', sipariş=' || o.status
FROM ticket t
JOIN event_seat s ON s.id = t.event_seat_id
JOIN orders o ON o.id = t.order_id
WHERE t.status IN ('VALID', 'USED') AND (s.status <> 'SOLD' OR o.status <> 'PAID')

UNION ALL
SELECT 'K04', 'sipariş ' || o.id,
       'deneme=' || coalesce(a.status, 'yok') || ', tahsilat=' || coalesce(a.captured_minor, 0)
           || ', toplam=' || o.total_minor || ', iade=' || coalesce(r.status, 'yok')
FROM orders o
LEFT JOIN payment_attempt a ON a.id = o.paid_attempt_id AND a.order_id = o.id
LEFT JOIN refund r ON r.attempt_id = a.id
WHERE o.status = 'PAID'
  AND (a.id IS NULL OR a.status <> 'CAPTURED' OR a.captured_minor <> o.total_minor OR r.id IS NOT NULL)

UNION ALL
-- K05: Sahipsiz para. Tahsil edilmiş deneme ne siparişin ödemesi ne de iadesi açılmış
SELECT 'K05', 'deneme ' || a.id, 'tahsilat=' || a.captured_minor || ', sipariş=' || o.status
FROM payment_attempt a
JOIN orders o ON o.id = a.order_id
LEFT JOIN refund r ON r.attempt_id = a.id
WHERE a.status = 'CAPTURED'
  AND r.id IS NULL
  AND NOT (o.status IN ('PAID', 'REFUND_PENDING') AND o.paid_attempt_id = a.id)

UNION ALL
SELECT 'K06', 'koltuk ' || s.id, 'rezervasyon=' || h.status
FROM event_seat s
JOIN seat_hold h ON h.id = s.hold_id
WHERE s.status = 'HELD' AND h.status NOT IN ('ACTIVE', 'CHECKED_OUT')

UNION ALL
-- K07: Canlı sipariş ile rezervasyon ve koltuk sayısı tutmuyor
SELECT 'K07', 'sipariş ' || o.id,
       'durum=' || o.status || ', rezervasyon=' || h.status || ', koltuk=' || count(s.id) || '/' || h.seat_count
FROM orders o
JOIN seat_hold h ON h.id = o.hold_id
LEFT JOIN event_seat s ON s.hold_id = o.hold_id
    AND s.status = CASE o.status WHEN 'PAID' THEN 'SOLD' ELSE 'HELD' END
WHERE o.status IN ('PENDING_PAYMENT', 'PAID')
GROUP BY o.id, o.status, h.status, h.seat_count
HAVING count(s.id) <> h.seat_count
    OR h.status <> CASE o.status WHEN 'PAID' THEN 'CONSUMED' ELSE 'CHECKED_OUT' END

UNION ALL
SELECT 'K08', 'sipariş ' || o.id, 'durum=' || o.status || ', koltuk=' || count(*)
FROM orders o
JOIN event_seat s ON s.hold_id = o.hold_id
WHERE o.status IN ('EXPIRED', 'CANCELLED', 'REFUND_PENDING', 'REFUNDED')
GROUP BY o.id, o.status

UNION ALL
SELECT 'K09', 'kullanıcı ' || s.owner_user_id, 'koltuk=' || count(*) || ', limit=' || e.max_seats_per_user
FROM event_seat s
JOIN event e ON e.id = s.event_id
WHERE s.owner_user_id IS NOT NULL
GROUP BY s.event_id, s.owner_user_id, e.max_seats_per_user
HAVING count(*) > e.max_seats_per_user

UNION ALL
SELECT 'K10', 'sipariş ' || o.id, 'toplam=' || o.total_minor || ', satırlar=' || coalesce(sum(i.price_minor), 0)
FROM orders o
LEFT JOIN order_item i ON i.order_id = o.id
GROUP BY o.id, o.total_minor
HAVING o.total_minor <> coalesce(sum(i.price_minor), 0)

UNION ALL
-- K11: Kasa dengesi. Tahsilat = PAID siparişler + açılmış iadeler + iadesi henüz açılmamış REFUND_PENDING siparişler
SELECT 'K11', 'kasa', 'tahsilat=' || c.v || ', PAID=' || p.v || ', iade=' || r.v || ', iade bekleyen=' || w.v
FROM (SELECT coalesce(sum(captured_minor), 0) AS v FROM payment_attempt WHERE status = 'CAPTURED') c,
     (SELECT coalesce(sum(total_minor), 0)    AS v FROM orders WHERE status = 'PAID') p,
     (SELECT coalesce(sum(amount_minor), 0)   AS v FROM refund) r,
     (SELECT coalesce(sum(o.total_minor), 0)  AS v FROM orders o
       WHERE o.status = 'REFUND_PENDING'
         AND NOT EXISTS (SELECT 1 FROM refund x WHERE x.attempt_id = o.paid_attempt_id)) w
WHERE c.v <> p.v + r.v + w.v

UNION ALL
SELECT 'K12', 'sipariş ' || o.id, 'bekliyor, son değişiklik=' || o.updated_at
FROM orders o
WHERE o.status = 'REFUND_PENDING'
  AND o.updated_at < :now - interval '10 minutes'
  AND NOT EXISTS (SELECT 1 FROM refund x WHERE x.attempt_id = o.paid_attempt_id)

UNION ALL
SELECT 'K13', 'sipariş ' || o.id, 'süre bitişi=' || o.payment_deadline
FROM orders o
WHERE o.status = 'PENDING_PAYMENT'
  AND o.payment_deadline < :now - interval '5 minutes'

UNION ALL
SELECT 'K14', 'sipariş ' || o.id, 'etkinlik iptali=' || e.cancelled_at
FROM orders o
JOIN event e ON e.id = o.event_id
WHERE o.status = 'PAID'
  AND e.status = 'CANCELLED'
  AND e.cancelled_at < :now - interval '5 minutes';
