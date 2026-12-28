# ADR-0012: HMAC-signed quotes verified by trip-service without calling pricing

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 5

## Context
A rider sees a price and then requests the ride. The price must be the one pricing-service computed: neither a
client edit nor a stale screen may change it. trip-service must not depend synchronously on pricing-service for
every ride request, because that couples availability and adds a network hop to the hottest write path.

## Decision
- `POST /api/v1/quotes` returns a **quote token**: `q1.<keyId>.<base64url JSON>.<HMAC-SHA256>`
  (`platform/quote`). The token carries everything the trip needs: rider, city, vehicle type, pickup and dropoff,
  pickup H3 cell, surge, estimated fare, **the full rate card**, and issued/expires times (2 minutes).
- `POST /api/v1/rides` takes `{quote}` only. trip-service verifies it **locally**:
  - the MAC (constant-time, over the canonical encoding, before parsing);
  - the rider (it must equal the caller);
  - expiry;
  - then defensive checks for area, distance and currency.

  Forgeries, tampering and other riders' quotes all get the same `INVALID_QUOTE`, so nothing is revealed.
- **One trip per quote**, enforced by a unique index on `trips.quote_id`.
- **Idempotent replay first:** a retry of a request that already succeeded returns the original ride even if the
  quote has expired since.
- The trip **stores the quoted rate card**. The final fare is those rates and that surge applied to the actual
  distance, never rates that changed after the request.
- **Keys:** configured as `rd.quotes.active-key-id` and `rd.quotes.keys.<id>` (base64, at least 32 bytes), with no
  default. pricing-service signs with the active key and trip-service accepts every listed key. To rotate: add the
  new key to both services, switch pricing to it, then remove the old key after one quote lifetime.

## Alternatives considered
| Option | Why not |
|---|---|
| trip-service calls pricing synchronously to re-price or look up the quote | Runtime coupling, an extra hop on every request, and a price that can change between screen and request |
| Quote rows in a shared store (Redis/DB) looked up by id | Another shared dependency and cross-service data ownership; a signature makes the token self-contained |
| JWT (JWS HS256) | Works, but it brings algorithm negotiation and a token shape that resembles access tokens. A one-algorithm format is smaller and cannot be confused with credentials |
| Asymmetric signatures (Ed25519) | Better if third parties had to verify; with two internal services a shared HMAC key is simpler and faster |

## Consequences
- **Positive:** no runtime dependency from trip-service on pricing-service; tampering is detected; the price is
  locked, and so are the rates (an upfront quote with metered final fare under locked rates).
- **Negative:** both services hold the secret (a leak would allow forging quotes until the key is rotated). Quotes
  cannot be revoked before expiry, which the short 2-minute lifetime bounds.
