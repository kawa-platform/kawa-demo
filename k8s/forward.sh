#!/usr/bin/env bash
# Port-forwards kawa studio to http://localhost:5173 and the gateway admin API to
# http://localhost:8080 (the studio rc image calls the admin API there from the browser). When the metrics
# stack is deployed (make k8s-up METRICS=1), also Grafana to http://localhost:3000 and Prometheus to
# http://localhost:9090.
# Runs until Ctrl-C.
set -euo pipefail
source "$(dirname "$0")/env.sh"

kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" port-forward "svc/$RELEASE-studio" "${STUDIO_PORT:-5173}:80" &
kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" port-forward "svc/$RELEASE-gateway" "${ADMIN_PORT:-8080}:8080" &
if kc get svc grafana prometheus >/dev/null 2>&1; then
    kc port-forward svc/grafana "${GRAFANA_PORT:-3000}:3000" &
    kc port-forward svc/prometheus "${PROMETHEUS_PORT:-9090}:9090" &
    echo "📊 grafana: http://localhost:${GRAFANA_PORT:-3000}   prometheus: http://localhost:${PROMETHEUS_PORT:-9090}"
fi
trap 'kill $(jobs -p) 2>/dev/null' EXIT INT TERM
echo "🖥️  kawa studio: http://localhost:${STUDIO_PORT:-5173}/admin/   (Ctrl-C to stop)"
wait
