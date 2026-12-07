#!/usr/bin/env bash
# Port-forwards what runs on minikube for a laptop, until Ctrl-C:
#   kawa studio        http://localhost:5173/admin/
#   gateway admin API  http://localhost:8080 (the studio calls it from the browser)
#   gateway Kafka      localhost:9092 (the external listener, pod port 9093)
set -euo pipefail
source "$(dirname "$0")/env.sh"

kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" port-forward "svc/$RELEASE-studio" "${STUDIO_PORT:-5173}:80" &
kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" port-forward "svc/$RELEASE-gateway" "${ADMIN_PORT:-8080}:8080" &
kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" port-forward deploy/kawa-gateway 9092:9093 &
trap 'kill $(jobs -p) 2>/dev/null' EXIT INT TERM
echo "🖥️  kawa studio: http://localhost:${STUDIO_PORT:-5173}/admin/"
echo "📡 Kafka clients: localhost:9092   (Ctrl-C to stop)"
wait
