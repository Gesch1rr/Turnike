# Backend documentation

This document describes how the Turnike backend works: modules, data model, flows, API, events, scheduled jobs and settings. The [README](../README.md) covers the design decisions, setup and test results. The request and response schemas are in [openapi.json](openapi.json).

- [Modules](#modules)
- [Data model](#data-model)
- [States](#states)
- [Transactions and locks](#transactions-and-locks)
- [Flows](#flows)
- [API](#api)
- [Errors](#errors)
- [Events and queues](#events-and-queues)
- [Scheduled jobs](#scheduled-jobs)
- [Fake payment provider](#fake-payment-provider)
- [Settings](#settings)
- [Health and metrics](#health-and-metrics)

## Modules

The application is a single Spring Boot process. Each module is a package under `com.bilet` with an `api` package that other modules may use and an `internal` package that they may not. The README lists what each module does and which modules it uses.

| Module | Tables | Data access |
| --- | --- | --- |
| `identity` | `app_user`, `refresh_token` | JPA for users, `JdbcClient` for tokens |
| `catalog` | `event` | JPA for editing, `JdbcClient` for status changes |
| `inventory` | `event_seat`, `seat_hold` | `JdbcClient` |
| `order` | `orders`, `order_item` | `JdbcClient` |
| `payment` | `payment_attempt`, `refund`, `psp_webhook` | `JdbcClient` |
| `ticketing` | `ticket` | `JdbcClient` |
| `messaging` | `outbox_event`, `processed_message` | `JdbcClient` |
| `notification`, `common` | none | - |

- A module does not run SQL on the tables of another module.
- When a call in the opposite direction is needed, an event is published instead. For example `order` never calls `payment`; it publishes `order.closed`.

## Data model

Flyway creates the schema from `app/src/main/resources/db/migration`. Amounts are `bigint` kuruş and times are `timestamptz`. These constraints stop wrong data even if the code has a bug:

| Constraint | Prevents |
| --- | --- |
| `uq_seat_hold_live` | Two live holds of one user for the same event |
| `uq_orders_hold` | Two orders from one hold |
| `uq_payment_attempt_open` | Two open payment attempts for one order |
| `uq_payment_attempt_key` | Processing the same payment request twice |
| `uq_refund_attempt` | Refunding one captured payment twice |
| Primary key of `psp_webhook` | Processing the same webhook twice |
| `uq_ticket_live_seat` | Two valid tickets for one seat |
| `ck_event_seat_shape` | A free seat with an owner, a sold seat with an expiry time |
| `ck_orders_paid_attempt` | A paid order without a payment |

## States

| Object | Transitions |
| --- | --- |
| Event | `DRAFT` → `PUBLISHED` → `CANCELLED`. A draft can also be cancelled directly |
| Seat | `AVAILABLE` → `HELD` → `SOLD`. A held seat becomes available again when the hold ends, a sold seat when the order is refunded. `BLOCKED` seats are set in the seat plan and never sold |
| Hold | `ACTIVE` → `CHECKED_OUT` → `CONSUMED`. `ACTIVE` and `CHECKED_OUT` can also end as `RELEASED` or `EXPIRED` |
| Order | `PENDING_PAYMENT` → `PAID`, `EXPIRED` or `CANCELLED`. `PAID` → `REFUND_PENDING` → `REFUNDED` |
| Payment attempt | `INITIATED` → `PENDING` → `CAPTURED`, `DECLINED` or `CANCELLED`. `CAPTURED` overrides every other result and is never overridden |
| Refund | `REQUESTED` → `SUCCEEDED`. After the sixth failure `MANUAL_REVIEW`, from which an administrator can move it back to `REQUESTED` |
| Ticket | `VALID` → `USED`. Both become `VOID` when the event is cancelled; a user can only cancel an order whose tickets are all unused |

## Transactions and locks

- The isolation level is READ COMMITTED. Conditions are checked in the `WHERE` clause of the update, and the number of affected rows is verified.
- Locks are always taken in this order: `orders`, `payment_attempt`, `refund`, `seat_hold`, `event_seat`, `ticket`.
- Rows are locked with `FOR NO KEY UPDATE`. Seats are picked with `NOWAIT`, so a hold request never waits for another one.
- A deadlock (`40P01`) or a lock that cannot be taken (`55P03`) repeats the operation in a new transaction, up to 3 times with a random wait of 20-100 ms. If it still fails, the client gets `SEAT_CONTENDED` for a hold and `BUSY` elsewhere.
- The payment provider, Redis and RabbitMQ are not called while a transaction is open. The e-mail consumer is the only one that talks to the outside inside a transaction: it records the message as processed, sends the e-mail and then commits.
- Database connections are opened with `lock_timeout=2s`, `statement_timeout=5s` and `idle_in_transaction_session_timeout=10s`.

## Flows

### Login and session

1. `POST /auth/login` returns an access token (HS256 JWT, 15 minutes) and sets the refresh token as the `turnike_rt` cookie. The cookie is `HttpOnly`, `SameSite=Strict`, limited to `/api/v1/auth` and valid for 7 days.
2. `POST /auth/refresh` exchanges the cookie for a new access token and a new refresh token. The old refresh token cannot be used again.
3. If a used refresh token comes back more than 10 seconds later, all refresh tokens of the user are revoked. Within those 10 seconds the request is only rejected, because it may come from two browser tabs refreshing together.
4. `POST /auth/logout` revokes the refresh token in the cookie and clears the cookie.

The JWT carries the user id in `sub` and the role (`USER` or `ADMIN`) in `role`. Registration always creates a `USER`.

### Hold: `POST /events/{id}/holds`

1. The seat list must contain 1-10 different ids.
2. The sale times, cached for 1 second, are checked. If the event is not on sale the request ends with `EVENT_NOT_ON_SALE`.
3. The rate limit of 10 requests per 10 seconds per user is applied.
4. The Redis gate is taken for all requested seats with one Lua script. If another user holds any of the keys, the answer is `SEAT_CONTENDED`. If Redis does not answer, this step is skipped.
5. In one transaction:
   1. The event is checked again, this time in the database.
   2. An expired hold of the same user for this event is closed and its seats are released.
   3. The new hold is inserted. If the user already has a live hold with the same seats, that hold is returned with `200`; with different seats the answer is `ACTIVE_HOLD_EXISTS`.
   4. The seat limit per user is checked against the seats already bought.
   5. The seats are locked and marked `HELD`. If any of them is missing, everything is rolled back.
6. If the transaction fails, the gate keys of this user are deleted. If it succeeds they expire after 5 seconds.

### Order: `POST /orders`

1. The hold is locked. If it already has an order, that order is returned with `200`.
2. The hold must be active and unexpired, and the event must still be published. The end of sales is not checked here: a user who got a hold in time can finish the purchase.
3. The seats are bound to the order and no longer expire on their own.
4. The payment deadline is the end of the hold, but at least 5 minutes from now.

### Payment: `POST /orders/{id}/payments`

1. One of the 50 provider slots is taken. If none is free the answer is `PAYMENT_UNAVAILABLE` and nothing is saved.
2. In the first transaction the order is locked and the request is checked. The first matching row applies:

   | Situation | Answer |
   | --- | --- |
   | Same `Idempotency-Key`, same card | The existing attempt: `201` if the result is known, otherwise `202` |
   | Same `Idempotency-Key`, different card | `IDEMPOTENCY_KEY_REUSED` |
   | Order is already paid | `ORDER_ALREADY_PAID` |
   | Order is closed or being refunded | `ORDER_CLOSED` |
   | Payment deadline has passed | `ORDER_EXPIRED` |
   | Event is cancelled | `EVENT_NOT_ON_SALE` |
   | Another attempt is open | `PAYMENT_IN_PROGRESS` |
   | 5 attempts were already made | `TOO_MANY_PAYMENT_ATTEMPTS` |

3. The attempt is saved as `INITIATED` and committed. Then the provider is called, with the attempt id as reference and idempotency key.
4. If the provider answers, the result is applied. If it times out or fails, the client gets the current state of the attempt, normally with `202`, and the result arrives later through the webhook or the reconciliation job.

### Applying a payment result

The provider response, the webhook, the reconciliation job, the deadline job and the `order.closed` consumer all use the same code:

1. The order and then the attempt are locked. If the attempt is already `CAPTURED`, nothing changes.
2. For a captured payment the order is confirmed. The first matching row applies:

   | Situation | Result |
   | --- | --- |
   | Captured amount differs from the order total | Refund `AMOUNT_MISMATCH`, the order does not change |
   | Order is paid, being refunded or refunded | Refund `DUPLICATE_PAYMENT` |
   | Order was closed because the event was cancelled | Refund `EVENT_CANCELLED` |
   | Order is expired or cancelled | Refund `LATE_PAYMENT` |
   | Event is cancelled but the order is still open | The order is closed, refund `EVENT_CANCELLED` |
   | None of these | Seats `SOLD`, order `PAID`, tickets created, `order.paid` written to the outbox |

3. Other results only change an attempt that is still open.

All of this happens in one transaction. If the seats cannot be marked as sold, it is rolled back, and a new transaction records the capture, opens a `SEAT_CONFLICT` refund and cancels the order. This should never happen, so it is logged as an error and counted in `invariant.violation`.

### Webhook: `POST /psp/webhooks`

1. The `Psp-Signature: t=<unix seconds>,v1=<hex>` header is verified. The signature is the HMAC-SHA256 of `<t>.<raw body>`, and the timestamp may differ from the server clock by at most 5 minutes.
2. The event id is saved in `psp_webhook`. An event that was seen before is ignored.
3. The result is applied and the outcome is saved as `APPLIED`, `IGNORED` or `UNKNOWN_REFERENCE`. The answer is `200` in all three cases.

### Payment deadline

`PaymentDeadlineJob` handles orders whose payment deadline has passed:

| Open attempt | Action |
| --- | --- |
| None | The order expires and the seats are released |
| Deadline passed less than 30 seconds ago | Wait |
| 30 seconds to 2 minutes | The payment is cancelled at the provider. If it was captured the order is paid, otherwise it expires. If the provider does not answer, wait |
| More than 2 minutes | The provider is asked once more. If it does not answer, the order expires; a payment that arrives later is refunded |

### Cancellation and refund

- **By the user:** `POST /orders/{id}/cancel` carries the status the client sees in `expectedStatus`. If the order has moved on, the answer is `ORDER_STATE_CHANGED`. An unpaid order is closed. A paid order can be cancelled until 24 hours before the event if no ticket was used: the seats are released, the tickets become void and a refund is requested.
- **By the administrator:** Cancelling an event returns immediately. The `event.cancelled` consumer then closes the unpaid orders and refunds the paid ones, each in its own transaction. If it stops halfway, the message is delivered again and only the remaining orders are processed.
- **Refund:** `RefundJob` sends the refund to the provider. After a failure it waits 1 minute, 5 minutes, 15 minutes, 1 hour and 6 hours between tries. After the sixth failure the refund waits for an administrator. When it succeeds, the order becomes `REFUNDED` and the user gets an e-mail.

### Check-in: `POST /admin/tickets/check-in`

Check-in opens 3 hours before the event. The ticket code is marked as used with a single conditional update, so when two devices scan the same ticket at once only one of them succeeds.

### Live seat map

`GET /events/{id}/seats` returns the whole map with an `ETag`. `GET /events/{id}/seats/stream` is a Server-Sent Events stream that reports the changes:

| Event | Data | What the client does |
| --- | --- | --- |
| `snapshot` | `{"etag": "..."}` | Reads the map again. Sent first, after more than 100 changes, or when the client missed a round |
| `seats` | `{"etag": "...", "changed": [{"id": 1, "available": false}]}` | Updates the listed seats |
| `closed` | `{}` | Stops. Sales have ended or the event was cancelled |

A comment line is sent every 15 seconds to keep the connection open. The server ends each connection after 5 minutes; `EventSource` reconnects on its own.

## API

All addresses start with `/api/v1`. Times are ISO-8601 and amounts are in kuruş. A record that does not exist or belongs to someone else always gives `NOT_FOUND`. The table leaves out the errors that any address can return: `VALIDATION_FAILED`, `UNAUTHENTICATED`, `FORBIDDEN`, `NOT_FOUND` and `BUSY`.

| Address | Access | Success | Specific errors |
| --- | --- | --- | --- |
| `POST /auth/register` | Public | `201` | `EMAIL_TAKEN`, `RATE_LIMITED` |
| `POST /auth/login` | Public | `200` | `BAD_CREDENTIALS`, `RATE_LIMITED` |
| `POST /auth/refresh` | Refresh cookie | `200` | `INVALID_REFRESH_TOKEN`, `RATE_LIMITED` |
| `POST /auth/logout` | Refresh cookie | `204` | `RATE_LIMITED` |
| `GET /events`, `GET /events/{id}` | Public | `200` | |
| `GET /events/{id}/seats` | Public | `200`, `304` | |
| `GET /events/{id}/seats/stream` | Public | `200` | |
| `POST /events/{id}/holds` | User | `201` new, `200` existing | `EVENT_NOT_ON_SALE`, `SEAT_NOT_IN_EVENT`, `SEAT_CONTENDED`, `SEAT_UNAVAILABLE`, `SEAT_LIMIT_EXCEEDED`, `ACTIVE_HOLD_EXISTS`, `RATE_LIMITED` |
| `GET /holds/{id}` | Owner | `200` | |
| `DELETE /holds/{id}` | Owner | `204` | `HOLD_IN_CHECKOUT` |
| `POST /orders` | Owner of the hold | `201` new, `200` existing | `HOLD_EXPIRED`, `EVENT_NOT_ON_SALE` |
| `GET /orders`, `GET /orders/{id}` | Owner | `200` | |
| `POST /orders/{id}/payments` | Owner | `201` result known, `202` waiting | `IDEMPOTENCY_KEY_REQUIRED`, `PAYMENT_UNAVAILABLE` and the errors in the [payment flow](#payment-post-ordersidpayments) |
| `GET /orders/{id}/payments` | Owner | `200` | |
| `POST /orders/{id}/cancel` | Owner | `200` | `ORDER_STATE_CHANGED`, `REFUND_WINDOW_CLOSED`, `TICKET_ALREADY_USED` |
| `GET /orders/{id}/tickets` | Owner | `200`, empty until paid | |
| `POST /psp/webhooks` | HMAC signature | `200` | `BAD_SIGNATURE` |
| `GET /admin/events`, `GET /admin/events/{id}` | Administrator | `200` | |
| `POST /admin/events` | Administrator | `201` | |
| `PUT /admin/events/{id}` | Administrator | `200` | `EVENT_NOT_EDITABLE` |
| `POST /admin/events/{id}/seats` | Administrator | `201` | `SEAT_PLAN_INVALID`, `EVENT_NOT_EDITABLE` |
| `POST /admin/events/{id}/publish` | Administrator | `200` | `EVENT_HAS_NO_SEATS`, `EVENT_NOT_EDITABLE` |
| `POST /admin/events/{id}/cancel` | Administrator | `200` | `EVENT_ALREADY_STARTED` |
| `GET /admin/refunds` | Administrator | `200` | |
| `POST /admin/refunds/{id}/retry` | Administrator | `202` | `REFUND_NOT_RETRYABLE` |
| `POST /admin/tickets/check-in` | Administrator | `200` | `CHECKIN_NOT_OPEN`, `WRONG_EVENT`, `TICKET_VOID`, `TICKET_ALREADY_USED` |

- `GET /events`, `GET /orders` and `GET /admin/events` are paged with `limit` (20 by default, at most 100) and `cursor`. The next cursor is in `nextCursor`.
- `GET /events` lists only published events that have not started.
- An event and its seat plan can only be edited while the event is a draft. Uploading a plan again replaces the previous one.
- `Idempotency-Key` must be 8-64 characters long.

## Errors

Errors are `application/problem+json` (RFC 9457) with an extra `code` field:

```json
{
  "status": 409,
  "title": "Conflict",
  "instance": "/api/v1/events/0b8f.../holds",
  "code": "SEAT_UNAVAILABLE",
  "seatIds": [42]
}
```

| HTTP | Codes |
| --- | --- |
| 400 | `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_REQUIRED` |
| 401 | `UNAUTHENTICATED`, `BAD_CREDENTIALS`, `INVALID_REFRESH_TOKEN`, `BAD_SIGNATURE` |
| 403 | `FORBIDDEN` |
| 404 | `NOT_FOUND` |
| 409 | All other codes: the request conflicts with the current state |
| 422 | `SEAT_NOT_IN_EVENT`, `SEAT_PLAN_INVALID`, `IDEMPOTENCY_KEY_REUSED` |
| 429 | `RATE_LIMITED` |
| 503 | `BUSY`, `PAYMENT_UNAVAILABLE` |

Requests that never reach the application logic get `METHOD_NOT_ALLOWED` (405), `NOT_ACCEPTABLE` (406) or `UNSUPPORTED_MEDIA_TYPE` (415). An unexpected error is `INTERNAL_ERROR` (500).

- `SEAT_CONTENDED`, `RATE_LIMITED`, `BUSY` and `PAYMENT_UNAVAILABLE` carry a `Retry-After` header.
- `BUSY` means that the database could not be reached, no connection was free within 2 seconds or a query took too long.
- Some codes carry extra fields:

| Code | Field |
| --- | --- |
| `VALIDATION_FAILED`, `SEAT_PLAN_INVALID` | `errors[]` with `field` and `message` |
| `ACTIVE_HOLD_EXISTS` | `holdId` |
| `SEAT_UNAVAILABLE` | `seatIds` |
| `ORDER_STATE_CHANGED` | `orderStatus` |
| `TICKET_ALREADY_USED` | `usedAt` |

## Events and queues

Events are written to `outbox_event` in the same transaction as the data and then published to the `bilet.events` topic exchange. An event counts as published only after RabbitMQ confirms it.

| Routing key | Published by | Queue | What the consumer does |
| --- | --- | --- | --- |
| `event.cancelled` | `catalog` | `order.event-cancelled` | Closes or refunds the orders of the event |
| `order.paid` | `order` | `notification.order-paid` | Sends the ticket e-mail |
| `order.closed` | `order` | `payment.order-closed` | Cancels the open payment attempt at the provider |
| `order.refund-requested` | `order` | `payment.refund-requested` | Creates the refund record |
| `payment.refunded` | `payment` | `notification.payment-refunded` | Sends the refund e-mail |

- A message has the fields `id`, `type`, `occurredAt` and `payload`. The payload carries ids, amounts and reasons, never an e-mail address or a ticket code.
- Delivery is at least once. The e-mail consumers skip messages they have already processed; the other consumers have no further effect when a message is repeated.
- A failing message is retried after 1, 5 and 15 seconds and then moves to the queue `<queue>.dlq`. A message that cannot be parsed goes there directly. Messages are moved back by hand from the RabbitMQ management UI.

## Scheduled jobs

All jobs can run on several instances at the same time.

| Job | Runs | What it does |
| --- | --- | --- |
| `HoldExpiryJob` | Every 5 s | Closes expired holds and releases their seats |
| `PaymentDeadlineJob` | Every 10 s | Closes orders whose payment deadline has passed |
| `PaymentReconcileJob` | Every 5 s | Asks the provider about open attempts after 10 s, 30 s, 1, 2, 5 and 10 minutes, then every 10 minutes. After 24 hours the attempt is flagged for review and checked once a day |
| `RefundJob` | Every 10 s | Sends due refunds; creates the refund record if it is still missing after 5 minutes |
| `OutboxPublisher` | Every 500 ms | Publishes waiting events; a failed one is retried after 30 seconds |
| `SeatStreamService` | Every 1 s | Sends seat changes to the open streams |
| `CleanupJob` | 03:20 every night | Deletes published events after 7 days and processed message records after 14 days |
| `RefreshTokenCleanupJob` | 03:30 every night | Deletes expired refresh tokens |

The three payment jobs call the provider in groups of 10. If no call in a group is answered, the provider is not called again in that run.

## Fake payment provider

`fake-psp` is a separate application on port 8090 that behaves like a payment provider. It keeps its records in memory, so they are lost on restart.

| Address | Behaviour |
| --- | --- |
| `POST /psp/v1/payments` | Starts a payment. The same reference returns the first result again |
| `GET /psp/v1/payments/by-reference/{ref}` | Returns the payment or `404` |
| `POST /psp/v1/payments/by-reference/{ref}/cancel` | Cancels a pending payment. For a finished payment it returns the result. An unknown reference is recorded as cancelled |
| `POST /psp/v1/refunds` | Refunds a captured payment. Requires `Idempotency-Key` |
| `GET /psp/v1/test/balance` | Returns the total captured and refunded amounts, for tests |

A webhook that does not get a `2xx` is sent again after 1 s, 5 s, 30 s, 2 minutes and 10 minutes. The card token decides what happens:

| Token | Behaviour |
| --- | --- |
| `tok_ok` | Captured immediately |
| `tok_declined` | Declined with `insufficient_funds` |
| `tok_async_ok` | Pending, captured 2 seconds later |
| `tok_timeout_ok` | Captured, but the response and the webhook are delayed by 10 seconds |
| `tok_timeout_lost` | No response in time and no payment record |
| `tok_no_webhook` | Captured, the webhook is never sent |
| `tok_dup_webhook` | Captured, the webhook is sent more than once |
| `tok_out_of_order` | Captured, the "pending" webhook arrives after the "captured" one |
| `tok_late_ok` | Pending, cannot be cancelled, captured 12 minutes later |
| `tok_wrong_amount` | Captures 1 TRY less than requested |
| `tok_refund_flaky` | Captured, the first 3 refund calls fail |
| `tok_refund_dead` | Captured, every refund call fails |

## Settings

The defaults are in `app/src/main/resources/application.yml`. Every setting can be changed with an environment variable: `app.hold.ttl` becomes `APP_HOLD_TTL`.

These values have no usable default:

| Variable | Meaning |
| --- | --- |
| `JWT_SECRET` | Signing key of the access tokens, at least 32 bytes. The application does not start without it |
| `PSP_WEBHOOK_SECRET` | Shared key for webhook signatures. The application does not start without it |
| `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PASSWORD` | First administrator account. Required only while there is no administrator |

The settings that are changed most often:

| Setting | Default | Meaning |
| --- | --- | --- |
| `app.hold.ttl` | `10m` | How long seats are held |
| `app.hold.max-seats-per-request` | `10` | Seats in one hold request |
| `app.catalog.default-max-seats-per-user` | `6` | Seats per user if the event does not set its own limit |
| `app.order.min-payment-window` | `5m` | Minimum time to pay after the order is opened |
| `app.order.refund-cutoff` | `24h` | How long before the event a user can still cancel a paid order |
| `app.ticketing.checkin-open-before` | `3h` | How long before the event check-in opens |
| `app.payment.psp-base-url` | `http://localhost:8090` | Address of the payment provider |
| `app.payment.psp-read-timeout` | `3s` | How long to wait for the provider |
| `app.payment.max-concurrent-psp-calls` | `50` | Payment requests in progress per instance |
| `app.payment.max-attempts-per-order` | `5` | Payment attempts per order |
| `app.gate.enabled` | `true` | The Redis front gate |
| `app.seat-map.cache-ttl` | `1s` | How long the seat map is cached |
| `app.seat-stream.max-connections` | `5000` | Open seat streams per instance |
| `app.rate-limit.enabled` | `true` | Rate limiting |
| `app.rate-limit.hold` | 10 per `10s` | Hold requests per user |
| `app.rate-limit.login-account` | 5 per `1m` | Logins per IP address and e-mail |
| `app.rate-limit.auth-ip` | 20 per `1m` | All `/auth` requests per IP address |
| `app.auth.jwt.ttl` | `15m` | Lifetime of the access token |
| `app.auth.refresh.ttl` | `7d` | Lifetime of the refresh token |
| `app.auth.refresh.cookie-secure` | `true` | Sends the refresh cookie only over HTTPS. Docker Compose turns it off |
| `app.cors.allowed-origins` | empty | Origins that may call the API from a browser |

The rate limits use the address of the direct connection. Behind a reverse proxy all users share the address of the proxy unless forwarded headers are configured.

CORS allows the methods `GET`, `POST` and `DELETE`, so `PUT /admin/events/{id}` cannot be called from another origin.

## Health and metrics

| Address | Access | Content |
| --- | --- | --- |
| `/actuator/health/liveness` | Public | The process is running |
| `/actuator/health/readiness` | Public | The process accepts requests and the database is reachable |
| `/actuator/metrics` | Administrator | Metrics |

Redis and RabbitMQ are not part of the readiness check, because sales continue without them.

| Metric | Meaning |
| --- | --- |
| `hold.created`, `hold.rejected` | Holds created and rejected, the latter by error code |
| `hold.duration` | Duration of hold requests by outcome |
| `gate.bypassed`, `ratelimit.fallback` | Redis did not answer, the gate was skipped or the local rate limit was used |
| `tx.retry`, `tx.retry.outcome`, `tx.retry.exhausted` | Repeated transactions and how they ended |
| `payment.attempt` | Status changes of payment attempts |
| `refund.created` | Refunds by reason |
| `payment.needs_review`, `refund.manual_review` | Records that need a person to look at them |
| `outbox.pending`, `dlq.depth` | Events waiting to be published, messages in the dead-letter queues |
| `seat.stream.connections` | Open seat streams |
| `job.failed` | Failures by job |
| `invariant.violation` | A state that should never happen. Anything above zero means a bug |
