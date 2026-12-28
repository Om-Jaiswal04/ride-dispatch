package com.ridedispatch.pricing.application;

import java.math.BigDecimal;
import java.util.Optional;

/** Current surge multipliers, as published by the surge topology. */
public interface SurgeReader {

    /** @return the published multiplier, or empty when the cell is not surging (or the value is unreadable) */
    Optional<BigDecimal> multiplier(String cityId, String cell);
}
