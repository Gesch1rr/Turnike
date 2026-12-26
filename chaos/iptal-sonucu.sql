SELECT (SELECT count(*) FROM orders WHERE event_id = :'etkinlik' AND status = 'REFUNDED'),
       (SELECT count(*) FROM ticket WHERE event_id = :'etkinlik' AND status = 'VOID'),
       count(*) FILTER (WHERE r.status = 'SUCCEEDED' AND r.reason = 'EVENT_CANCELLED'),
       count(DISTINCT r.order_id)
FROM refund r
JOIN orders o ON o.id = r.order_id
WHERE o.event_id = :'etkinlik';
