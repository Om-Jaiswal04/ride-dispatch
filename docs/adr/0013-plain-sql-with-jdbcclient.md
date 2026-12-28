# ADR-0013: Persist aggregates with plain SQL (Spring JdbcClient), not JPA

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 1

## Context
The services' correctness rests on database behavior that must be explicit and reviewable: optimistic locking on the
trip, `SELECT ... FOR UPDATE` on refresh tokens, partial unique indexes whose violations map to specific error codes,
keyset pagination. The domain layer must stay framework-free (ArchUnit-enforced).

## Decision
- Repositories (adapters) use `JdbcClient` with hand-written SQL; the domain has no persistence annotations.
- Optimistic locking is explicit: `UPDATE ... SET version = version + 1 WHERE id = ? AND version = ?`; zero rows
  updated → `ConcurrentTripModificationException`.
- Unique-violation constraint names are read from the PostgreSQL error and translated to domain-level conflicts.
- Transactions are explicit where a use case needs more than one (`TransactionTemplate` in trip-service: PostgreSQL
  aborts a transaction on a constraint violation, so the "lost a race" re-read must run in a new one).
- Application clocks tick in whole microseconds (`Clocks.microsecondUtc()`), matching `timestamptz` precision.

## Alternatives considered
| Option | Pros | Cons | Why not |
|---|---|---|---|
| Spring Data JPA / Hibernate | Less SQL to write, `@Version` built in | Dirty checking, flush ordering, lazy loading and session state make the exact SQL implicit; domain gets annotations or a parallel entity model anyway | We'd spend effort fighting the abstraction exactly where correctness lives |
| jOOQ | Type-safe SQL | Code generation step and build complexity | Worth revisiting for complex reporting queries |
| Spring Data JDBC | Simpler than JPA, aggregates | Opinionated aggregate mapping; less control over locking/upserts | Less explicit than plain SQL for our cases |

## Consequences
- **Positive:** every statement that matters is visible in one place; behavior under concurrency is testable and was
  verified with real PostgreSQL (Testcontainers), including mutation checks.
- **Negative:** more mapping code (row mappers, parameter sources) — kept in adapters only.
- **Gotcha recorded:** `JdbcClient#paramSource` replaces individual `param()` values rather than merging them; all
  parameters go into one source.
- **Revisit when:** query complexity grows (reporting/analytics) → consider jOOQ for those paths.
