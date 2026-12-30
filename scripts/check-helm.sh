#!/usr/bin/env bash
# The Helm chart lints, renders, and carries exact copies of the infrastructure files it embeds (Helm can only read
# files inside the chart directory, so files/ duplicates infra/ and this guard keeps them identical).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CHART="$ROOT/deploy/helm/ride-dispatch"
status=0

for pair in "infra/postgres/init/01-databases.sql:files/01-databases.sql" "infra/kafka/create-topics.sh:files/create-topics.sh"; do
  original="$ROOT/${pair%%:*}" copy="$CHART/${pair##*:}"
  if ! cmp -s "$original" "$copy"; then
    echo "FAIL: ${pair##*:} differs from ${pair%%:*} (copy it into the chart)"
    status=1
  fi
done

helm lint --strict "$CHART" > /dev/null || { helm lint --strict "$CHART"; status=1; }
rendered="$(helm template rd "$CHART")"
kinds="$(grep -c '^kind:' <<< "$rendered")"
for kind in Deployment StatefulSet Service Ingress ScaledObject PodDisruptionBudget NetworkPolicy Job; do
  grep -q "^kind: $kind$" <<< "$rendered" || { echo "FAIL: no $kind rendered"; status=1; }
done
[ "$status" -eq 0 ] && echo "OK: chart lints, renders $kinds objects, embedded infra files match"
exit "$status"
