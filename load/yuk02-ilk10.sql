SELECT string_agg(adet::text, ' ' ORDER BY saniye)
FROM (
    SELECT saniye, count(h.id) AS adet
    FROM event e
    CROSS JOIN generate_series(0, 9) AS saniye
    LEFT JOIN seat_hold h ON h.event_id = e.id
        AND h.created_at >= e.sales_open_at + saniye * interval '1 second'
        AND h.created_at < e.sales_open_at + (saniye + 1) * interval '1 second'
    GROUP BY saniye
) AS saniyelik;
