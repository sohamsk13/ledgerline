# Ledgerline

[![ci](https://github.com/sohamsk13/ledgerline/actions/workflows/ci.yml/badge.svg)](https://github.com/sohamsk13/ledgerline/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3](https://img.shields.io/badge/Spring%20Boot-3-6DB33F)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-4169E1)

A double-entry payments ledger service. It moves money between accounts in one atomic posting, and it is
built around the three things that actually break a payments backend: duplicate requests, concurrent
spends against the same balance, and events that get lost between the database and the rest of the system.

Java 21, Spring Boot 3, PostgreSQL, Flyway, JPA.

## Quick start

```bash
docker compose up -d          # PostgreSQL 16 on 5432
mvn spring-boot:run           # Flyway migrates on startup, service on 8080
```

```bash
curl -s -X POST localhost:8080/api/v1/accounts -H 'Content-Type: application/json' \
  -d '{"ownerName":"Alice","currency":"INR","openingBalanceMinor":100000}'

curl -i -X POST localhost:8080/api/v1/transfers -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 7f3c1e9a-transfer-1' -H 'X-Caller-Id: Alice' \
  -d '{"fromAccountId":"<alice-id>","toAccountId":"<bob-id>","amountMinor":25000,"currency":"INR","reference":"invoice-42"}'
# 201 with both ledger legs and the outbox event. Send the same call again:
# 200 with "replayed": true. Change the amount and keep the key: 409 idempotency_conflict.
```

https://github.com/user-attachments/assets/2f866e2d-b7d0-442b-a121-02163df7d038

The bundled console, recorded from `main`: open an account with an opening balance, post a transfer, and watch a reversal land as its own posting.

## What it does

- `POST /api/v1/transfers` moves money from one account to another and writes both ledger legs
  (a DEBIT and a CREDIT) plus an outbox event in the same transaction.
- Every transfer requires an `Idempotency-Key` header. Repeating a request with the same key returns the
  original transfer instead of moving money twice. Reusing a key with a different body is rejected.
- Every transfer also requires an `X-Caller-Id` header. A caller may only move money out of an account
  they own, and may only read an account they own or a transfer they sent; anything else is
  `403 not_account_owner`. Ownership is checked before the posting runs, so a refusal cannot be used to
  probe another account's balance.
- Balances are held in minor units (paise, cents) as `long`. No floating point anywhere near money.
- Accounts are locked in a deterministic order and re-read under `SELECT ... FOR UPDATE`, so two transfers
  in opposite directions cannot deadlock and two spends cannot both pass the funds check.
- A transactional outbox records `transfer.completed` in the same transaction as the money movement, and a
  scheduled relay publishes it afterwards. A committed transfer can never exist without its event. A
  failing relay is retried with exponential backoff and, once the retry budget is spent, the event is
  marked DEAD and kept rather than dropped.
- `GET /api/v1/reconciliation` rebuilds every balance from the ledger entries and reports any account
  whose stored balance disagrees, with the exact delta. It also checks the entries themselves: a transfer
  whose legs are not one debit and one credit of the same amount is named in `unbalancedTransfers`, which
  says which transfer broke rather than only which accounts moved. The same check runs on a schedule and
  publishes the drifted-account count as a gauge, so drift shows up without anyone calling the endpoint.

## API

Create two accounts:

```bash
curl -s -X POST localhost:8080/api/v1/accounts \
  -H 'Content-Type: application/json' \
  -d '{"ownerName":"Alice","currency":"INR","openingBalanceMinor":100000}'
```

Move money:

```bash
curl -i -X POST localhost:8080/api/v1/transfers \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 7f3c1e9a-transfer-1' \
  -H 'X-Caller-Id: Alice' \
  -d '{"fromAccountId":"<alice-id>","toAccountId":"<bob-id>","amountMinor":25000,"currency":"INR","reference":"invoice-42"}'
```

Repeat the same call with the same key and you get `200` with `"replayed": true` and the original transfer
id. Change the amount and keep the key and you get `409 idempotency_conflict`.

| Endpoint | Purpose |
| --- | --- |
| `POST /api/v1/accounts` | Create an account with an opening balance. `currency` must be an ISO 4217 code: anything else is a 400 |
| `GET /api/v1/accounts` | Account directory (id, owner, currency). No balances: those stay behind the per-account call |
| `GET /api/v1/accounts/{id}` | Current balance, owner only |
| `POST /api/v1/transfers` | Move money, idempotent on the `Idempotency-Key` header |
| `GET /api/v1/transfers` | Transfers the caller sent, newest first, each with the key needed to replay it. Paged: `limit` (default 100, max 500, below 1 is a 400) and the cursor pair `before` + `beforeId`, the `createdAt` and id of the last row you have |
| `GET /api/v1/transfers/{id}` | Transfer status, source-account owner only |
| `GET /api/v1/reconciliation` | Rebuild balances from the ledger and report drift |

Errors come back with a stable `code` (`insufficient_funds`, `currency_mismatch`, `idempotency_conflict`,
`account_not_found`, `invalid_transfer`, `invalid_request`, `not_account_owner`, `missing_header`) so clients can
branch on the code instead of the message. A `limit` below 1 is an `invalid_request` on both paged endpoints:
the outbox list and the transfer list, and so is a parameter that cannot be converted at all, such as
`limit=abc` or a `before` that is not an instant.

## Console

`frontend/` is a React + TypeScript console (Vite) over this API: balances, a transfer form that shows
the exact request it sends, and a transfer list where any stored transfer can be replayed to show the
idempotent answer.

```bash
docker compose up -d                        # PostgreSQL on 5432
mvn spring-boot:run                         # API on 8080
cd frontend && npm install && npm run dev   # console on 5173
```

The console calls the API from the browser, so `WebCorsConfig` allows the Vite origin
(`http://localhost:5173`). To point the console at a different API host:

```bash
VITE_API_BASE=http://localhost:8081 npm run dev
```

The console acts as one caller at a time (`X-Caller-Id`, chosen in the header). Balances are only
readable for accounts that caller owns, so the directory lists every account but shows a balance only
on your own: that refusal is the ownership rule, not a UI gap.

## Run it

```bash
docker compose up -d          # PostgreSQL 16 on 5432
mvn spring-boot:run           # Flyway migrates on startup, service on 8080
```

Tests run against in-memory H2 in PostgreSQL mode with the same Flyway migrations:

```bash
mvn test
```

`PostgresIntegrationTest` is the exception: it starts a real `postgres:16-alpine` container with
Testcontainers and runs the same posting path and migrations there, because H2 cannot prove row locking,
the idempotency-key unique constraint or the `timestamptz` columns. It is marked
`disabledWithoutDocker = true`, so a machine without a Docker daemon skips it instead of failing, and CI
is where it actually runs.

## Observability

Actuator is on, with `health`, `info` and `metrics` exposed.

| Meter | Meaning |
| --- | --- |
| `ledgerline.transfers.completed` | transfers that moved money |
| `ledgerline.transfers.replayed` | retries answered with the original transfer |
| `ledgerline.transfers.conflict` | a key reused with a different body |
| `ledgerline.transfers.insufficient_funds` | transfers refused for funds |
| `ledgerline.transfers.duration` | posting latency |
| `ledgerline.outbox.unpublished` | committed events not yet relayed (outbox lag) |
| `ledgerline.outbox.relayed` | events handed off downstream |
| `ledgerline.outbox.retried` | relay attempts that failed and will be retried |
| `ledgerline.outbox.dead_lettered` | events that spent the retry budget and need a human |
| `ledgerline.reconciliation.drifted_accounts` | accounts that disagreed with the ledger at the last scheduled run |

The replay counter is the one to watch after a client deploy: a jump means the client is retrying, which is
fine, but a replay rate near the completion rate means something upstream is timing out and re-sending.

## Design decisions

**Double-entry, not a balance column update.** Each transfer writes a DEBIT leg and a CREDIT leg to
`ledger_entries`. The two legs of a transfer always sum to zero, so the ledger can be reconciled and a
balance can be rebuilt from its entries rather than trusted as a mutable number.

**The balance column is a cache.** `accounts.balance_minor` exists so a transfer does not have to sum a
full history to check funds. The entries are the record. Reconciliation exists to prove the two agree, and
it reports the accounts where they do not, with the delta, instead of silently rewriting anything.

**Opening balance is data, not an assumption.** An account created with a starting balance has no ledger
entries for it, so without a stored `opening_balance_minor` every account would look drifted on the first
reconciliation run. It is its own column (added in `V2`), not inferred from the current balance.

**Idempotency key plus request hash.** The key alone is not enough: if a client reuses a key with a
different amount, returning the original transfer would silently drop the second request. The service
stores a SHA-256 hash of the transfer body next to the key and compares it, so a real retry replays and a
mistaken reuse conflicts. Two identical requests that arrive at the same moment race on the unique key:
the loser's insert fails, and because the posting runs in an explicit transaction, that failure is caught
outside it and resolved as a replay of the winner. Catching it inside the transaction would leave it
rollback-only and the re-read would fail.

**Deterministic lock order.** Accounts are locked by ascending id, not in the order they appear in the
request. Two transfers between the same pair in opposite directions would otherwise take the same two row
locks in opposite order and deadlock under load. `ConcurrencyTest` runs twenty rounds of opposing transfers
started from the same latch and asserts that both sides complete, that the total across the pair is
unchanged, and that reconciliation still balances afterwards.

**A reversal locks the transfer it reverses.** The reversal path reads the original transfer under a row
lock, so two reversals of the same transfer arriving together cannot both read it as COMPLETED. Without
that lock the loser collides with the unique key on the compensating transfer and answers `500` (or,
when the payee's balance is already back where it started, a misleading `insufficient_funds`). With it the
second caller waits for the first to commit, sees `REVERSED` and gets `409 already_reversed`.
`ReversalConcurrencyTest` starts both from one latch and asserts one posting, one refusal, four ledger
entries and a clean reconciliation.

**Transactional outbox with a bounded retry budget.** Writing the event and the money in one transaction
removes the dual-write problem. The relay is at-least-once: an event is marked published only after the
hand-off, so a crash between the two re-sends rather than drops. A failed hand-off is retried with
exponential backoff, tracked in `attempts` and `next_attempt_at`, so a downstream outage is not hammered;
after the budget the row becomes DEAD with the last error kept. Dead is a state, not a delete: the event
and the transfer it describes stay recoverable, and `ledgerline.outbox.dead_lettered` is the metric that
tells you a human has to look.

**Authorization before the posting, not inside it.** The caller arrives as an `X-Caller-Id` header.
That header is a stand-in for authentication, not authentication: it is supplied by the client, so anything
that trusts it can act as anyone. That is why this repo is not deployed as a writable public instance, and
why the console, if you run it, is for local use only. With that stated plainly, `AccountAccess` asks one
question: does this caller own the source account? That check runs before the
transfer is looked up or the balance is read, for two reasons. A caller who does not own the account gets
the same `403` whether the account is empty or full, so the endpoint cannot be used to probe someone
else's funds. And it is checked before the idempotency key is resolved, because a replay returns the
original transfer's id, amounts and parties: letting any caller replay someone else's key would leak a
transfer that is none of their business. Keeping the check in the HTTP layer also keeps the posting
transaction about money alone.

**Money as minor units.** `long` amounts with a currency code, formatted at the edge. No `double`, no
`BigDecimal` rounding surprises in the hot path.

## Layout

```
src/main/java/com/sohamsk/ledgerline
  api/       HTTP layer: controller, request/response records, error mapping, reconciliation report
  domain/    Account, Transfer, LedgerEntry, OutboxEvent
  repo/      Spring Data repositories, including the locking lookup and the net-movement aggregate
  service/   TransferService (posting), AccountAccess (ownership), ReconciliationService, OutboxPublisher
src/main/resources/db/migration/   V1 schema, V2 opening balance
```

## Tests

| Test | What it pins down |
| --- | --- |
| `TransferServiceTest` | posting, replay, conflicting reuse, insufficient funds, currency mismatch, self-transfer |
| `TransferApiTest` | HTTP status codes: 201 then 200 on replay, 409 on insufficient funds, 400 without a key |
| `AuthorizationTest` | 403 moving money out of another owner's account and reading their balance, 403 replaying their key, 400 without a caller header, and unchanged balances after a refusal |
| `ConcurrencyTest` | opposing transfers do not deadlock; duplicate requests move money exactly once |
| `ReconciliationTest` | clean after real transfers; reports a balance that drifted with the exact delta; names a transfer that lost a leg |
| `MetricsTest` | each outcome increments its own counter; the outbox gauge reports lag |
| `ReconciliationJobTest` | a scheduled run leaves the drift gauge at zero, and publishes the count when a balance has drifted |
| `OutboxRetryTest` | a failed relay waits out a backoff, recovers on the next attempt, and dead-letters after the budget |
| `PostgresIntegrationTest` | the posting path, migrations and idempotency constraint against real PostgreSQL in a Testcontainers container (skipped where there is no Docker daemon) |

## Next

- A relay that hands off to a real broker instead of the logging one, with a consumer that proves the
  outbox survives an outage end to end
