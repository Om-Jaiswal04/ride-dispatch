# Architecture Decision Records

Each significant, hard-to-reverse decision gets a short record: context, decision, alternatives, consequences.
Copy [`0000-template.md`](0000-template.md) to start a new one. Records are immutable once accepted — to change a
decision, write a new ADR that supersedes the old one. Numbers follow the plan's table (PLAN.md §17); decisions not
foreseen in the plan get the next free number from 0013.

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-microservices-in-a-monorepo.md) | Independently deployable services in one Gradle monorepo, introduced incrementally | Accepted |
| [0002](0002-redis-geo-live-driver-index.md) | Live driver state in Redis GEO + hashes, mutated only through Lua scripts | Accepted |
| [0003](0003-h3-cells-for-surge.md) | H3 hexagons (resolution 8) for surge and demand aggregation | Accepted |
| [0005](0005-transactional-outbox.md) | Trip events through a transactional outbox, one ordered relay | Accepted |
| [0006](0006-hand-rolled-trip-state-machine.md) | Trip lifecycle as a hand-rolled transition table inside the aggregate | Accepted |
| [0007](0007-sync-commands-async-facts.md) | Synchronous commands for answers someone waits on; events for facts | Accepted |
| [0008](0008-lua-driver-reservation.md) | Atomic driver reservation in Redis, defense in depth | Accepted |
| [0009](0009-mvc-virtual-threads-webflux-at-the-edge.md) | Spring MVC + virtual threads for services; WebFlux only at the edge | Accepted |
| [0010](0010-database-per-service.md) | One database and one database role per service | Accepted |
| [0011](0011-self-issued-rs256-jwt.md) | user-service issues RS256 JWTs; every service validates via JWKS | Accepted |
| [0012](0012-hmac-signed-quotes.md) | HMAC-signed quotes verified by trip-service without calling pricing | Accepted |
| [0013](0013-plain-sql-with-jdbcclient.md) | Plain SQL with JdbcClient instead of JPA | Accepted |
| [0014](0014-idempotent-ride-requests.md) | Idempotent ride requests enforced in the database, in the trip's transaction | Accepted |
| [0015](0015-bounded-concurrency-load-shedding.md) | Bound concurrency explicitly: load shedding, gateway bulkheads, client backoff | Accepted |
| [0016](0016-service-identity-client-credentials.md) | Service identity with OAuth2 client credentials | Accepted |
| [0017](0017-crash-safe-dispatch-scheduling.md) | Dispatch sessions in Redis with visibility-lease due queues | Accepted |
| [0018](0018-rider-realtime-updates.md) | Rider live updates from the trip event stream and ping forwarding | Accepted |
| [0019](0019-surge-topology-per-city.md) | Surge as a per-city Kafka Streams processor with wall-clock punctuation | Accepted |
| [0020](0020-payment-intents-worker-reconciliation.md) | Payments as durable intents, a leasing worker, reconciliation by idempotency key | Accepted |
| [0021](0021-tracing-across-persisted-work.md) | One trace per ride, carried across persisted work; OTLP export only when configured | Accepted |
| [0022](0022-greedy-offers-batched-matching-evaluated.md) | Keep greedy, request-by-request offers; batched optimal matching evaluated and kept ready | Accepted |

Still planned: Kafka backbone (0004).
