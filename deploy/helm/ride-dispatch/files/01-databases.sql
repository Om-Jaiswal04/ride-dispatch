-- Database-per-service (ADR-010). Each service gets its own role that owns only its own database,
-- so a service physically cannot query another service's tables: the boundary is enforced, not just agreed.
-- Runs once, on first start with an empty data volume.

CREATE ROLE user_service    LOGIN PASSWORD 'user_service';
CREATE ROLE trip_service    LOGIN PASSWORD 'trip_service';
CREATE ROLE payment_service LOGIN PASSWORD 'payment_service';

CREATE DATABASE users_db    OWNER user_service;
CREATE DATABASE trips_db    OWNER trip_service;
CREATE DATABASE payments_db OWNER payment_service;

-- By default every role may connect to every database; remove that.
REVOKE CONNECT ON DATABASE users_db    FROM PUBLIC;
REVOKE CONNECT ON DATABASE trips_db    FROM PUBLIC;
REVOKE CONNECT ON DATABASE payments_db FROM PUBLIC;
