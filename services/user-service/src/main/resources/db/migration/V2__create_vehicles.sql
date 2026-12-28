-- Phase 2: drivers register exactly one vehicle. Its type decides which rides the driver is offered and is carried
-- in the driver's access token (claim "vehicle_type").
CREATE TABLE vehicles (
    driver_id  UUID        PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    type       VARCHAR(16) NOT NULL CHECK (type IN ('ECONOMY', 'PREMIUM', 'XL')),
    plate      VARCHAR(12) NOT NULL CHECK (plate ~ '^[A-Z0-9]{4,12}$'),   -- normalized by the application
    created_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX ux_vehicles_plate ON vehicles (plate);
