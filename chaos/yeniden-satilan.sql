SELECT count(DISTINCT yeni.event_seat_id)
FROM order_item eski
JOIN orders kapanan ON kapanan.id = eski.order_id AND kapanan.close_reason = 'DEADLINE'
JOIN order_item yeni ON yeni.event_seat_id = eski.event_seat_id AND yeni.order_id <> eski.order_id
JOIN orders sonraki ON sonraki.id = yeni.order_id AND sonraki.created_at > kapanan.updated_at;
