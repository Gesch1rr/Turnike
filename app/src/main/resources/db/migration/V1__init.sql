CREATE TABLE app_user (
    id            uuid        PRIMARY KEY,
    email         text        NOT NULL,
    password_hash text        NOT NULL,
    role          text        NOT NULL DEFAULT 'USER',
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_app_user_email  UNIQUE (email),
    CONSTRAINT ck_app_user_email  CHECK (email = lower(email COLLATE "C") AND email = btrim(email)),
    CONSTRAINT ck_app_user_role   CHECK (role IN ('USER', 'ADMIN'))
);

CREATE TABLE event (
    id                 uuid        PRIMARY KEY,
    name               text        NOT NULL,
    venue_name         text        NOT NULL,
    starts_at          timestamptz NOT NULL,
    sales_open_at      timestamptz NOT NULL,
    sales_close_at     timestamptz NOT NULL,
    max_seats_per_user int         NOT NULL DEFAULT 6,
    status             text        NOT NULL DEFAULT 'DRAFT',
    created_at         timestamptz NOT NULL DEFAULT now(),
    published_at       timestamptz,
    cancelled_at       timestamptz,
    CONSTRAINT ck_event_name   CHECK (length(name) BETWEEN 1 AND 200),
    CONSTRAINT ck_event_window CHECK (sales_open_at < sales_close_at AND sales_close_at <= starts_at),
    CONSTRAINT ck_event_limit  CHECK (max_seats_per_user BETWEEN 1 AND 10),
    CONSTRAINT ck_event_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'CANCELLED'))
);
CREATE INDEX ix_event_listing ON event (starts_at, id) WHERE status = 'PUBLISHED';

CREATE TABLE seat_hold (
    id         uuid        PRIMARY KEY,
    event_id   uuid        NOT NULL REFERENCES event (id),
    user_id    uuid        NOT NULL REFERENCES app_user (id),
    seat_count int         NOT NULL,
    status     text        NOT NULL DEFAULT 'ACTIVE',
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_seat_hold_count  CHECK (seat_count > 0),
    CONSTRAINT ck_seat_hold_status CHECK (status IN ('ACTIVE', 'CHECKED_OUT', 'CONSUMED', 'RELEASED', 'EXPIRED'))
);
CREATE UNIQUE INDEX uq_seat_hold_live ON seat_hold (user_id, event_id) WHERE status IN ('ACTIVE', 'CHECKED_OUT');
CREATE INDEX ix_seat_hold_expiry ON seat_hold (expires_at) WHERE status = 'ACTIVE';

CREATE TABLE event_seat (
    id              bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id        uuid        NOT NULL REFERENCES event (id),
    section         text        NOT NULL,
    row_label       text        NOT NULL,
    seat_number     int         NOT NULL,
    price_minor     bigint      NOT NULL,
    status          text        NOT NULL DEFAULT 'AVAILABLE',
    hold_id         uuid        REFERENCES seat_hold (id),
    owner_user_id   uuid        REFERENCES app_user (id),
    hold_expires_at timestamptz,            -- NULL + HELD = siparişe bağlı, süreyle düşmez
    CONSTRAINT uq_event_seat_position UNIQUE (event_id, section, row_label, seat_number),
    CONSTRAINT ck_event_seat_number   CHECK (seat_number > 0),
    CONSTRAINT ck_event_seat_price    CHECK (price_minor > 0),
    CONSTRAINT ck_event_seat_status   CHECK (status IN ('AVAILABLE', 'HELD', 'SOLD', 'BLOCKED')),
    CONSTRAINT ck_event_seat_shape    CHECK (
        (status IN ('AVAILABLE', 'BLOCKED')
            AND hold_id IS NULL AND owner_user_id IS NULL AND hold_expires_at IS NULL)
     OR (status = 'HELD' AND hold_id IS NOT NULL AND owner_user_id IS NOT NULL)
     OR (status = 'SOLD' AND hold_id IS NOT NULL AND owner_user_id IS NOT NULL AND hold_expires_at IS NULL)
    )
);
CREATE INDEX ix_event_seat_hold  ON event_seat (hold_id) WHERE hold_id IS NOT NULL;
CREATE INDEX ix_event_seat_owner ON event_seat (event_id, owner_user_id) WHERE owner_user_id IS NOT NULL;

CREATE TABLE orders (
    id               uuid        PRIMARY KEY,
    user_id          uuid        NOT NULL REFERENCES app_user (id),
    event_id         uuid        NOT NULL REFERENCES event (id),
    hold_id          uuid        NOT NULL REFERENCES seat_hold (id),
    status           text        NOT NULL DEFAULT 'PENDING_PAYMENT',
    total_minor      bigint      NOT NULL,
    currency         text        NOT NULL DEFAULT 'TRY',
    payment_deadline timestamptz NOT NULL,
    paid_attempt_id  uuid,
    close_reason     text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_orders_hold         UNIQUE (hold_id),
    CONSTRAINT ck_orders_total        CHECK (total_minor > 0),
    CONSTRAINT ck_orders_currency     CHECK (currency = 'TRY'),
    CONSTRAINT ck_orders_status       CHECK (status IN
        ('PENDING_PAYMENT', 'PAID', 'EXPIRED', 'CANCELLED', 'REFUND_PENDING', 'REFUNDED')),
    CONSTRAINT ck_orders_close_reason CHECK (close_reason IS NULL OR close_reason IN
        ('DEADLINE', 'USER_CANCELLED', 'EVENT_CANCELLED', 'SEAT_CONFLICT')),
    CONSTRAINT ck_orders_paid_attempt CHECK (
        (status IN ('PAID', 'REFUND_PENDING', 'REFUNDED')) = (paid_attempt_id IS NOT NULL))
);
CREATE INDEX ix_orders_deadline ON orders (payment_deadline) WHERE status = 'PENDING_PAYMENT';
CREATE INDEX ix_orders_user     ON orders (user_id, created_at DESC, id);
CREATE INDEX ix_orders_event    ON orders (event_id, id) WHERE status IN ('PENDING_PAYMENT', 'PAID');
CREATE INDEX ix_orders_refund   ON orders (id)           WHERE status = 'REFUND_PENDING';

CREATE TABLE order_item (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id      uuid   NOT NULL REFERENCES orders (id),
    event_seat_id bigint NOT NULL REFERENCES event_seat (id),
    seat_label    text   NOT NULL,
    price_minor   bigint NOT NULL,
    CONSTRAINT uq_order_item_seat  UNIQUE (order_id, event_seat_id),
    CONSTRAINT ck_order_item_price CHECK (price_minor > 0)
);
CREATE INDEX ix_order_item_seat ON order_item (event_seat_id);

CREATE TABLE ticket (
    id            uuid        PRIMARY KEY,
    order_id      uuid        NOT NULL REFERENCES orders (id),
    order_item_id bigint      NOT NULL REFERENCES order_item (id),
    event_id      uuid        NOT NULL REFERENCES event (id),
    event_seat_id bigint      NOT NULL REFERENCES event_seat (id),
    seat_label    text        NOT NULL,
    code          text        NOT NULL,
    status        text        NOT NULL DEFAULT 'VALID',
    issued_at     timestamptz NOT NULL DEFAULT now(),
    used_at       timestamptz,
    voided_at     timestamptz,
    CONSTRAINT uq_ticket_order_item UNIQUE (order_item_id),
    CONSTRAINT uq_ticket_code       UNIQUE (code),
    CONSTRAINT ck_ticket_status     CHECK (status IN ('VALID', 'USED', 'VOID')),
    CONSTRAINT ck_ticket_used       CHECK (status <> 'USED' OR used_at IS NOT NULL),
    CONSTRAINT ck_ticket_void       CHECK ((status = 'VOID') = (voided_at IS NOT NULL))
);
CREATE UNIQUE INDEX uq_ticket_live_seat ON ticket (event_seat_id) WHERE status IN ('VALID', 'USED');
CREATE INDEX ix_ticket_order ON ticket (order_id);

CREATE TABLE payment_attempt (
    id             uuid        PRIMARY KEY,
    order_id       uuid        NOT NULL REFERENCES orders (id),
    client_key     text        NOT NULL,
    request_hash   text        NOT NULL,
    status         text        NOT NULL DEFAULT 'INITIATED',
    amount_minor   bigint      NOT NULL,
    captured_minor bigint,
    psp_payment_id text,
    decline_code   text,
    check_count    int         NOT NULL DEFAULT 0,
    next_check_at  timestamptz NOT NULL,
    needs_review   boolean     NOT NULL DEFAULT false,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_payment_attempt_key      UNIQUE (order_id, client_key),
    CONSTRAINT ck_payment_attempt_key      CHECK (length(client_key) BETWEEN 8 AND 64),
    CONSTRAINT ck_payment_attempt_amount   CHECK (amount_minor > 0),
    CONSTRAINT ck_payment_attempt_status   CHECK (status IN
        ('INITIATED', 'PENDING', 'CAPTURED', 'DECLINED', 'CANCELLED')),
    CONSTRAINT ck_payment_attempt_captured CHECK ((status = 'CAPTURED') = (captured_minor IS NOT NULL))
);
CREATE UNIQUE INDEX uq_payment_attempt_open ON payment_attempt (order_id) WHERE status IN ('INITIATED', 'PENDING');
CREATE UNIQUE INDEX uq_payment_attempt_psp  ON payment_attempt (psp_payment_id) WHERE psp_payment_id IS NOT NULL;
CREATE INDEX ix_payment_attempt_check ON payment_attempt (next_check_at) WHERE status IN ('INITIATED', 'PENDING');

ALTER TABLE orders ADD CONSTRAINT fk_orders_paid_attempt
    FOREIGN KEY (paid_attempt_id) REFERENCES payment_attempt (id);

CREATE TABLE refund (
    id            uuid        PRIMARY KEY,
    attempt_id    uuid        NOT NULL REFERENCES payment_attempt (id),
    order_id      uuid        NOT NULL REFERENCES orders (id),
    reason        text        NOT NULL,
    amount_minor  bigint      NOT NULL,
    status        text        NOT NULL DEFAULT 'REQUESTED',
    psp_refund_id text,
    try_count     int         NOT NULL DEFAULT 0,
    next_try_at   timestamptz NOT NULL,
    last_error    text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_refund_attempt UNIQUE (attempt_id),
    CONSTRAINT ck_refund_amount  CHECK (amount_minor > 0),
    CONSTRAINT ck_refund_reason  CHECK (reason IN ('USER_CANCELLED', 'EVENT_CANCELLED', 'LATE_PAYMENT',
        'DUPLICATE_PAYMENT', 'AMOUNT_MISMATCH', 'SEAT_CONFLICT')),
    CONSTRAINT ck_refund_status  CHECK (status IN ('REQUESTED', 'SUCCEEDED', 'MANUAL_REVIEW'))
);
CREATE INDEX ix_refund_due ON refund (next_try_at) WHERE status = 'REQUESTED';

CREATE TABLE psp_webhook (
    psp_event_id       text        PRIMARY KEY,
    type               text        NOT NULL,
    merchant_reference text        NOT NULL,
    payload            jsonb       NOT NULL,
    outcome            text        NOT NULL,
    received_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_psp_webhook_outcome CHECK (outcome IN ('APPLIED', 'IGNORED', 'UNKNOWN_REFERENCE'))
);

CREATE TABLE outbox_event (
    id           uuid        PRIMARY KEY,
    type         text        NOT NULL,
    aggregate_id uuid        NOT NULL,
    payload      jsonb       NOT NULL,
    occurred_at  timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    try_count    int         NOT NULL DEFAULT 0,
    next_try_at  timestamptz NOT NULL,
    last_error   text
);
CREATE INDEX ix_outbox_due     ON outbox_event (next_try_at)  WHERE published_at IS NULL;
CREATE INDEX ix_outbox_cleanup ON outbox_event (published_at) WHERE published_at IS NOT NULL;

CREATE TABLE processed_message (
    consumer     text        NOT NULL,
    message_id   uuid        NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);
CREATE INDEX ix_processed_message_cleanup ON processed_message (processed_at);
