# ADR-0011: user-service issues RS256 JWTs; every service validates them via JWKS

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 1

## Context
Every request needs an authenticated caller identity (rider or driver) at every service, without a network call to
an identity service per request. Tokens must be revocable in practice, keys must be rotatable, and a compromised
service must not be able to mint tokens.

## Decision
- **Access tokens:** RS256 JWTs, 15 minutes, claims `iss` (URL-shaped), `aud`, `sub` (user id, UUID), `roles`, `jti`;
  header `kid` = RFC 7638 thumbprint of the public key (deterministic across instances; changes with the key).
- **Validation everywhere:** the gateway rejects unauthenticated traffic early; **each service validates again**
  (signature, `exp`/`nbf` with 60 s skew, `iss`, `aud`, UUID `sub`) and makes its own authorization decisions. Keys are
  fetched from user-service's `/.well-known/jwks.json`, cached, and refreshed on an unknown `kid` (rotation without restarts).
- **Refresh tokens:** opaque 256-bit random values, stored only as SHA-256, rotated on every use, organized in families;
  presenting a rotated token revokes the family (RFC 9700 replay detection); 7-day sliding window capped at 30 days.
- **Keys:** PKCS#8 PEM from configuration in every environment; an ephemeral key only when explicitly enabled (`local`
  profile); the service refuses to start otherwise.
- Asymmetric signing means resource servers hold only public keys: compromising trip-service cannot forge tokens.

## Alternatives considered
| Option | Pros | Cons | Why not |
|---|---|---|---|
| Keycloak / external IdP | Battle-tested, OIDC, admin UI | Another heavy component to run and learn; hides the mechanics this project wants to show | Reasonable for production; revisit |
| HS256 shared secret | Simple | Every validator can also mint tokens; secret distribution | Unacceptable blast radius |
| Opaque access tokens + introspection | Instant revocation | Network call per request to the identity service | Latency and coupling; short JWT TTL is the trade-off |
| Validate only at the gateway, forward `X-User-Id` | Services stay simple | Any path around the gateway (misconfig, internal call) is unauthenticated | No defense in depth |

## Consequences
- **Positive:** no per-request identity calls; stateless horizontal scaling; key rotation by publishing a new key.
- **Negative:** access tokens cannot be revoked before expiry (bounded to 15 minutes); logout/replay revocation applies
  to refresh tokens only.
- **Negative:** strict replay detection logs a user out if their client races two refreshes with one token (documented;
  a short grace window is a possible refinement).
- **Revisit when:** external federation (social login, OIDC) is needed → an IdP such as Keycloak.
