-- Phase 6: the trip shows its payment outcome (a projection of payment.events.v1, written only by that consumer).
ALTER TABLE trips ADD COLUMN payment_status VARCHAR(16)
    CHECK (payment_status IN ('AUTHORIZED', 'CAPTURED', 'VOIDED', 'FAILED'));
