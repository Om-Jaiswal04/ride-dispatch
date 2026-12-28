-- Phase 5: rides are requested with a signed quote from pricing-service (ADR-0012). The trip keeps the quote id
-- (one trip per quote), the pickup's H3 cell (surge/demand analytics) and the rate card the rider agreed to, so the
-- final fare never depends on rates that changed after the request.
ALTER TABLE trips
    ADD COLUMN quote_id     UUID,
    ADD COLUMN pickup_h3    VARCHAR(16) CHECK (pickup_h3 ~ '^[0-9a-f]{15}$'),
    ADD COLUMN fare_base    NUMERIC(10,2) CHECK (fare_base >= 0),
    ADD COLUMN fare_per_km  NUMERIC(10,2) CHECK (fare_per_km >= 0),
    ADD COLUMN fare_minimum NUMERIC(10,2) CHECK (fare_minimum >= 0),
    ADD COLUMN road_factor  NUMERIC(3,2) CHECK (road_factor BETWEEN 1 AND 3);

-- Trips from before quotes existed keep NULL quote/cell and get the rate cards that were in effect (trip-service's
-- configuration until this release; Bengaluru was the only city). Any other city makes this migration fail loudly.
UPDATE trips SET fare_base = 40.00,  fare_per_km = 12.00, fare_minimum = 60.00,  road_factor = 1.35
 WHERE city_id = 'blr' AND vehicle_type = 'ECONOMY';
UPDATE trips SET fare_base = 80.00,  fare_per_km = 20.00, fare_minimum = 120.00, road_factor = 1.35
 WHERE city_id = 'blr' AND vehicle_type = 'PREMIUM';
UPDATE trips SET fare_base = 100.00, fare_per_km = 25.00, fare_minimum = 150.00, road_factor = 1.35
 WHERE city_id = 'blr' AND vehicle_type = 'XL';

ALTER TABLE trips
    ALTER COLUMN fare_base SET NOT NULL,
    ALTER COLUMN fare_per_km SET NOT NULL,
    ALTER COLUMN fare_minimum SET NOT NULL,
    ALTER COLUMN road_factor SET NOT NULL,
    ADD CONSTRAINT ck_trips_quote_with_cell CHECK ((quote_id IS NULL) = (pickup_h3 IS NULL));

CREATE UNIQUE INDEX ux_trips_quote ON trips (quote_id) WHERE quote_id IS NOT NULL;
