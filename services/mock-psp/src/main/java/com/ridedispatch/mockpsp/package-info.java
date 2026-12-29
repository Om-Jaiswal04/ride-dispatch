/**
 * A stand-in for a card payment provider: authorize / capture / void with idempotency keys, lookups by key for
 * reconciliation, and injectable faults — including the hard case of an operation that succeeds while its response
 * never arrives. Plain Java and the JDK's HTTP server, so tests can run it in-process.
 */
@NullMarked
package com.ridedispatch.mockpsp;

import org.jspecify.annotations.NullMarked;
