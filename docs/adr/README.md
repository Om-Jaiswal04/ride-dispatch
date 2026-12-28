# Architecture Decision Records

Each significant, hard-to-reverse decision gets a short record: context, decision, alternatives, consequences.
Copy [`0000-template.md`](0000-template.md) to start a new one. Records are immutable once accepted — to change a
decision, write a new ADR that supersedes the old one. Numbers follow the plan's table (PLAN.md §17); decisions not
foreseen in the plan get the next free number from 0013.

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-microservices-in-a-monorepo.md) | Independently deployable services in one Gradle monorepo, introduced incrementally | Accepted |
| [0002](0002-redis-geo-live-driver-index.md) | Live driver state in Redis GEO + hashes, mutated only through Lua scripts | Accepted |
| [0006](0006-hand-rolled-trip-state-machine.md) | Trip lifecycle as a hand-rolled transition table inside the aggregate | Accepted |
| [0009](0009-mvc-virtual-threads-webflux-at-the-edge.md) | Spring MVC + virtual threads for services; WebFlux only at the edge | Accepted |
| [0010](0010-database-per-service.md) | One database and one database role per service | Accepted |
| [0011](0011-self-issued-rs256-jwt.md) | user-service issues RS256 JWTs; every service validates via JWKS | Accepted |
| [0013](0013-plain-sql-with-jdbcclient.md) | Plain SQL with JdbcClient instead of JPA | Accepted |
| [0014](0014-idempotent-ride-requests.md) | Idempotent ride requests enforced in the database, in the trip's transaction | Accepted |
| [0015](0015-bounded-concurrency-load-shedding.md) | Bound concurrency explicitly: load shedding, gateway bulkheads, client backoff | Accepted |

Still planned: H3 for surge (0003), Kafka backbone (0004), transactional
outbox (0005), sync-for-commands/async-for-facts (0007), Lua driver reservation (0008),
signed quotes (0012).
