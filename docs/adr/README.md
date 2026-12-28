# Architecture Decision Records

Each significant, hard-to-reverse decision gets a short record: context, decision, alternatives, consequences.
Copy [`0000-template.md`](0000-template.md) to start a new one. Records are immutable once accepted — to change a
decision, write a new ADR that supersedes the old one.

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-microservices-in-a-monorepo.md) | Independently deployable services in one Gradle monorepo, introduced incrementally | Accepted |

Planned (see [PLAN.md §17](../PLAN.md#17-architecture-decision-records)): Redis GEO for the live driver index,
H3 for surge cells, Kafka as backbone, transactional outbox, hand-rolled state machine, sync-for-commands /
async-for-facts, Lua driver reservation, MVC + virtual threads, database per service, self-issued JWT, signed quotes.
