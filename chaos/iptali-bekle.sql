SET statement_timeout = '60s';
SET bilet.etkinlik = :'etkinlik';
SET bilet.esik = :'esik';
DO $$
BEGIN
    WHILE (SELECT count(*) FROM orders
           WHERE event_id = current_setting('bilet.etkinlik')::uuid
             AND status IN ('REFUND_PENDING', 'REFUNDED')) <= current_setting('bilet.esik')::int LOOP
        PERFORM pg_sleep(0.02);
    END LOOP;
END
$$;
