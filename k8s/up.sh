#!/usr/bin/env bash
# Starts mission control on minikube: Kafka, a schema registry, the kawa chart (gateway and studio), the
# kawa-operator chart, mission control as operator resources, the governance rules, the spacecraft and tool pods.
# Idempotent: re-run it to apply new versions. METRICS=1 also deploys Prometheus and Grafana (k8s/metrics.yaml);
# METRICS=0 (the default) leaves them out and removes them if an earlier run deployed them.
#
#   k8s/up.sh
#   GATEWAY_VERSION=0.1.0-rc.3 k8s/up.sh       # versions come from versions.env otherwise
#
# Runs in the minikube profile kawa-demo (MINIKUBE_PROFILE), so other clusters are left alone.
# Needs: minikube, kubectl, helm, docker, envsubst.
set -euo pipefail
source "$(dirname "$0")/env.sh"

step "🛰️  minikube (profile $MINIKUBE_PROFILE)"
# The profile's driver, empty when no profile named $MINIKUBE_PROFILE exists (valid or invalid).
driver=$(minikube profile list -o json 2>/dev/null |
    jq -r --arg p "$MINIKUBE_PROFILE" '[.valid[]?, .invalid[]?] | map(select(.Name == $p))[0].Config.Driver // empty')
# With the docker driver, a node keeps /var on a docker volume but /etc/kubernetes in the container. When
# the container is removed (docker container prune, a Docker Desktop reset), minikube start recreates it on
# the old volume, takes it for an existing cluster and waits 6 minutes for an API server that has no config
# (kubelet: "unable to load bootstrap kubeconfig"). Such a node cannot be restarted, only recreated.
if [ "$driver" = docker ] && ! docker cp "$MINIKUBE_PROFILE:/etc/kubernetes/admin.conf" - >/dev/null 2>&1; then
    echo "♻️  the $MINIKUBE_PROFILE node lost its Kubernetes config (its container was removed); recreating the profile"
    mk delete
    driver=
fi
if [ -z "$driver" ]; then
    mk start --cpus="${MINIKUBE_CPUS:-4}" --memory="${MINIKUBE_MEMORY:-4g}"
elif [ "$(mk status --format '{{.APIServer}}' 2>/dev/null || true)" != Running ]; then
    # an existing cluster keeps its CPU and memory settings
    mk start || { echo "minikube profile $MINIKUBE_PROFILE does not start; recreate it with: minikube delete -p $MINIKUBE_PROFILE" >&2; exit 1; }
fi

step "📦 images"
# A fresh node has no images, and its kubelet pulls them one at a time (cp-schema-registry alone is GBs).
# Images the host's Docker already has, e.g. from the compose demo, are loaded instead; the rest are pulled
# by the node. :local images exist only on the host, so they are always loaded.
node_images=$(mk image ls 2>/dev/null)
for img in "$GATEWAY_IMAGE:$GATEWAY_VERSION" "$STUDIO_IMAGE:$STUDIO_VERSION" "$OPERATOR_IMAGE:$OPERATOR_VERSION" \
    "$KAFKA_IMAGE:$KAFKA_VERSION" "$KAFKA_TOOLS_IMAGE:$KAFKA_VERSION" "$SCHEMA_REGISTRY_IMAGE:$SCHEMA_REGISTRY_VERSION" \
    ${METRICS:+"$PROMETHEUS_IMAGE:$PROMETHEUS_VERSION" "$GRAFANA_IMAGE:$GRAFANA_VERSION"}; do
    if [[ "$img" != *:local ]]; then
        # The node lists Docker Hub images as docker.io/<name>.
        grep -qxF -e "$img" -e "docker.io/$img" <<<"$node_images" && continue
        docker image inspect "$img" >/dev/null 2>&1 || continue
    fi
    echo "📥 loading $img from the host"
    mk image load "$img"
done

step "🧱 namespace $NAMESPACE, Kafka, schema registry"
kc create namespace "$NAMESPACE" --dry-run=client -o yaml | kc apply -f - >/dev/null
envsubst "$SUBST_VARS" < "$DEMO_DIR/k8s/kafka.yaml" | kc apply -f -
envsubst "$SUBST_VARS" < "$DEMO_DIR/k8s/schema-registry.yaml" | kc apply -f -
kc rollout status statefulset/kafka --timeout=600s
kc wait --for=condition=complete job/kafka-topics-init --timeout=600s
kc rollout status deployment/schema-registry --timeout=600s

step "⎈  kawa chart $KAWA_CHART${KAWA_CHART_VERSION:+ $KAWA_CHART_VERSION} ($RELEASE): gateway $GATEWAY_VERSION, studio $STUDIO_VERSION"
# The gateway and the operator share the operator client's secret. Demo only: a fixed value.
kc create secret generic kawa-operator-client --from-literal=client-secret=kawa-operator-secret \
    --dry-run=client -o yaml | kc apply -f - >/dev/null
# chart_ref <chart> <version>: sets CHART and CHART_ARGS for helm. A local directory (relative to the
# demo) is used as is; a repository or OCI reference gets --version.
chart_ref() {
    CHART="$1"; CHART_ARGS=()
    [[ "$CHART" == ../* || "$CHART" == ./* ]] && CHART="$DEMO_DIR/$CHART"
    if [ ! -d "$CHART" ] && [ -n "$2" ]; then CHART_ARGS+=(--version "$2"); fi
}
chart_ref "$KAWA_CHART" "${KAWA_CHART_VERSION:-}"
helm upgrade --install "$RELEASE" "$CHART" ${CHART_ARGS[@]+"${CHART_ARGS[@]}"} \
    --kube-context "$MINIKUBE_PROFILE" -n "$NAMESPACE" \
    -f "$DEMO_DIR/k8s/values-minikube.yaml" \
    --set gateway.image.repository="$GATEWAY_IMAGE",gateway.image.tag="$GATEWAY_VERSION" \
    --set studio.image.repository="$STUDIO_IMAGE",studio.image.tag="$STUDIO_VERSION" \
    --wait --timeout 5m

step "⎈  kawa-operator chart $OPERATOR_CHART ($OPERATOR_RELEASE): operator $OPERATOR_VERSION"
# The operator chart is published with the operator's version, so OPERATOR_VERSION is also the chart
# version. With OPERATOR_VERSION=local, point OPERATOR_CHART at the operator checkout's chart.
chart_ref "$OPERATOR_CHART" "$([ "$OPERATOR_VERSION" = local ] || echo "$OPERATOR_VERSION")"
helm upgrade --install "$OPERATOR_RELEASE" "$CHART" ${CHART_ARGS[@]+"${CHART_ARGS[@]}"} \
    --kube-context "$MINIKUBE_PROFILE" -n "$NAMESPACE" \
    -f "$DEMO_DIR/k8s/operator-values-minikube.yaml" \
    --set image.repository="$OPERATOR_IMAGE",image.tag="$OPERATOR_VERSION" \
    --wait --timeout 5m

step "🛰️  mission control (operator resources)"
kc apply -f "$DEMO_DIR/k8s/mission-control.yaml"
if ! kc wait --for=condition=Ready $KAWA_KINDS --all --timeout=120s >/dev/null; then
    kc get $KAWA_KINDS -o wide
    echo "💥 mission control is not Ready; see REASON above and: kubectl logs deploy/$OPERATOR_RELEASE" >&2
    exit 1
fi
kc get $KAWA_KINDS

step "🧑‍🚀 demo workloads"
for part in scripts clients schemas; do
    kc create configmap "kawa-demo-$part" --from-file="$DEMO_DIR/$part" --dry-run=client -o yaml | kc apply -f - >/dev/null
done
kc delete job kawa-gateway-init kawa-governance --ignore-not-found >/dev/null
kc apply -f "$DEMO_DIR/k8s/governance.yaml"
kc wait --for=condition=complete job/kawa-governance --timeout=300s || { kc logs job/kawa-governance; exit 1; }
kc logs job/kawa-governance | tail -n 1
envsubst "$SUBST_VARS" < "$DEMO_DIR/k8s/demo.yaml" | kc apply -f -
kc rollout status deployment/kawa-spacecraft --timeout=600s
kc rollout status deployment/kawa-tools --timeout=600s
kc rollout status deployment/kawa-avro-tools --timeout=600s

if [ -n "$METRICS" ]; then
    step "📈 metrics: Prometheus $PROMETHEUS_VERSION, Grafana $GRAFANA_VERSION"
    # The config is the repo's metrics/ files, shared with compose. Prometheus scrapes the chart's gateway
    # Service, whose name differs from the compose service `gateway`.
    kc create configmap kawa-prometheus --from-literal=prometheus.yml="$(sed "s/gateway:9404/$RELEASE-gateway:9404/" "$DEMO_DIR/metrics/prometheus.yml")" \
        --dry-run=client -o yaml | kc apply -f - >/dev/null
    kc create configmap kawa-grafana-datasources --from-file="$DEMO_DIR/metrics/grafana/datasources" --dry-run=client -o yaml | kc apply -f - >/dev/null
    kc create configmap kawa-grafana-provider --from-file="$DEMO_DIR/metrics/grafana/provider" --dry-run=client -o yaml | kc apply -f - >/dev/null
    kc create configmap kawa-grafana-dashboards --from-file="$DEMO_DIR/metrics/grafana/dashboards" --dry-run=client -o yaml | kc apply -f - >/dev/null
    envsubst "$SUBST_VARS_METRICS" < "$DEMO_DIR/k8s/metrics.yaml" | kc apply -f -
    # A changed ConfigMap does not restart its pods: roll them so a re-run applies new config.
    kc rollout restart deployment/prometheus deployment/grafana >/dev/null
    kc rollout status deployment/prometheus --timeout=600s
    kc rollout status deployment/grafana --timeout=600s
else
    kc delete deployment/prometheus deployment/grafana service/prometheus service/grafana \
        configmap/kawa-prometheus configmap/kawa-grafana-datasources configmap/kawa-grafana-provider \
        configmap/kawa-grafana-dashboards --ignore-not-found
fi

step "🟢 running"
kc get pods -o custom-columns='POD:.metadata.name,IMAGE:.spec.containers[0].image,STATUS:.status.phase'
printf '\n  \033[1;36m%-14s\033[0m \033[1;32m%-31s\033[0m then \033[4mhttp://localhost:5173/admin/\033[0m   (admin@kawa / admin)\n' "Open studio:" "make k8s-forward-web"
printf '  \033[1;36m%-14s\033[0m \033[1;32m%-31s\033[0m (systems watches telemetry.alerts)\n' "Alerts:" "make k8s-systems-consume-alerts"
[ -z "$METRICS" ] || printf '  \033[1;36m%-14s\033[0m \033[1;32m%-31s\033[0m then \033[4mhttp://localhost:3000\033[0m   (Prometheus: :9090)\n' "Metrics:" "make k8s-forward-web"
printf '  \033[1;36m%-14s\033[0m \033[1;32m%-31s\033[0m (k8s-* targets)\n' "More:" "make help"
