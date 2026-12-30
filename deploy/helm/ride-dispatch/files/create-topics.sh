#!/usr/bin/env bash
# Creates every topic with explicit partitions and retention (see docs/PLAN.md §6.2). Idempotent.
# Topic names must match com.ridedispatch.common.events.Topics (enforced by a unit test).
set -euo pipefail

BOOTSTRAP="${BOOTSTRAP:-localhost:9092}"
KT=/opt/kafka/bin/kafka-topics.sh

HOUR=3600000
DAY=$((24 * HOUR))

create() { # name partitions config...
  local name=$1 partitions=$2; shift 2
  local args=()
  for c in "$@"; do args+=(--config "$c"); done
  "$KT" --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
    --topic "$name" --partitions "$partitions" --replication-factor 1 "${args[@]}"
}

# name                 partitions  config
create driver.location.v1  24  "retention.ms=$DAY"
create trip.events.v1      12  "retention.ms=$((7 * DAY))"
create dispatch.events.v1  12  "retention.ms=$((7 * DAY))"
create payment.events.v1    6  "retention.ms=$((7 * DAY))"
create notifications.v1    12  "retention.ms=$DAY"
create surge.v1             6  "cleanup.policy=compact"
create surge.supply.v1      6  "retention.ms=$HOUR"

# Dead-letter topics, named <topic>.DLT (Topics.deadLetterOf). NOTE: Spring Kafka's DeadLetterPublishingRecoverer
# defaults to "<topic>-dlt", so every consumer configures its destination explicitly. It publishes to the SAME
# partition number as the source record, so each DLT needs at least as many partitions as its source.
for spec in driver.location.v1:24 trip.events.v1:12 dispatch.events.v1:12 payment.events.v1:6 notifications.v1:12; do
  create "${spec%%:*}.DLT" "${spec##*:}" "retention.ms=$((14 * DAY))"
done

echo "Topics:"
"$KT" --bootstrap-server "$BOOTSTRAP" --list
