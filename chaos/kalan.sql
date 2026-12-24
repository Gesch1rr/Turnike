SELECT (SELECT count(*) FROM orders WHERE status IN ('PENDING_PAYMENT', 'REFUND_PENDING'))
     + (SELECT count(*) FROM payment_attempt WHERE status IN ('INITIATED', 'PENDING') AND NOT needs_review)
     + (SELECT count(*) FROM refund WHERE status = 'REQUESTED')
     + (SELECT count(*) FROM outbox_event WHERE published_at IS NULL)
     + (SELECT count(*) FROM seat_hold WHERE status IN ('ACTIVE', 'CHECKED_OUT'));
