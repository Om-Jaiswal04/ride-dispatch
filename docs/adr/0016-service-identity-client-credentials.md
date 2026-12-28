# ADR-0016: Service-to-service identity with OAuth2 client credentials

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 3

## Context
dispatch-service calls trip-service's internal commands. They must not be callable by riders or drivers, and
trip-service must know *which* service is calling.

## Decision
- user-service implements the client-credentials grant (RFC 6749 §4.4) at `/api/v1/auth/token`; clients are configured
  with encoded secrets (`{bcrypt}`; `{noop}` only in the local profile) and **service roles only** (DISPATCHER),
  validated at startup.
- Service tokens are ordinary RS256 JWTs (same JWKS, same validators) with a stable UUID subject and a `client_id`
  claim; no refresh tokens. dispatch caches its token and refreshes it a minute before expiry or after a 401.
- Internal endpoints require `hasRole('DISPATCHER')`; the gateway does not route `/internal/**`; signup rejects service
  roles (INVALID_ROLE).

## Alternatives considered
| Option | Why not |
|---|---|
| Network isolation only | One misrouted path or SSRF exposes internal commands; no caller identity |
| Shared static API key | No expiry, no rotation story, no identity in audit logs |
| mTLS between services | Strong; needs a CA and certificate rotation — a good Phase 9 (Kubernetes/service mesh) upgrade |

## Consequences
- **Positive:** one token format and validation path for users and services; caller identity in every request.
- **Negative:** user-service becomes the issuer for services too (already the trust root for users).
