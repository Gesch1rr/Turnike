SELECT count(*)
FROM order_item ilk_koltuk
JOIN orders ilk ON ilk.id = ilk_koltuk.order_id
JOIN order_item sonraki_koltuk ON sonraki_koltuk.event_seat_id = ilk_koltuk.event_seat_id
JOIN orders sonraki ON sonraki.id = sonraki_koltuk.order_id
WHERE sonraki.id <> ilk.id
  AND sonraki.created_at >= ilk.created_at
  AND (ilk.status IN ('PENDING_PAYMENT', 'PAID')
    OR (ilk.status IN ('EXPIRED', 'CANCELLED') AND sonraki.created_at < ilk.updated_at - interval '3 seconds'));
