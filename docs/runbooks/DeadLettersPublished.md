# DeadLettersPublished

**Meaning:** a consumer received a record it cannot process (malformed JSON, invalid values) and moved it to
`<topic>.DLT` so the partition keeps flowing.

**Impact:** whatever that record meant did not happen (e.g. a trip event not applied by dispatch or payments).

**Confirm:** read it: Kafka UI (http://localhost:8085) → topic `<topic>.DLT`. Headers carry the original
topic/partition/offset and the exception (`kafka_dlt-exception-message`).

**Likely causes:** a producer bug or an incompatible schema change (only additive changes are allowed within `.v1`).

**Mitigate:** fix the producer or consumer, then replay the record from the DLT to the original topic. All
consumers are idempotent, so replaying is safe.
