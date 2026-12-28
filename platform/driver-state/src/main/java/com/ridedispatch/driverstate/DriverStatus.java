package com.ridedispatch.driverstate;

/** A driver's live status. */
public enum DriverStatus {
    /** Not on shift: no live state exists. */
    OFFLINE,
    /** On shift and visible to matching (when inside the service area). */
    AVAILABLE,
    /** Holding exactly one pending (or accepted, being confirmed) offer; hidden from matching. */
    OFFERED,
    /** Assigned to a trip; hidden from matching until released. */
    ON_TRIP,
    /** Was AVAILABLE but heartbeats stopped; hidden until pings resume. */
    STALE
}
