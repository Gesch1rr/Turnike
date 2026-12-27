# Turnike

[![CI](https://github.com/Gesch1rr/Turnike/actions/workflows/ci.yml/badge.svg)](https://github.com/Gesch1rr/Turnike/actions/workflows/ci.yml)
[![End to end](https://github.com/Gesch1rr/Turnike/actions/workflows/e2e.yml/badge.svg)](https://github.com/Gesch1rr/Turnike/actions/workflows/e2e.yml)

Turnike is a ticketing backend for events with numbered seats. A user picks seats on the map, the seats are held for 10 minutes, and once the payment is captured the tickets are sent by e-mail and scanned at the door.

The project focuses on two questions: How is a seat sold only once when thousands of people click on it at the same time? How is no money lost when the payment provider does not answer or the server dies in the middle of an operation? It is a portfolio project, built as a modular monolith with Spring Boot.

Flows, API errors, events, jobs and settings are described in the [backend documentation](docs/backend.md).

## Highlights

- **No double selling.** When 1,000 users request the same seat at once, 1 user gets the seat and 999 users get a `409`.
- **No lost payments.** Every captured amount ends up in either a paid order or a refund.
- **Survives failures.** PostgreSQL, Redis, RabbitMQ, the payment provider, the mail server and the application itself were stopped, killed or frozen under load. All nine chaos scenarios passed the data consistency checks.
- **Stable under sustained load.** In 30 minutes of steady load 22,708 orders were paid and memory usage did not change.
- **Guarded by tests.** There are 72 unit, 282 integration and 13 end-to-end tests. The 149 cases handled are listed one by one.

## Architecture

```mermaid
flowchart LR
    User([User]) --> App[Turnike]
    App -->|seats, orders, payments, outbox| PG[(PostgreSQL)]
    App -->|front gate, rate limit| Redis[(Redis)]
    App <-->|events| MQ[(RabbitMQ)]
    App <-->|captures, refunds, webhook| PSP[Payment provider]
    App -->|ticket e-mail| Mail[Mail server]
```

A purchase goes through these steps:

```mermaid
sequenceDiagram
    actor U as User
    participant T as Turnike
    participant DB as PostgreSQL
    participant P as Payment provider
    participant Q as RabbitMQ
    U->>T: Picks seats
    T->>DB: Holds the seats for 10 minutes
    U->>T: Opens an order and pays
    T->>DB: Saves the payment attempt
    T->>P: Requests the capture
    P-->>T: Result
    T->>DB: One transaction: order paid, seats sold, tickets and event written
    T-->>U: Payment confirmation
    T->>Q: Publishes the event
    Q->>T: Ticket e-mail is sent
```

Modules are the packages under `com.bilet`. Each module exposes only its `api` package.

| Module | Responsibility | Modules it uses |
| --- | --- | --- |
| `identity` | Sign-up, login, session refresh | - |
| `catalog` | Creating, publishing and cancelling events | `messaging` |
| `inventory` | Seat plan, seat map, holds | `catalog` |
| `order` | Orders, confirmation, cancellation | `messaging`, `catalog`, `inventory`, `ticketing` |
| `payment` | Payments, webhook, reconciliation, refunds | `messaging`, `order` |
| `ticketing` | Issuing tickets, check-in at the door | `catalog` |
| `notification` | Ticket and refund e-mails | `messaging`, `identity`, `catalog`, `order`, `ticketing`, `payment` |
| `messaging` | Outbox, queues, processed message records | - |
| `common` | Error model, security, rate limiting | - |

Every module may also use `common`. ArchUnit tests enforce this table: a forbidden dependency or a cycle breaks the build. `fake-psp` in this repository is a separate application that imitates the payment provider.

## Design decisions

1. **The database decides who owns a seat.** A hold locks the seat rows in id order with `FOR NO KEY UPDATE NOWAIT` and updates them in the same query. If even one of the requested seats cannot be taken, the whole operation is rolled back. A partial unique index also prevents a second valid ticket for the same seat.

2. **Redis is only a front gate.** Most requests competing for a seat are rejected by a Lua script before they reach the database. In the 1,000-user test this cut the number of database transactions by 29%. If Redis goes down the gate is skipped, and sales continue because correctness lives in PostgreSQL. Meanwhile each application instance enforces the rate limit in its own memory.

3. **An event that is not on sale is rejected first.** A hold request that arrives before sales open never reaches Redis or a transaction; it gets a `409` based on the sale times, which are cached for 1 second. The cache holds the times, not the decision, so sales open exactly on time. The final check is still made inside the transaction.

4. **The payment provider is called outside the transaction.** The payment attempt is saved first, then the provider is called, so a slow provider does not hold database connections. If the reply is lost, the result is learned from the webhook or the reconciliation job. Whichever way the result arrives, the same code processes it.

5. **A repeated payment request does not charge twice.** The `Idempotency-Key` header is required. A request with the same key gets the result of the existing attempt. An order can have only one open payment attempt at a time.

6. **A payment without an owner is refunded.** If a payment arrives for an order that has expired, was cancelled or is already paid, or if the amount does not match, a refund is recorded in the same transaction. Failed refunds are retried at increasing intervals, and if they still fail they are left for an administrator to review.

7. **Events are written together with the data.** Events go into a transactional outbox table and are forwarded to RabbitMQ from there, so they are not lost while RabbitMQ is down. Consumers store the id of each message they process and skip duplicates. A message that still fails after three retries moves to a dead-letter queue.

8. **The lock order is the same everywhere.** Order, payment attempt, refund, hold, seat and ticket are always locked in this order. If a deadlock or lock timeout happens anyway, the operation is repeated in a new transaction.

9. **The seat map is cached as ready-made JSON.** The map is the same for everyone, so it is not rebuilt on every request; it stays in the cache for 1 second. Gzip makes a 5,000-seat map about 15 times smaller, and if the map has not changed the client only gets a `304` thanks to the `ETag`. Switching to ready-made JSON cut the hold p95 at the opening of sales from 4.0 seconds to 1.5 seconds. With gzip and the `ETag`, 2,000 users refreshing the map every second received 0.6 GB instead of 52.6 GB.

10. **Seat changes are pushed to clients right away.** Open maps are updated with Server-Sent Events. Once a second each application instance takes the map of every watched event from the cache, compares it with the previous one and sends only the difference. More viewers do not mean more database queries. A slow client does not hold up the others; after missing a round it is told to read the map again.

11. **A session runs on a short-lived token and a rotating cookie.** The access token is valid for 15 minutes. The refresh token lasts 7 days, travels in an `HttpOnly` cookie, is stored in the database only as a hash and changes on every refresh. If a used refresh token comes back after more than 10 seconds it is treated as stolen, and all sessions of the user are closed.

12. **Errors use the ProblemDetail format.** Responses are RFC 9457 JSON and contain a stable `code` field such as `SEAT_UNAVAILABLE` or `HOLD_EXPIRED`. Amounts are stored as `long` values in kuruş, the minor unit of the Turkish lira.

## Running locally

Only Docker is required.

```bash
cp .env.example .env
docker compose up -d --build --wait
```

| Address | Content |
| --- | --- |
| http://localhost:8080/api/v1/events | API (event list) |
| http://localhost:8080/swagger-ui.html | API documentation (Swagger UI) |
| http://localhost:8025 | Sent e-mails (Mailpit) |
| http://localhost:15672 | RabbitMQ management UI |

The administrator account is created on first start from the values in the `.env` file. The values in `.env.example` are for local use only.

For a frontend that calls the API from another origin, add the `APP_CORS_ALLOWED_ORIGINS` environment variable to the `app` service in `compose.yaml`, for example `http://localhost:5173`. By default no origin is allowed.

### Example: buying a ticket

The commands need Bash, `curl` and `jq`, and are run in order in the same terminal.

The administrator opens an event with ten seats that starts in two hours:

```bash
source .env
API=http://localhost:8080/api/v1
post() { curl -s -H 'Content-Type: application/json' "$API$1" "${@:2}"; }

ADMIN=$(post /auth/login -d "{\"email\":\"$BOOTSTRAP_ADMIN_EMAIL\",\"password\":\"$BOOTSTRAP_ADMIN_PASSWORD\"}" | jq -r .accessToken)

EVENT=$(jq -n '(now | floor) as $t | {name: "Konser", venueName: "Ana Salon",
  salesOpenAt: ($t - 60 | todate), salesCloseAt: ($t + 3600 | todate), startsAt: ($t + 7200 | todate)}' |
  post /admin/events -H "Authorization: Bearer $ADMIN" -d @- | jq -r .eventId)

jq -n '{seats: [range(1; 11) | {section: "A", row: "1", number: ., priceMinor: 25000}]}' |
  post /admin/events/$EVENT/seats -H "Authorization: Bearer $ADMIN" -d @-
post /admin/events/$EVENT/publish -H "Authorization: Bearer $ADMIN" -X POST
```

The user signs up, holds the first two free seats on the map and pays:

```bash
HESAP='{"email":"ayse@example.com","password":"ornek-parola"}'
post /auth/register -d "$HESAP"
TOKEN=$(post /auth/login -d "$HESAP" | jq -r .accessToken)

SEATS=$(curl -s $API/events/$EVENT/seats | jq -c '[.seats[] | select(.available) | .id][:2]')
HOLD=$(post /events/$EVENT/holds -H "Authorization: Bearer $TOKEN" -d "{\"seatIds\":$SEATS}" | jq -r .holdId)
ORDER=$(post /orders -H "Authorization: Bearer $TOKEN" -d "{\"holdId\":\"$HOLD\"}" | jq -r .orderId)

post /orders/$ORDER/payments -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: ornek-odeme-1' -d '{"cardToken":"tok_ok"}'
curl -s -H "Authorization: Bearer $TOKEN" $API/orders/$ORDER/tickets | jq
```

The tickets appear in the output of the last command, and the e-mail at http://localhost:8025. Other card tokens can be used instead of `tok_ok` to try payment problems. A new attempt on the same order also needs a different `Idempotency-Key`.

| Token | Behaviour |
| --- | --- |
| `tok_declined` | The payment is declined |
| `tok_timeout_ok` | The amount is captured but the reply does not arrive in time |
| `tok_late_ok` | The amount is captured 12 minutes later |
| `tok_refund_flaky` | The payment succeeds, the first refund attempts fail |

## API

All API addresses start with `/api/v1`. The OpenAPI schema is in [docs/openapi.json](docs/openapi.json), and a test checks that the file still matches the code. The schema endpoint and Swagger UI are off by default; Docker Compose turns both on.

| Area | Addresses | Access |
| --- | --- | --- |
| Identity | `POST /auth/register`, `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout` | Public |
| Events | `GET /events`, `GET /events/{id}`, `GET /events/{id}/seats`, `GET /events/{id}/seats/stream` | Public |
| Holds | `POST /events/{id}/holds`, `GET /holds/{id}`, `DELETE /holds/{id}` | Logged-in user |
| Orders | `POST /orders`, `GET /orders`, `GET /orders/{id}`, `POST /orders/{id}/cancel`, `GET /orders/{id}/tickets` | Logged-in user |
| Payments | `POST /orders/{id}/payments`, `GET /orders/{id}/payments` | Logged-in user |
| Webhook | `POST /psp/webhooks` | HMAC signature |
| Event management | Creating, updating, listing, publishing, cancelling and uploading seats under `/admin/events` | Administrator |
| Refund management | `GET /admin/refunds`, `POST /admin/refunds/{id}/retry` | Administrator |
| Check-in | `POST /admin/tickets/check-in` | Administrator |

## Tests

```bash
./mvnw test                   # unit tests and module rules, no Docker needed
./mvnw verify                 # also runs the integration tests
./mvnw verify -Dgroups=e2e    # end-to-end tests with two application instances
```

The tests need Java 25. Integration tests run against real PostgreSQL, Redis and RabbitMQ started by Testcontainers.

Concurrency is tested directly: requests for the same seat, overlapping seat selections, a hold expiring just as an order is opened, a cancellation arriving while a payment is being confirmed, and repeated webhooks. All 149 cases handled are in the [edge case list](docs/edge-cases.md). The id at the start of a test name points to this list; for example, the test `PAY_04a` belongs to the case `PAY-04`.

CI runs `./mvnw verify` on every push and pull request. The end-to-end tests also run on every push to the main branch and every night.

## Load and chaos tests

The measurements were taken on 26 and 27 December 2026 on cloud servers with 16 cores and 64 GB of memory. The two application instances, the database and k6, which generates the load, ran on the same machine.

### Load tests

| Scenario | Load | Result |
| --- | --- | --- |
| Seat race (`yuk05`) | 1,000 users at once for a single seat | 1 hold, 999 `409`s, 0 server errors |
| Opening of sales (`yuk02`) | 5,000 seats, 2,000 users at once | Median hold time 98 ms, p95 1,166 ms |
| Opening of sales with map traffic (`yuk02b`) | The same, and every user also requests the seat map once a second | Median hold time 159 ms, p95 1,202 ms, seat map p95 122 ms |
| Seat map (`yuk04`) | 2 minutes, 300 reads per second | p95 7.5 ms, 235 database queries for 36,001 reads |
| Purchase (`yuk03`) | 6 minutes, load rising to 40 users per second | 7,708 paid orders, payment p95 1,005 ms |
| Steady load (`yuk06`) | 30 minutes, 15 users per second | 22,708 paid orders, memory from 186 MB to 187 MB |

In the purchase tests about 16% of the users deliberately use a problem card: the payment arrives late, the reply is lost or the amount is wrong. That is why there are fewer paid orders than users.

The measured effect of two design decisions:

| Decision | Measurement | Before | After |
| --- | --- | --- | --- |
| Storing the seat map as ready-made JSON | Hold p95 at the opening of sales | 4,010 ms | 1,525 ms |
| Storing the seat map as ready-made JSON | Median hold time at the opening of sales | 552 ms | 67 ms |
| Redis front gate | Database transactions in the seat race | 3,802 | 2,709 |

The values for the opening of sales are the median of three runs. After the switch to ready-made JSON the p95 varied between 807 ms and 2,774 ms from run to run. The transaction counts are the average of three runs. The front gate reduces the load on the database; it does not shorten response times.

On 27 December the opening of sales was measured again, before and after the gzip and `ETag` support of the seat map and the early sale check. The two changes were not measured separately. Each value is the median of three runs:

| Measurement | Before | After |
| --- | --- | --- |
| Hold p95 (`yuk02`) | 909 ms | 1,166 ms |
| Hold p95 with map traffic (`yuk02b`) | 1,948 ms | 1,202 ms |
| Median hold time with map traffic (`yuk02b`) | 516 ms | 159 ms |
| Seat map p95 (`yuk02b`) | 418 ms | 122 ms |
| Full seat map downloads (`yuk02b`) | 123,550 | 17,954 |
| Data received by the clients (`yuk02b`) | 52.6 GB | 0.6 GB |

With map traffic the new version had the lower hold p95 in all three runs: 1,098-1,453 ms against 1,546-2,161 ms. In `yuk02` the ranges overlap (701-1,766 ms before, 832-1,251 ms after), so no difference is proven there. Retrying after a lock timeout was kept, because 9 of the 57 operations retried in the new version succeeded. The raw k6 summaries are in `load/sonuclar/2026-12-27/`, where `eski` is the version before and `yeni` the version after.

The results of the other tests come from a single run.

### Chaos tests

A component fails while sales are running. Each scenario was run once at full scale.

| Scenario | Failure | Result |
| --- | --- | --- |
| `kaos01` | The application instances were killed in turn | 4,199 requests that lost their connection were retried, no second attempt was created for the same payment |
| `kaos02` | Redis was stopped, then frozen | Sales continued, during the freeze the hold p95 rose from 12 ms to 206 ms |
| `kaos03` | RabbitMQ was stopped for 2 minutes | The 2,399 events that piled up in the outbox were published in 7 seconds |
| `kaos04` | The payment provider was frozen for 3 minutes | 158 late captures were refunded, one of the refunds was restarted from the administrator endpoint |
| `kaos05` | PostgreSQL was restarted, then killed | Both instances accepted new sign-ups at most 1 second after the database came back, 19 requests got a `503` during the outage |
| `kaos06` | The clocks of the instances were 3 seconds apart | 1,025 requests at the expiry limit got `HOLD_EXPIRED`, there was no double selling |
| `kaos07` | The application instances were restarted in turn | The instances shut down in 1-2 seconds, no request was left unfinished |
| `kaos08` | The application was killed while an event with 5,000 orders was being cancelled | The cancellation continued where it had stopped, the last refund finished in 27 seconds |
| `kaos09` | The mail server was stopped for 1 minute | The 92 messages that fell into the dead-letter queue were moved back and processed |

At the end of every scenario 14 SQL rules check the data: they look for seats sold twice, captures without a counterpart, stuck orders and lost refunds. The total of the paid orders is also compared with the balance at the payment provider. No scenario showed a violation.

### Measurement conditions

- Durations are shortened in the chaos, purchase and steady load tests. For example, a hold is valid for 20 seconds instead of 10 minutes.
- In the seat race all requests go to a single instance; in the other tests the load is spread over the two instances.
- The first run of the steady load test failed because of a bug in the test script. The result in the table is from the run after the fix.
- The rate limit is off in all scenarios except `kaos02`.
- The opening of sales (`yuk02` and `yuk02b`) was measured with the current version. The other tests were run with the version before the seat map was switched to ready-made JSON.
- Live seat updates and the local rate limit used while Redis is down were added later; their effect on the numbers in the tables has not been measured.

### Running them

```bash
load/kos.sh kucuk yuk02    # small-scale trial
load/kos.sh tam kaos05     # full-scale test, needs a powerful machine
```

The scripts are in the `load/` and `chaos/` folders. They need Docker, Bash, `jq`, `curl` and k6.

## Known limits

- The hold p95 at the opening of sales is 1.2 seconds, above the 500 ms target. The limit appears to be the CPU of the application: in the busiest 5 seconds it uses 8-12 of the 16 cores, the database less than 1. k6 runs on the same machine and takes up to about 6 cores itself.
- An access token cannot be revoked. After a logout or a session revocation it stays valid for up to 15 more minutes.
- While Redis is unreachable each instance counts the rate limit separately, so the total limit loosens by the number of instances.
- E-mails are delivered at least once. If the application dies right after sending, the same e-mail may be sent a second time. A repeated e-mail was deliberately preferred over a lost ticket.
- Partial refunds and seat changes are out of scope.

## Technologies

Java 25, Spring Boot 4.2, Spring Security (JWT), Spring Data JPA, JdbcClient, PostgreSQL 18, Flyway, Redis 8, Caffeine, RabbitMQ 4.4, springdoc-openapi, ArchUnit, Testcontainers, k6, Docker Compose, GitHub Actions.

## License

[MIT](LICENSE)
