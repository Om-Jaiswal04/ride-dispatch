package com.ridedispatch.location.domain;

/** A driver's live status as seen by the platform. (OFFERED / ON_TRIP arrive with dispatch in Phase 3.) */
public enum DriverStatus {
    /** Not on shift: no live state exists. */
    OFFLINE,
    /** On shift and visible to matching (when inside the service area). */
    AVAILABLE,
    /** On shift but heartbeats stopped: hidden from matching until pings resume. */
    STALE
}
