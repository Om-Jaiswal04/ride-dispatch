# ADR-0010: One database and one database role per service

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 0–1

## Context
Services must evolve their schemas independently and must not couple through shared tables (the classic
"distributed monolith"). A convention alone ("please don't query other services' tables") erodes under deadline pressure.

## Decision
- Each stateful service owns a database (`users_db`, `trips_db`, `payments_db`) and a dedicated role that owns only it.
- `CONNECT` on every database is revoked from `PUBLIC`, so a service's credentials physically cannot open another
  service's database (verified: `trip_service` → `users_db` fails with "permission denied").
- Each service migrates its own schema with Flyway at startup.
- Locally all databases share one PostgreSQL instance (cost); in production they can be split per service without code changes.

## Alternatives considered
| Option | Why not |
|---|---|
| Shared database, shared schema | Tight coupling, lockstep migrations, accidental cross-service joins |
| Shared database, schema per service, one role | Isolation by convention only |
| One PostgreSQL server per service locally | Too heavy for a laptop/WSL2; the role-level isolation gives the same guarantee |

## Consequences
- **Positive:** boundaries are enforced by the database; schema changes are local decisions.
- **Negative:** no cross-service joins or transactions — data that spans services must flow through APIs or events
  (outbox, Phase 3), with eventual consistency.
- **Revisit when:** never for the principle; the physical layout (shared server vs. separate) is an operational choice.
