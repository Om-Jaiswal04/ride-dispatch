/**
 * The live driver state shared by location-service (shifts, pings, staleness) and dispatch-service (offers, trips).
 * Both services change it only through the Lua scripts in this module, so every invariant is written exactly once:
 * a driver is in the GEO index iff AVAILABLE and inside the service area; at most one pending offer per driver;
 * accept / decline / expire are mutually exclusive.
 */
@NullMarked
package com.ridedispatch.driverstate;

import org.jspecify.annotations.NullMarked;
