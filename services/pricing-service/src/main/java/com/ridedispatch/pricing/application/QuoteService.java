package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Ids;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.pricing.domain.PricingCity;
import com.ridedispatch.quote.Quote;
import com.ridedispatch.quote.QuoteCodec;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Prices a ride and signs the result. Degrades instead of failing: if the surge or supply lookups fail, the quote is
 * issued at 1.00× without an ETA (a missing surge must never block riders).
 */
@Service
public class QuoteService {

    /** @param token the signed quote to send with {@code POST /api/v1/rides} */
    public record IssuedQuote(Quote quote, String token, double roadMeters, @Nullable Integer etaToPickupSeconds) {
    }

    private static final Logger log = LoggerFactory.getLogger(QuoteService.class);

    private final List<PricingCity> cities;
    private final PricingProperties properties;
    private final Cells cells;
    private final SurgeReader surge;
    private final DriverSupply supply;
    private final QuoteCodec codec;
    private final Clock clock;
    private final Counter issued;
    private final Counter degraded;
    private final DistributionSummary multipliers;

    public QuoteService(PricingProperties properties, Cells cells, SurgeReader surge, DriverSupply supply, QuoteCodec codec,
            Clock clock, MeterRegistry meters) {
        this.cities = properties.pricingCities();
        this.properties = properties;
        this.cells = cells;
        this.surge = surge;
        this.supply = supply;
        this.codec = codec;
        this.clock = clock;
        this.issued = Counter.builder("pricing.quotes").description("Quotes issued").register(meters);
        this.degraded = Counter.builder("pricing.quotes.degraded")
                .description("Quotes issued without surge/ETA because a lookup failed").register(meters);
        this.multipliers = DistributionSummary.builder("pricing.quote.surge")
                .description("Surge multiplier of issued quotes").serviceLevelObjectives(1.0, 1.25, 1.5, 2.0, 2.5, 3.0)
                .register(meters);
    }

    public IssuedQuote quote(UUID riderId, GeoPoint pickup, GeoPoint dropoff, VehicleType vehicleType) {
        PricingCity city = cities.stream().filter(c -> c.serves(pickup) && c.serves(dropoff)).findFirst()
                .orElseThrow(() -> new ApiException(PricingErrorCode.OUTSIDE_SERVICE_AREA,
                        "Pickup and dropoff must both be inside the same service area."));
        double straightLine = pickup.distanceMetersTo(dropoff);
        if (straightLine < properties.minTripMeters()) {
            throw new ApiException(PricingErrorCode.TRIP_TOO_SHORT,
                    "Pickup and dropoff must be at least " + (long) properties.minTripMeters() + " m apart.");
        }
        String cell = cells.cellOf(pickup);
        BigDecimal multiplier = BigDecimal.ONE.setScale(2);
        @Nullable Integer eta = null;
        try {
            multiplier = surge.multiplier(city.id(), cell).map(this::sanitize).orElse(multiplier);
            OptionalDouble nearest = supply.nearestAvailableMeters(city.id(), vehicleType, pickup, properties.etaRadiusMeters());
            if (nearest.isPresent()) {
                FareCard card = city.fareCard(vehicleType);
                eta = (int) Math.max(60, Math.round(card.roadMeters(nearest.getAsDouble()) / properties.pickupSpeedMps()));
            }
        } catch (RuntimeException e) {
            degraded.increment();
            log.warn("Quote for {} degraded to no surge / no ETA: {}", cell, e.toString());
        }
        FareCard card = city.fareCard(vehicleType);
        Money fare = card.fare(straightLine, multiplier);
        Instant now = clock.instant();
        Quote quote = new Quote(Ids.newId(clock), riderId, city.id(), vehicleType, pickup, dropoff, cell, card, multiplier, fare,
                now, now.plus(properties.quoteTtl()));
        issued.increment();
        multipliers.record(multiplier.doubleValue());
        return new IssuedQuote(quote, codec.sign(quote), card.roadMeters(straightLine), eta);
    }

    /** Published values are trusted but bounded: [1.00, maxSurge], two decimals. */
    private BigDecimal sanitize(BigDecimal published) {
        BigDecimal capped = published.max(BigDecimal.ONE).min(properties.maxSurge());
        return capped.setScale(2, RoundingMode.HALF_UP);
    }
}
