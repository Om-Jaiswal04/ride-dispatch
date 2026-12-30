# KafkaConsumerLagHigh

**Meaning:** a service's consumer is more than 5,000 records behind on a partition for 5 minutes.

**Impact:** delayed dispatch, payments, pushes or positions, depending on the service.

**Confirm:** `kafka_consumer_fetch_manager_records_lag_max` by application; Kafka UI → consumer groups.

**Likely causes:** the consumer is slow (its dependency — Redis, database, trip-service — is slow) or stopped;
a traffic spike.

**Mitigate:** fix the dependency; scale the consumer (up to the partition count). The KEDA autoscaling planned for
Phase 9 uses this metric.
