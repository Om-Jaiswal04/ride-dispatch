# ADR-0006: Model the trip lifecycle as a hand-rolled transition table inside the aggregate

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 1

## Context
The trip is the platform's source of truth (PLAN.md §7). Seven statuses, eleven legal transitions, several actors
(rider, driver, system) and rules that depend on who acts (a driver cancelling before arrival re-dispatches; after
arrival it cancels). Getting a transition wrong means a rider stuck "searching" forever or a driver attached to two
trips. The rules must be reviewable at a glance and provable by tests.

## Decision
- `TripStatus` holds the complete transition table as data (`EnumMap<TripStatus, Set<TripStatus>>`).
- The `Trip` aggregate exposes intention-revealing commands (`assignDriver`, `cancelByDriver`, ...). Each one checks the
  table, applies the change, appends a `TripTransition` (audit trail) and re-checks all invariants.
- No framework: the domain package depends only on the JDK and `common-domain` (ArchUnit-enforced).
- The same driver/status invariant is repeated as a database `CHECK` constraint as a last line of defense.

## Alternatives considered
| Option | Pros | Cons | Why not |
|---|---|---|---|
| Spring Statemachine | Feature-rich (guards, actions, persistence) | Heavyweight, configuration-driven (logic hidden in builders), awkward to unit-test, ties the domain to Spring | Our machine is small; clarity beats features |
| Status field + if-statements in services | Quick | Rules scattered across use cases; easy to miss a path | Exactly the failure mode we want to rule out |
| Event-sourced aggregate | Full history by construction | Large complexity jump (event store, projections) for Phase 1 | The audit trail + outbox (Phase 3) give most of the benefit |

## Consequences
- **Positive:** the table is tested exhaustively (all 49 pairs) and a jqwik property test runs 2,000 random command
  histories per build, checking invariants after every step; mutation-checked.
- **Positive:** transitions are recorded uniformly, which is what Phase 3's outbox will publish as events.
- **Negative:** adding a status means touching the enum, the aggregate, the SQL CHECK constraints and the tests — by design.
- **Revisit when:** the lifecycle grows hierarchical or parallel states (e.g. pooling), where a statechart library pays off.
