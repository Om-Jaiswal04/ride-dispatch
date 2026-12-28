-- Phase 4: start code (OTP), late-cancellation fee, actual end location.
-- Safe on live data: in-flight assigned trips get a start code backfilled BEFORE the constraint is added.
ALTER TABLE trips
    ADD COLUMN start_code          CHAR(4)  CHECK (start_code ~ '^[0-9]{4}$'),
    ADD COLUMN start_code_failures SMALLINT NOT NULL DEFAULT 0 CHECK (start_code_failures BETWEEN 0 AND 5),
    ADD COLUMN cancellation_fee    NUMERIC(10,2) CHECK (cancellation_fee >= 0),
    ADD COLUMN end_lat             DOUBLE PRECISION CHECK (end_lat BETWEEN -90 AND 90),
    ADD COLUMN end_lng             DOUBLE PRECISION CHECK (end_lng BETWEEN -180 AND 180);

UPDATE trips
   SET start_code = lpad((floor(random() * 10000))::int::text, 4, '0')
 WHERE status IN ('DRIVER_ASSIGNED', 'DRIVER_ARRIVED');

UPDATE trips SET end_lat = dropoff_lat, end_lng = dropoff_lng WHERE status = 'COMPLETED';

ALTER TABLE trips
    ADD CONSTRAINT ck_trips_start_code_while_waiting
        CHECK ((start_code IS NOT NULL) = (status IN ('DRIVER_ASSIGNED', 'DRIVER_ARRIVED'))),
    ADD CONSTRAINT ck_trips_end_location_when_completed
        CHECK ((status = 'COMPLETED') = (end_lat IS NOT NULL AND end_lng IS NOT NULL)),
    ADD CONSTRAINT ck_trips_fee_only_rider_cancel
        CHECK (cancellation_fee IS NULL OR (status = 'CANCELLED' AND cancelled_by = 'RIDER'));
