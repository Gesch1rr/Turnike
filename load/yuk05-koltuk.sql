SELECT (SELECT count(*) FROM event_seat WHERE event_id = son.id AND status = 'HELD'),
       (SELECT count(*) FROM seat_hold WHERE event_id = son.id)
FROM (SELECT id FROM event ORDER BY created_at DESC LIMIT 1) AS son;
