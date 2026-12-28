# ADR-0018: Rider live updates come from the domain event stream and from ping forwarding

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 4

## Context
After requesting a ride, a rider needs to see two things: trip status changes (driver assigned, arrived, ride
started, completed, cancelled) and the assigned car moving. Drivers need status changes too, for example when a
rider cancels. Both reach the client over realtime-gateway's WebSockets, which already push driver notifications
from `notifications.v1`.

## Decision
- **Status changes:** realtime-gateway consumes `trip.events.v1` itself (a consumer group per node, the same
  broadcast model as notifications). It maps each event to a `TRIP_UPDATE` (`tripId, event, status, at`, plus
  `driverId`, `finalFare/currency` and `cancelledBy` when present) and pushes it to the trip's rider and driver.
  - Fields are copied from an **allow-list**. Free-text cancel reasons, pickup coordinates and rider ids never
    reach the other party, and nothing added to an event later leaks by default.
  - The start code (OTP) is not in any event. The rider reads it only from `GET /api/v1/rides/{id}`.
- **Car position:** when dispatch confirms an assignment, `confirm-on-trip.lua` stores the trip's `riderId` in the
  driver's live state. `update-location.lua` returns it for every applied ping from an ON_TRIP driver, and
  location-service publishes `DRIVER_LOCATION` to `notifications.v1`, keyed by rider. No extra read and no extra
  round trip: the lookup rides on the script that already applies the ping.
  - Publishing is fire-and-forget, with no outbox, because the next ping supersedes a lost one within seconds.
- **Rider socket** `/ws/rider` (RIDER role): receive-only. It accepts `PING` (answered with `PONG`, on driver
  sockets too) to stay inside the 60 s idle timeout.
- Pushes are best effort everywhere. After reconnecting, a client re-reads the trip (the pull endpoint is the
  source of truth).

## Alternatives considered
| Option | Why not |
|---|---|
| trip-service also writes `notifications.v1` (via its outbox) | Duplicates every event as a second message, adds outbox rows to the hot path, and two streams can disagree |
| Forward the raw event payload | Leaks fields to the wrong party; couples clients to the internal event schema |
| Riders poll `GET /rides/{id}` and a "driver position" endpoint | Seconds of latency and constant load (one request per rider every 2–4 s) |
| Look up the rider per ping (trip-service call or a separate Redis key) | Adds a round trip at ~12.5k pings/s; the driver hash is already read atomically by the ping script |

## Consequences
- **Positive:** one source of truth for trip state; no new writes in trip-service; positions add no Redis round trip.
- **Negative:** every gateway node reads every trip event and every notification. This is fine for tens of nodes; at
  larger scale, a user → node registry with per-node topics replaces the broadcast (Phase 8).
- **Negative:** the gateway depends on the trip event schema. This is mitigated by the allow-list and by ignoring
  unknown event types (changes within `v1` are additive only).
