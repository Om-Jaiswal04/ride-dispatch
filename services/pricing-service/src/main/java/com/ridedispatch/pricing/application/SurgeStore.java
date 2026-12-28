package com.ridedispatch.pricing.application;

import java.math.BigDecimal;
import java.time.Duration;

/** Where quotes read surge from (Redis). Written only from the surge.v1 stream. */
public interface SurgeStore {

    void put(String cityId, String cell, BigDecimal multiplier, Duration ttl);

    void clear(String cityId, String cell);
}
