# Ledgerline

A double-entry payments ledger service. It moves money between accounts in one atomic posting, and it is
built around the three things that actually break a payments backend: duplicate requests, concurrent
spends against the same balance, and events that get lost between the database and the rest of the system.

Java 21, Spring Boot 3, PostgreSQL, Flyway, JPA.

## What it does

- `POST /api/v1/transfers` moves money from one account to another and writes both ledger legs
  (a DEBIT and a CREDIT) plus an outbox event in the same transaction.
- Every transfer requires an `Idempotency-Key` header. Repeating a request with the same key returns the
  original transfer instead of moving money twice. Reusing a key with a different body is rejected.
- Balances are held in minor units (paise, cents) as `long`. No floating point anywhere near money.
- Accounts are locked in a deterministic order and re-read under `SELECT ... FOR UPDATE`, so two transfers
  in opposite directions cannot deadlock and two spends cannot both pass the funds check.
- A transactional outbox records `transfer.completed` in the same transaction as the money movement, and a
  scheduled relay publishes it afterwards. A committed transfer can never exist without its event.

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
  -d '{"fromAccountId":"<alice-id>","toAccountId":"<bob-id>","amountMinor":25000,"currency":"INR","reference":"invoice-42"}'
```

Repeat the same call with the same key and you get `200` with `"replayed": true` and the original transfer
id. Change the amount and keep the key and you get `409 idempotency_conflict`.

| Endpoint | Purpose |
| --- | --- |
| `POST /api/v1/accounts` | Create an account with an opening balance |
| `GET /api/v1/accounts/{id}` | Current balance |
| `POST /api/v1/transfers` | Move money, idempotent on the `Idempotency-Key` header |
| `GET /api/v1/transfers/{id}` | Transfer status |

Errors come back with a stable `code` (`insufficient_funds`, `currency_mismatch`, `idempotency_conflict`,
`account_not_found`, `invalid_transfer`) so clients can branch on the code instead of the message.

## Run it

```bash
docker compose up -d          # PostgreSQL 16 on 5432
mvn spring-boot:run           # Flyway migrates on startup, service on 8080
```

Tests run against in-memory H2 in PostgreSQL mode with the same Flyway migration:

```bash
mvn test
```

## Design decisions

**Double-entry, not a balance column update.** Each transfer writes a DEBIT leg and a CREDIT leg to
`ledger_entries`. The two legs of a transfer always sum to zero, so the ledger can be reconciled and a
balance can be rebuilt from its entries rather than trusted as a mutable number.

**Idempotency key plus request hash.** The key alone is not enough: if a client reuses a key with a
different amount, returning the original transfer would silently drop the second request. The service
stores a SHA-256 hash of the transfer body next to the key and compares it, so a real retry replays and a
mistaken reuse conflicts. A concurrent duplicate that loses the unique-constraint race is caught and
treated as a replay.

**Deterministic lock order.** Accounts are locked by ascending id, not in the order they appear in the
request. Two transfers between the same pair in opposite directions would otherwise take the same two row
locks in opposite order and deadlock under load.

**Transactional outbox.** Writing the event and the money in one transaction removes the dual-write
problem. The relay is at-least-once: an event is marked published only after the hand-off, so a crash
between the two re-sends rather than drops.

**Money as minor units.** `long` amounts with a currency code, formatted at the edge. No `double`, no
`BigDecimal` rounding surprises in the hot path.

## Layout

```
src/main/java/com/sohamsk/ledgerline
  api/       HTTP layer: controller, request/response records, error mapping
  domain/    Account, Transfer, LedgerEntry, OutboxEvent
  repo/      Spring Data repositories, including the locking account lookup
  service/   TransferService (the posting logic) and OutboxPublisher (the relay)
src/main/resources/db/migration/V1__init.sql
```

## Next

- Integration tests against real PostgreSQL with Testcontainers
- Authentication and per-account authorization
- A reconciliation job that rebuilds balances from ledger entries and reports drift
- Metrics for replay rate, conflict rate and outbox lag
