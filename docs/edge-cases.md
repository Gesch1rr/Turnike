# Edge case catalogue

Every row has an id, and the id never changes. All rows are handled in the code, and each id has at least one test whose name starts with it (`INV_01_...`).

Test column: unit = without Spring, DB = real PostgreSQL, race = threads running at the same time, HTTP = request to an endpoint, E2E = the whole system running, chaos = a component is killed.

## GEN: rules for every module

Every module also tests GEN-10, GEN-11 and GEN-12 for its own endpoints and jobs.

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| GEN-01 | The JVM starts with a Turkish locale, so `"ID".toLowerCase()` gives `ıd` | All upper and lower case conversions use `Locale.ROOT`. The test suite also runs once with `-Duser.language=tr` | unit |
| GEN-02 | The time zone of the server is not UTC | `Instant` in Java, `timestamptz` in the database, ISO-8601 ending in `Z` in JSON. ArchUnit forbids `LocalDateTime` | unit |
| GEN-03 | The clocks of two instances are a few seconds apart | The result stays correct. Every transition is a conditional UPDATE and the number of affected rows is checked | race |
| GEN-04 | `Instant` stores nanoseconds, PostgreSQL stores microseconds | The `Clock` bean rounds to microseconds, so the value read equals the value written | DB |
| GEN-05 | The connection pool is full and no connection is free within 2 seconds, or the database cannot be reached | 503 `BUSY` and `Retry-After: 1`. The stack trace is not exposed | HTTP |
| GEN-06 | Deadlock (40P01) or lock timeout (55P03) | The transaction is repeated at most 3 times with a random wait of 20–100 ms (4 attempts in total), then 503 `BUSY`. The provider call stays outside the retry | DB |
| GEN-07 | A row with a foreign key is inserted while the parent row is locked by another transaction | The insert does not wait, because locks are taken with `FOR NO KEY UPDATE` | race |
| GEN-08 | Malformed JSON, wrong type or missing field | 400 `VALIDATION_FAILED` with the names of the invalid fields. The received value is not logged | HTTP |
| GEN-09 | The request has an unknown extra field | It is ignored. The system keeps working if the provider adds a field to its webhook | HTTP |
| GEN-10 | A user requests a hold, order or ticket of someone else | 404 `NOT_FOUND`. The response does not reveal that the record exists | HTTP |
| GEN-11 | Two instances run the same scheduled job at the same time | Every record is processed once, through a conditional UPDATE or a lock (`SKIP LOCKED`) | race |
| GEN-12 | One of the 50 records taken by a job fails | The other 49 are processed, because every record has its own transaction. The error counter goes up | DB |
| GEN-13 | SIGTERM arrives in the middle of a request | No new requests are accepted, running requests finish within 20 seconds | chaos |
| GEN-14 | The application is killed with `kill -9` | The unfinished transaction is rolled back. The reconciliation job picks up payments that had already reached the provider | chaos |
| GEN-15 | A browser request comes from an origin that is not allowed | No CORS header is returned. If no origin is configured, no request gets one. If the setting contains `*`, the application does not start | HTTP |
| GEN-16 | The API schema setting is off (default) | `/v3/api-docs` and `/swagger-ui.html` return 401, the schema is not exposed | HTTP |
| GEN-17 | An administrator updates an event from another origin | The preflight request allows `PUT` | HTTP |

## AUTH: sign-up and login

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| AUTH-01 | A user registered as `Ali@X.com` signs up as `ali@x.com` | Leading and trailing spaces are removed, the address is lower-cased with `Locale.ROOT`, 409 `EMAIL_TAKEN` | DB |
| AUTH-02 | Two sign-up requests with the same e-mail arrive at once | One gets 201, the other 409. No 500 | race |
| AUTH-03 | The password is longer than 72 bytes; `ş` counts as two bytes | 400. The lower limit is 8 characters, the upper limit is measured in bytes, not characters | unit |
| AUTH-04 | Unknown e-mail or wrong password | Both give the same 401 `BAD_CREDENTIALS` with the same response text | HTTP |
| AUTH-05 | The token expires in the middle of a purchase | The hold and the order belong to the user id, so after logging in again the user continues where they left off | E2E |
| AUTH-06 | The token has a broken signature, has expired, says `alg: none` or carries another `iss` | 401 `UNAUTHENTICATED` | HTTP |
| AUTH-07 | The sign-up request contains `"role": "ADMIN"` | The field is ignored, the account is a USER | HTTP |
| AUTH-08 | More than 5 logins per minute for the same IP and e-mail, or more than 20 logins and sign-ups per minute from the same IP | 429 `RATE_LIMITED` and `Retry-After`. If Redis is down, each instance applies the limit locally and `ratelimit.fallback` goes up | HTTP |
| AUTH-09 | Two instances start for the first time at once and both try to create the first administrator | The account is created once (`ON CONFLICT DO NOTHING`). If an ADMIN exists, the variables are not read. If the e-mail is registered as a USER, the application stops with a clear error | race |
| AUTH-10 | Two tabs refresh with the same refresh token at the same time | One gets 200, the other 401 `INVALID_REFRESH_TOKEN`, sessions are not closed | race |
| AUTH-11 | A rotated refresh token comes back after the grace period (10 s) | 401, all refresh tokens of the user are revoked | HTTP |
| AUTH-12 | The refresh token is expired, revoked, unknown or missing | The same 401 `INVALID_REFRESH_TOKEN` in every case | HTTP |
| AUTH-13 | Logout is called twice or without a cookie | 204. After logout, refreshing with the same cookie gives 401 | HTTP |
| AUTH-14 | Cleanup job | Deletes only expired rows; a revoked row that has not expired stays | DB |

## CAT: events

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| CAT-01 | Sales open after they close, close after the event starts, or the start is in the past | 400 `VALIDATION_FAILED` | HTTP |
| CAT-02 | An event without seats is published | 409 `EVENT_HAS_NO_SEATS`. The check is made by the `PublishGuard` implemented in inventory | DB |
| CAT-03 | The date, prices or seat plan of a published event are changed | 409 `EVENT_NOT_EDITABLE`. In v1 a published event can only be cancelled | HTTP |
| CAT-04 | Two administrators cancel at the same time | Both get 200, `event.cancelled` is written once. Publishing a cancelled event gives 409 `EVENT_NOT_EDITABLE` | race |
| CAT-05 | A DRAFT event is requested from the public endpoint | 404 `NOT_FOUND`. It is visible on the administrator endpoint | HTTP |
| CAT-06 | An event is cancelled at the same moment a payment is confirmed | No PAID order remains: if the confirmation finishes first, the cancellation consumer opens a refund; if the cancellation finishes first, the payment is refunded | race |
| CAT-07 | An event that has started is cancelled | 409 `EVENT_ALREADY_STARTED` | HTTP |
| CAT-08 | A request arrives exactly when sales open or close | The interval is `[open, close)`: the opening moment is included, the closing moment is not. The server clock counts | unit |
| CAT-09 | Events that start at the same time fall on a page boundary | Paging uses `(starts_at, id)`, so no record is skipped or repeated | DB |
| CAT-10 | An event is published while its seat plan is being uploaded | The two operations queue on the event row. The plan is either written before publishing or gets 409 `EVENT_NOT_EDITABLE`; no seats are added after publishing | race |
| CAT-11 | Another administrator publishes the event while it is being edited | The edit locks the event row first. A published event does not go back to DRAFT, and an edit that comes too late gets 409 `EVENT_NOT_EDITABLE` | race |

## INV: seats and holds

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| INV-01 | 1,000 users click on the same seat at once | 1 request gets 201, 999 get 409. No 500. If the gate is off, a request that waits more than 2 seconds for a connection may get 503 `BUSY` | race |
| INV-02 | A requests `[1,2,3]`, B requests `[3,4]` | All or nothing. The loser does not keep a single seat | race |
| INV-03 | A requests `[1,2]`, B requests `[2,1]` | No deadlock, exactly one of them wins in every round. They never both get 409 | race |
| INV-04 | The user double-clicks and two requests ask for the same seats | Both return the same `holdId` (201 and 200). The hold is not extended | race |
| INV-05 | A user with a live hold requests other seats for the same event | 409 `ACTIVE_HOLD_EXISTS` with the existing `holdId` in the body | race |
| INV-06 | The response is lost and the client repeats the request 1 second later | The request passes because the gate key belongs to the same user; 200 with the same hold | HTTP |
| INV-07 | A user whose 4 seats are about to be confirmed requests 3 more at the same moment (limit 6) | The limit is not exceeded in any order: `ACTIVE_HOLD_EXISTS` or `SEAT_LIMIT_EXCEEDED` | race |
| INV-08 | A hold has expired but the cleanup job has not run yet | Another user can take the seat right away. If the cleanup job is running at that moment the request is retried; a free seat does not give 409 | DB |
| INV-09 | The user's own expired hold is still marked ACTIVE | It does not block the new request; it becomes EXPIRED in the same transaction | DB |
| INV-10 | One seat of an old hold has gone to someone else, then the cleanup job processes the old hold | Only seats whose `hold_id` still points to the old hold are released | DB |
| INV-11 | At the moment a hold expires its owner opens an order and someone else requests the same seat | There is one winner: either the order or the new hold. The loser gets 409 | race |
| INV-12 | The first 10 minutes of a hold bound to an order have passed | The seat is not released. Only the order flow releases a seat bound to an order (`hold_expires_at` is NULL) | DB |
| INV-13 | A hold is released twice, or released while bound to an order | The first two requests get 204, the gate key is deleted too, and someone else can take the seat without waiting. If it is bound to an order, 409 `HOLD_IN_CHECKOUT` | HTTP |
| INV-14 | Empty list, repeated id or more than 10 ids | 400 without reaching the database. A list of up to 10 that exceeds the limit of the event gives 409 `SEAT_LIMIT_EXCEEDED` | HTTP |
| INV-15 | The list contains a seat of another event | 422 `SEAT_NOT_IN_EVENT`, the other seats are not taken either | DB |
| INV-16 | Redis is down | The gate is skipped and the database gives the same guarantee. Each Redis command delays the request by at most 100 ms, `gate.bypassed` goes up | chaos |
| INV-17 | The application dies after taking the gate | The key expires after 5 seconds, the seat does not stay locked | DB |
| INV-18 | The gate was taken but the transaction was rolled back because of the seat limit | The key is deleted, the next user does not wait | DB |
| INV-19 | The gate of A expires, B takes the gate, then the cleanup of A runs | A deletes only a key that carries its own value, the key of B stays. If both reach the database, the single winner is chosen there | race |
| INV-20 | The seat map is 1 second old and the user clicks on a taken seat | 409 `SEAT_UNAVAILABLE` with the ids of the unavailable seats. If the seat was taken within the last 5 seconds, the gate stops the request and the answer is 409 `SEAT_CONTENDED` | HTTP |
| INV-21 | 1,000 requests arrive while the map cache is empty | One database query per instance | race |
| INV-22 | Sales close between the hold and the payment | The hold stays valid and the payment can be completed | DB |
| INV-23 | A hold is requested for a cancelled event | 409 `EVENT_NOT_ON_SALE`. A hold written in a race with the cancellation cannot become an order and expires after 10 minutes | race |
| INV-24 | A BLOCKED seat is requested | 409 `SEAT_UNAVAILABLE` | DB |
| INV-25 | The seat plan contains the same seat twice or a seat with price 0 | 422 `SEAT_PLAN_INVALID` with a list of the invalid rows, no seat is written | DB |
| INV-26 | A plan with 20,000 seats is uploaded | Inserted in bulk, in one transaction, in under 10 seconds | DB |
| INV-27 | A user sends more than 10 hold requests in 10 seconds | 429 `RATE_LIMITED` | HTTP |
| INV-28 | The clock on the user's device is wrong | The response contains `remainingSeconds` next to `expiresAt`, and the countdown uses it | HTTP |
| INV-29 | A seat plan is uploaded to a DRAFT event a second time | The new plan replaces the old one, no 500 | DB |
| INV-30 | The client requests the map again with the tag of the map it has (`If-None-Match`) | 304 with an empty body if the map has not changed, otherwise 200 with a new tag | HTTP |
| INV-31 | The client requesting the map does not accept gzip or sends `gzip;q=0` | Plain JSON is returned without `Content-Encoding` | HTTP |
| INV-32 | A hold is requested before sales open | 409 `EVENT_NOT_ON_SALE`. No gate key is written and no transaction is opened. Even with a filled cache, requests are accepted from the moment sales open | HTTP |
| INV-33 | A seat is taken or a hold expires while the map is open | A connected client gets a `seats` event within 2 seconds | HTTP |
| INV-34 | The event is cancelled while a stream is open | `closed` is sent and the connection ends | HTTP |
| INV-35 | The limit of open streams on the instance is reached | 503 `BUSY`; a client that disconnects frees a place | HTTP |
| INV-36 | One client does not read its data | The others get their events without delay | HTTP |

## ORD: orders

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| ORD-01 | 8 order requests with the same `holdId` arrive at once | One order is created and all of them return the same `orderId` | race |
| ORD-02 | An order is opened with an expired or released hold | 409 `HOLD_EXPIRED` | DB |
| ORD-03 | An order is opened 10 seconds before the hold ends | The payment deadline is `max(end of hold, now + 5 min)`. It is extended only once | unit |
| ORD-04 | Order total | `order_item` copies the price and the seat label, the total is the sum of the rows. It is added up with `Math.addExact` | unit |
| ORD-05 | A request repeats a `holdId` whose order is already closed | No new order is opened, the existing order is returned with its latest status | DB |
| ORD-06 | The user cancels while waiting for the payment, and the provider has an open attempt | The seat is released at once, and `order.closed` cancels the attempt at the provider. If the amount is captured anyway, a `LATE_PAYMENT` refund is opened | E2E |
| ORD-07 | The payment is confirmed while the user presses cancel | The request carries `expectedStatus`. If the status has changed, 409 `ORDER_STATE_CHANGED` with the current status; a paid order is not refunded by mistake. Any value other than PENDING_PAYMENT and PAID gives 400 | race |
| ORD-08 | A paid order is cancelled exactly 24 hours before the event | 409 `REFUND_WINDOW_CLOSED`. Cancelling requires `now < start - 24 hours` | unit |
| ORD-09 | A paid order is cancelled twice | The second request gets 200 and the same status. One refund is created | race |
| ORD-10 | A cancelled seat is sold to someone else right away | The old ticket is VOID, the new ticket is VALID | DB |
| ORD-11 | The application dies while processing 5,000 orders of a cancelled event | The message is delivered again, processed orders are skipped, the rest are completed | chaos |
| ORD-12 | An order is waiting for payment when the event is cancelled | The order becomes CANCELLED. A capture that arrives later is refunded with `EVENT_CANCELLED` | DB |
| ORD-13 | During confirmation the number of seats to sell does not match, or the live ticket constraint fails | The transaction is rolled back. A separate transaction opens a `SEAT_CONFLICT` refund and the order becomes CANCELLED, with an ERROR log and `invariant.violation` | DB |
| ORD-14 | The deadline passes at the same moment as the confirmation | The lock on the order row puts them in sequence. If EXPIRED wins, the payment is refunded; if PAID wins, the deadline job leaves the order alone | race |
| ORD-15 | Some tickets were already scanned when the event is cancelled | USED tickets also become VOID, all orders are refunded | DB |
| ORD-16 | One order fails every time while an event is being cancelled | The other orders are processed, the error is thrown again at the end, the message is delivered again | DB |

## TIC: tickets

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| TIC-01 | The confirmation is called twice for the same payment | One ticket per order row | DB |
| TIC-02 | Someone tries to guess a ticket code | 128 bits from `SecureRandom`, Base32, 26 characters. The code is not logged and not carried in a URL | unit |
| TIC-03 | The same ticket is scanned at 20 doors at once | 1 door gets 200, 19 get 409 `TICKET_ALREADY_USED` with the time of the first scan | race |
| TIC-04 | A cancelled ticket or a ticket of another event is scanned | 409 `TICKET_VOID` or `WRONG_EVENT` | HTTP |
| TIC-05 | A ticket is scanned more than 3 hours before the event | 409 `CHECKIN_NOT_OPEN` | unit |
| TIC-06 | The user requests a refund while the ticket is being scanned | The two periods do not overlap: refunds close 24 hours before the event, check-in opens 3 hours before it | unit |
| TIC-07 | The tickets of an unpaid order are requested | 200 and an empty list | HTTP |

## PAY: payments and refunds

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| PAY-01 | The pay button is double-clicked with the same `Idempotency-Key` | One attempt, one record at the provider, both requests return the same `attemptId`. A second request that arrives while the first is running may see 202 | race |
| PAY-02 | A second payment with a different key arrives while an attempt is open | 409 `PAYMENT_IN_PROGRESS` | race |
| PAY-03 | The same key comes with a different card; there is no key; the key is not 8–64 characters long | 422 `IDEMPOTENCY_KEY_REUSED`; 400 `IDEMPOTENCY_KEY_REQUIRED`; 400 `VALIDATION_FAILED` | HTTP |
| PAY-04 | The provider captures the amount but the response times out | The client gets 202, the attempt stays INITIATED. The webhook or the reconciliation makes the order PAID | E2E |
| PAY-05 | The provider never received the request | After 30 seconds the reconciliation cancels by reference, the provider records the cancellation, and the attempt becomes CANCELLED. A request that arrives late can no longer capture the amount | DB |
| PAY-06 | The application dies after saving the attempt and before calling the provider | Same path as PAY-05 | chaos |
| PAY-07 | The application gets the provider's response and dies before saving it | The reconciliation reads the result from the provider and confirms the order | chaos |
| PAY-08 | The webhook arrives before the HTTP response | The attempt is found by `merchantReference` and processed. The response that comes later does not change the status, but fills in a decline reason that the webhook did not have | DB |
| PAY-09 | The same webhook arrives 20 times at once | It is processed once, all get 200 | race |
| PAY-10 | The same capture arrives again with a different `eventId` | The attempt is already CAPTURED, the outcome is IGNORED | DB |
| PAY-11 | A late PENDING or DECLINED arrives after CAPTURED | The status does not go back | unit |
| PAY-12 | The signature is wrong, the body was changed or the timestamp is more than 5 minutes old | 401 `BAD_SIGNATURE`, nothing is saved. The signature is verified over the raw body with a constant-time comparison | HTTP |
| PAY-13 | Unknown `merchantReference` | 200 and an `UNKNOWN_REFERENCE` record. No error is returned, so the provider does not retry forever | HTTP |
| PAY-14 | The card is declined | The attempt is DECLINED, the order stays open and the user tries another card. At most 5 attempts per order, then 409 `TOO_MANY_PAYMENT_ATTEMPTS` | HTTP |
| PAY-15 | A payment arrives after the order has expired | `LATE_PAYMENT` refund. The system does not try to get the seat back | DB |
| PAY-16 | Both the first attempt, which was considered cancelled, and the second attempt capture the amount | The first one processed pays for the order, the other is refunded with `DUPLICATE_PAYMENT` | DB |
| PAY-17 | The captured amount differs from the order | It is not confirmed; an `AMOUNT_MISMATCH` refund for the captured amount and an ERROR log. The order stays open until its deadline | DB |
| PAY-18 | An open payment attempt exists when the deadline passes | The job waits 30 seconds, then tries to cancel at the provider. If the provider says "captured" the order is PAID, if it says "cancelled" the order is EXPIRED | DB |
| PAY-19 | The deadline has passed, an attempt is open and the provider does not answer | 2 minutes after the deadline the order becomes EXPIRED and the seat is released. The attempt stays open and reconciliation continues. If none of the first 10 calls is answered, the provider is not asked about the rest, so the run does not get longer even with hundreds of orders waiting | DB |
| PAY-20 | A capture arrives after the deadline while the order is still PENDING_PAYMENT | It is accepted, because the seats still belong to the user | DB |
| PAY-21 | A new payment is tried after the deadline | 409 `ORDER_EXPIRED`. Once the job has closed the order, 409 `ORDER_CLOSED` | HTTP |
| PAY-22 | The provider is completely down and 50 requests are already waiting | The 51st request gets 503 `PAYMENT_UNAVAILABLE`, no attempt is saved | HTTP |
| PAY-23 | A request to the provider takes 3 seconds | No database connection is held during that time | DB |
| PAY-24 | The refund call fails | It is retried after 1, 5 and 15 minutes, 1 hour and 6 hours. While the provider is down, waiting refunds do not use up their tries. The 6th failure gives `MANUAL_REVIEW`. The administrator endpoint resets `try_count` and starts again | unit |
| PAY-25 | The refund is made at the provider but the response is lost | It is repeated with the same `Idempotency-Key`, the provider does not refund twice | DB |
| PAY-26 | The `order.refund-requested` message arrives twice | One refund, thanks to `UNIQUE(attempt_id)` | DB |
| PAY-27 | CAPTURED arrives for an attempt already marked DECLINED or CANCELLED | CAPTURED wins. If the order is still waiting it is confirmed, otherwise the payment is refunded | DB |
| PAY-28 | Card token | It is not written to logs, the database or error messages. Only its SHA-256 hash is stored | unit |
| PAY-29 | The refund request consumer runs at the same time as a late webhook of the same payment | No deadlock: both lock the order row first | race |
| PAY-30 | An attempt has no result for 24 hours | It is marked `needs_review`, the metric goes up, and it is checked only once a day | DB |
| PAY-31 | The `order.refund-requested` message is lost or ends up in the dead-letter queue | `RefundJob` creates the record itself for a REFUND_PENDING order that has had no refund record for 5 minutes. All orders are scanned even if hundreds are waiting for their refund. If the message arrives later, no second refund is created | DB |
| PAY-32 | The last retry of a webhook arrives 12 minutes after the first one | The provider signs every try with a new timestamp, so the request is accepted | HTTP |
| PAY-33 | The customer pays in time, but the application is down for 3 minutes before it gets the response | After the restart the deadline job asks the provider first, even if it runs before the reconciliation. The order becomes PAID and the seat is not lost | DB |

## MSG: messaging

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| MSG-01 | An order is confirmed while RabbitMQ is down | The confirmation succeeds. The event waits in the outbox and is sent when the broker is back | chaos |
| MSG-02 | The business transaction is rolled back | The event is never published | DB |
| MSG-03 | The message was published but the application died before writing `published_at` | It is published again after 30 seconds, the consumers are not affected | DB |
| MSG-04 | Two consumers get the same message at the same time | A conditional UPDATE stops the second one in consumers that change state, `processed_message` does so for e-mails | race |
| MSG-05 | Messages arrive out of order | The consumer reads the current state from the database and treats the message only as a trigger | DB |
| MSG-06 | Unreadable body or unknown `type` | It is not retried and goes straight to the dead-letter queue | DB |
| MSG-07 | A consumer gets a temporary error | 3 retries after 1, 5 and 15 seconds, then the dead-letter queue. `dlq.depth` metric | DB |
| MSG-08 | One record in the outbox keeps failing | The other records keep flowing, the failing one is postponed with `next_try_at` | DB |
| MSG-09 | No queue exists for the routing key | The broker returns the message, the record does not count as published | DB |
| MSG-10 | The outbox grows | Published records are deleted after 7 days and `processed_message` records after 14 days, in batches of 1,000 | DB |

## NOT: e-mail

| ID | Situation | Expected behaviour | Test |
| --- | --- | --- | --- |
| NOT-01 | SMTP is down | The order stays PAID. The message is retried and then goes to the dead-letter queue | chaos |
| NOT-02 | The e-mail was sent but the application died before the acknowledgement was written | A second e-mail may be sent. This risk is accepted; it is better than not sending the e-mail at all | DB |
| NOT-03 | The order was refunded while the ticket e-mail was waiting | If the current status is not PAID, the ticket e-mail is not sent | DB |
| NOT-04 | The event name contains `<script>` or Turkish characters | HTML is escaped, the subject and the body are sent as UTF-8 | unit |
| NOT-05 | The SMTP server accepts the connection but does not answer | It times out after 3 seconds. The database connection does not hit the 10-second limit, and the same e-mail is not sent over and over | DB |

## Invariants

`invariants.sql` checks fourteen rules with a single query. It must return no rows; every row returned is a violation. It runs after every DB, race and end-to-end test, and can also be called while the system is under load. In tests the `:now` parameter comes from the Clock bean.

| Rule | What a returned row means |
| --- | --- |
| K01 | A seat has more than one valid ticket, that is, it was sold twice |
| K02 | A sold seat has no ticket or no paid order |
| K03 | The seat of a valid ticket is not SOLD or its order is not PAID |
| K04 | A PAID order has no payment, a payment with a different amount, or a refund |
| K05 | A captured payment is neither tied to an order nor being refunded |
| K06 | A HELD seat has no live hold |
| K07 | The number of seats in an order differs from its hold |
| K08 | A closed order still holds seats |
| K09 | The seat limit per user is exceeded |
| K10 | The order total does not equal the sum of its rows |
| K11 | The books do not balance: captures do not equal the total of paid orders and refunds |
| K12 | A refund request was lost: a REFUND_PENDING order has been waiting for a refund record for 10 minutes |
| K13 | An order whose payment deadline passed more than 5 minutes ago is still PENDING_PAYMENT and its seats are stuck |
| K14 | The event was cancelled more than 5 minutes ago and one of its orders is still PAID |
