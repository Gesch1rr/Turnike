SELECT 'ortalama ' || round(avg(gecikme), 1) || ' sn, en çok ' || round(max(gecikme), 1) || ' sn'
FROM (
    SELECT extract(epoch FROM updated_at - payment_deadline) AS gecikme
    FROM orders
    WHERE close_reason = 'DEADLINE'
) AS kapanan;
