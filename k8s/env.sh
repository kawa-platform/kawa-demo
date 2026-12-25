# Sourced by the k8s scripts: loads versions.env without overriding values already set in the
# environment, so `GATEWAY_VERSION=edge k8s/up.sh` wins over the file.
DEMO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
while IFS='=' read -r key value; do
    [[ "$key" =~ ^[A-Z_][A-Z0-9_]*$ ]] || continue
    [ -n "${!key+x}" ] || export "$key=$value"
done < "$DEMO_DIR/versions.env"
# The demo runs in its own minikube profile (and kubectl context), apart from any other cluster.
MINIKUBE_PROFILE="${MINIKUBE_PROFILE:-kawa-demo}"
NAMESPACE="${NAMESPACE:-kawa-demo}"
RELEASE="${RELEASE:-kawa}"
OPERATOR_RELEASE="${OPERATOR_RELEASE:-kawa-operator}"
# METRICS=1 (make k8s-up METRICS=1) deploys Prometheus and Grafana as well (k8s/metrics.yaml). METRICS=0 (the
# default) leaves them out. Normalised here to 1 or empty, so the scripts can test for non-empty.
[ "${METRICS:-}" = 1 ] || METRICS=
GRAFANA_ADMIN_PASSWORD="${GRAFANA_ADMIN_PASSWORD:-admin}"
SUBST_VARS='${KAFKA_IMAGE} ${KAFKA_TOOLS_IMAGE} ${KAFKA_VERSION} ${SCHEMA_REGISTRY_IMAGE} ${SCHEMA_REGISTRY_VERSION}'
SUBST_VARS_METRICS='${PROMETHEUS_IMAGE} ${PROMETHEUS_VERSION} ${GRAFANA_IMAGE} ${GRAFANA_VERSION} ${GRAFANA_ADMIN_PASSWORD}'
export GRAFANA_ADMIN_PASSWORD
# The operator's resource kinds, fully qualified: roles and groups alone would mean Kubernetes RBAC.
KAWA_KINDS=virtualtopics.kawa-platform.github.io,clients.kawa-platform.github.io,roles.kawa-platform.github.io,groups.kawa-platform.github.io
mk() { minikube -p "$MINIKUBE_PROFILE" "$@"; }
kc() { kubectl --context "$MINIKUBE_PROFILE" -n "$NAMESPACE" "$@"; }
step() { printf '\n\033[1m── %s\033[0m\n' "$*"; }
