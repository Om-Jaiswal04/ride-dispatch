#!/usr/bin/env bash
# Validates the Prometheus alert rules and runs their unit tests (each alert must fire on a synthetic incident and
# stay silent on healthy data), using promtool from the same Prometheus image as docker-compose. Also checks that
# every alert has a runbook. Requires Docker.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

image=$(grep -oE 'prom/prometheus:[^ "]+' infra/docker-compose.yml | head -1)
rules="$PWD/infra/prometheus/rules"

docker run --rm --entrypoint promtool -v "$rules:/rules:ro" "$image" check rules /rules/ride-dispatch.yml
docker run --rm --entrypoint promtool -v "$rules:/rules:ro" -w /rules "$image" test rules ride-dispatch.test.yml

missing=0
for runbook in $(grep -oE 'docs/runbooks/[A-Za-z]+\.md' infra/prometheus/rules/ride-dispatch.yml | sort -u); do
  if [[ ! -f "$runbook" ]]; then
    echo "ERROR: missing runbook $runbook" >&2
    missing=1
  fi
done
alerts=$(grep -cE '^\s+- alert:' infra/prometheus/rules/ride-dispatch.yml)
with_runbook=$(grep -cE '^\s+runbook: docs/runbooks/' infra/prometheus/rules/ride-dispatch.yml)
if [[ "$alerts" != "$with_runbook" ]]; then
  echo "ERROR: $alerts alerts but $with_runbook runbook annotations" >&2
  missing=1
fi
[[ $missing == 0 ]] && echo "OK: $alerts alerts, all tested and all with runbooks"
exit $missing
