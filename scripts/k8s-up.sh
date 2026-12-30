#!/usr/bin/env bash
# One command from source to a running cluster: a local k3d cluster with KEDA and the whole platform.
#
#   export JAVA_HOME=...            # JDK 25 (for the Gradle build)
#   scripts/k8s-up.sh               # idempotent: re-run after a code change to build, import and roll out
#   export KUBECONFIG=~/.config/ride-dispatch/kubeconfig
#   kubectl get pods
#
# Needs docker, k3d, kubectl, helm and openssl. The kubeconfig is written to $RD_KUBECONFIG (default
# ~/.config/ride-dispatch/kubeconfig), never into ~/.kube/config. The ingress listens on localhost:$RD_K8S_PORT
# (default 8080; do not run the local bootRun gateway at the same time).
set -euo pipefail

CLUSTER=ride-dispatch
PORT="${RD_K8S_PORT:-8080}"
KEDA_VERSION=2.21.2
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export KUBECONFIG="${RD_KUBECONFIG:-$HOME/.config/ride-dispatch/kubeconfig}"
SERVICES=(user-service trip-service pricing-service payment-service api-gateway location-service realtime-gateway dispatch-service)
TAG=dev

step() { printf '\n==> %s\n' "$*"; }
for tool in docker k3d kubectl helm openssl; do
  command -v "$tool" > /dev/null || { echo "missing: $tool" >&2; exit 1; }
done
cd "$ROOT"

step "Build jars"
./gradlew --quiet bootJar :services:mock-psp:installDist

step "Cluster '$CLUSTER'"
if ! k3d cluster get "$CLUSTER" > /dev/null 2>&1; then
  k3d cluster create "$CLUSTER" --servers 1 --agents 0 \
    --port "127.0.0.1:${PORT}:80@loadbalancer" \
    --kubeconfig-update-default=false --kubeconfig-switch-context=false --wait
fi
mkdir -p "$(dirname "$KUBECONFIG")"
k3d kubeconfig get "$CLUSTER" > "$KUBECONFIG"
chmod 600 "$KUBECONFIG"

step "Images"
images=()
for svc in "${SERVICES[@]}"; do
  docker build --quiet -f infra/docker/Dockerfile.service \
    --build-arg "JAR=services/${svc}/build/libs/${svc}-0.1.0-SNAPSHOT.jar" -t "ride-dispatch/${svc}:${TAG}" . > /dev/null
  images+=("ride-dispatch/${svc}:${TAG}")
done
docker build --quiet -f infra/docker/Dockerfile.mock-psp -t "ride-dispatch/mock-psp:${TAG}" . > /dev/null
images+=("ride-dispatch/mock-psp:${TAG}")
k3d image import --cluster "$CLUSTER" "${images[@]}"

step "KEDA ${KEDA_VERSION}"
helm upgrade --install keda keda --repo https://kedacore.github.io/charts --version "$KEDA_VERSION" \
  --namespace keda --create-namespace --wait --timeout 5m > /dev/null

step "Secrets"
if ! kubectl get secret rd-secrets > /dev/null 2>&1; then
  # Generated in the cluster's Secret only: nothing is written to disk or to the repository.
  kubectl create secret generic rd-secrets \
    --from-file=signing-key.pem=<(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2> /dev/null) \
    --from-literal=quote-key="$(openssl rand -base64 32)" \
    --from-literal=dispatch-client-secret="$(openssl rand -hex 24)" \
    --from-literal=psp-api-key="sk_k8s_$(openssl rand -hex 16)" \
    --from-literal=operator-password="$(openssl rand -base64 18)" > /dev/null
  echo "created rd-secrets"
else
  echo "rd-secrets exists (kept)"
fi

step "Platform"
# Images keep the tag "dev"; a new digest only rolls pods when the pod template changes, so stamp it.
helm upgrade --install rd deploy/helm/ride-dispatch --wait --timeout 10m \
  --set-string "podAnnotations.build=$(date +%s)" > /dev/null
kubectl rollout status deployment --timeout 5m > /dev/null

step "Ready"
kubectl get pods -o wide
cat <<EOF

  API          http://localhost:${PORT}/api/v1/...
  WebSockets   ws://localhost:${PORT}/ws/driver   ws://localhost:${PORT}/ws/rider
  Ops map      http://localhost:${PORT}/ops/map.html   (ops@ride-dispatch.local; password:
               kubectl get secret rd-secrets -o jsonpath='{.data.operator-password}' | base64 -d)

  export KUBECONFIG=${KUBECONFIG}
  scripts/k8s-down.sh to delete the cluster.
EOF
