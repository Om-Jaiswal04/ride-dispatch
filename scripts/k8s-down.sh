#!/usr/bin/env bash
# Deletes the local k3d cluster created by scripts/k8s-up.sh (and with it every pod, volume and secret in it).
set -euo pipefail
k3d cluster delete ride-dispatch
