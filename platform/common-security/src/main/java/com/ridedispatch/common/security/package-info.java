/**
 * Every servlet service validates JWTs itself (defense in depth: the gateway is not the only gate). Tokens are
 * RS256-signed by user-service; public keys come from its JWKS endpoint; issuer and audience are verified.
 */
@NullMarked
package com.ridedispatch.common.security;

import org.jspecify.annotations.NullMarked;
