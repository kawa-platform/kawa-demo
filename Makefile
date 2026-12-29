# kawa-demo: mission control on the kawa platform, on Docker Compose or minikube. `make help` lists the targets.
#
# Component versions live in versions.env. Override any of them for one run:
#   make compose-up GATEWAY_VERSION=0.1.0-rc.3
#   STUDIO_VERSION=edge make k8s-up

SHELL := /bin/bash
.DEFAULT_GOAL := help

# Load versions.env without overriding values from the environment or the make command line.
VERSION_VARS := $(shell sed -n 's/^\([A-Z_][A-Z0-9_]*\)=.*/\1/p' versions.env)
$(foreach v,$(VERSION_VARS),$(eval $(v) ?= $(shell sed -n 's/^$(v)=//p' versions.env)))
export $(VERSION_VARS)

COMPOSE := docker compose -f compose/docker-compose.yml --env-file versions.env

MAX ?=
GROUP ?=
PROTOCOL ?= classic
MAX_WAIT ?= 30
DURATION ?= 60
NAME ?=
PARTITIONS ?= 3
CONFIGS ?=

# The data flows scenario (make flows-up). huge has five times the clients, so it needs more memory.
SCALE ?= large
REPLICAS ?= 1
FLOWS_MEMORY ?= $(if $(filter huge,$(SCALE)),2g,768m)
export SCALE REPLICAS FLOWS_MEMORY

# Every tool run uses the running gateway: --no-deps, so it never starts or recreates it.
COMPOSE_RUN = $(COMPOSE) run --rm --no-deps

# $(call consume,CLIENT,TOPIC[,default GROUP]) and $(call produce,CLIENT,TOPIC), through the gateway.
consume = $(COMPOSE_RUN) -e CLIENT=$(1) -e TOPIC=$(2) -e MAX=$(MAX) -e MAX_WAIT=$(MAX_WAIT) -e GROUP=$(or $(GROUP),$(3)) -e PROTOCOL=$(PROTOCOL) tools /bin/sh /demo/scripts/consume.sh
produce = $(COMPOSE_RUN) -e CLIENT=$(1) -e TOPIC=$(2) tools /bin/sh /demo/scripts/send.sh
k8s-consume = $(KC_EXEC) deploy/kawa-tools -- env CLIENT=$(1) TOPIC=$(2) MAX=$(MAX) MAX_WAIT=$(MAX_WAIT) GROUP=$(or $(GROUP),$(3)) PROTOCOL=$(PROTOCOL) /bin/sh /demo/scripts/consume.sh
k8s-produce = $(KC_EXEC) deploy/kawa-tools -- env CLIENT=$(1) TOPIC=$(2) /bin/sh /demo/scripts/send.sh

# Lots of telemetry for DURATION seconds, next to the spacecraft's steady one per second. timeout exits 124 when time is up.
BURST = timeout $(DURATION) sh /demo/scripts/produce-telemetry.sh

# $(call require-client-topic,EXAMPLE): stops the client-... targets, also under make -n.
require-client-topic = $(if $(and $(CLIENT),$(TOPIC)),,$(error $@: missing $(strip $(if $(CLIENT),,CLIENT) $(if $(TOPIC),,TOPIC)), e.g. make $@ $(1)))

# The topic kafka-consume-without-gateway reads, straight from the broker.
KAFKA_TOPIC = $(or $(TOPIC),telemetry.raw)
KAFKA_CONSUME = /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic $(KAFKA_TOPIC) \
	--from-beginning --property print.timestamp=true $(if $(MAX),--max-messages $(MAX) --timeout-ms 15000)

# The consumer groups kafka-groups lists, or with GROUP the members and assignment of one group.
GROUPS_CMD = $(if $(GROUP),/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 --describe --group $(GROUP) --members --verbose,/opt/kafka/bin/kafka-groups.sh --bootstrap-server kafka:9092 --list)

KAWA_IMAGES = $(GATEWAY_IMAGE):$(GATEWAY_VERSION) $(STUDIO_IMAGE):$(STUDIO_VERSION)
# Components whose version is `local`: built from *_SRC before compose-up / k8s-up.
LOCAL_BUILDS = $(if $(filter local,$(GATEWAY_VERSION)),build-gateway) $(if $(filter local,$(STUDIO_VERSION)),build-studio)

ALL_IMAGES = $(KAWA_IMAGES) $(OPERATOR_IMAGE):$(OPERATOR_VERSION) $(KAFKA_IMAGE):$(KAFKA_VERSION) $(KAFKA_TOOLS_IMAGE):$(KAFKA_VERSION) \
	$(SCHEMA_REGISTRY_IMAGE):$(SCHEMA_REGISTRY_VERSION) $(PROMETHEUS_IMAGE):$(PROMETHEUS_VERSION) $(GRAFANA_IMAGE):$(GRAFANA_VERSION)

# METRICS=1 adds Prometheus and Grafana to compose-up and k8s-up. METRICS=0 (the default) leaves them out,
# and a re-run removes a stack an earlier METRICS=1 run left behind. Any other value counts as 0.
METRICS ?=
ifeq ($(METRICS),1)
METRICS_ON := 1
else
METRICS_ON :=
endif

.PHONY: help
help: ## List the targets
	@awk 'BEGIN {FS = ":.*## "} /^[a-z0-9-]+:.*## / {printf "  \033[36m%-42s\033[0m %s\n", $$1, $$2} /^## / {printf "\n%s\n", substr($$0, 4)}' $(MAKEFILE_LIST)

## Versions
.PHONY: versions
versions: ## Show the effective component versions and check every image tag exists
	@for v in $(VERSION_VARS); do printf '  %-24s %s\n' "$$v" "$${!v}"; done
	@echo
	@ok=1; for img in $(ALL_IMAGES); do \
		if [[ "$$img" == *:local ]]; then printf '  \033[33mlocal\033[0m %-58s built from source\n' "$$img"; continue; fi; \
		archs=$$(docker manifest inspect "$$img" 2>/dev/null | jq -r '[.manifests[]?.platform | select(.os == "linux") | .architecture] | unique | join(",")' 2>/dev/null); \
		if docker manifest inspect "$$img" >/dev/null 2>&1; then printf '  \033[32mok\033[0m   %-58s %s\n' "$$img" "$${archs:-single-arch}"; \
		else printf '  \033[31mmissing\033[0m %s\n' "$$img"; ok=0; fi; \
	done; [ $$ok = 1 ] || { echo; echo "Some tags do not exist (kawa image tags have no leading v: 0.1.0-rc.2)."; exit 1; }

.PHONY: pull
pull: ## Pull every image of the demo
	@for img in $(ALL_IMAGES); do [[ "$$img" == *:local ]] || docker pull -q "$$img"; done

.PHONY: build-gateway build-studio build-local
build-gateway: ## Build the gateway image from GATEWAY_SRC, tagged :local
	docker build -t $(GATEWAY_IMAGE):local $(GATEWAY_SRC)

build-studio: ## Build the studio image from STUDIO_SRC, tagged :local
	docker build -t $(STUDIO_IMAGE):local $(STUDIO_SRC)

build-local: build-gateway build-studio ## Build both; versions set to `local` are built by compose-up / k8s-up anyway

## Docker Compose
.PHONY: compose-up
compose-up: $(LOCAL_BUILDS) ## Start mission control on compose (Kafka, schema registry, gateway, studio, gateway-init, spacecraft); METRICS=1 adds Prometheus and Grafana, METRICS=0 (default) removes them
	$(if $(METRICS_ON),,$(COMPOSE) --profile metrics rm --stop --force --volumes prometheus grafana)
	$(COMPOSE) $(if $(METRICS_ON),--profile metrics) up -d --remove-orphans
	@[ "$$($(COMPOSE) ps -a gateway-init --format '{{.ExitCode}}')" = 0 ] || { $(COMPOSE) logs gateway-init; echo "💥 gateway-init failed"; exit 1; }
	@echo
	@$(COMPOSE) ps --format '{{.Service}} {{.Image}}' gateway studio | \
		awk '{ split($$2, ref, ":"); printf "  %-13s %s   (%s)\n", "kawa " $$1, ref[length(ref)], $$2 }'
	@echo
	@echo "  🖥️  kawa studio   http://localhost:5173/admin/   (admin@kawa / $${KAWA_ADMIN_PASSWORD:-admin})"
	@echo "  📡 gateway      localhost:9092 (SASL PLAIN: spacecraft, director, systems, navigator / <name>-secret)"
	@echo "  🔧 admin API     http://localhost:8080          (token: make admin-token)"
	@echo "  📈 metrics       http://localhost:9404/metrics"
	$(if $(METRICS_ON),@echo "  📊 grafana       http://localhost:3000          (viewer without login; admin / $${GRAFANA_ADMIN_PASSWORD:-admin} to edit)")
	$(if $(METRICS_ON),@echo "  🔥 prometheus    http://localhost:9090")
	@echo
	@echo "  👉 next: make systems-consume-alerts   (systems watches telemetry alerts)   |   make help"

.PHONY: compose-down
compose-down: ## Stop the compose demo and delete its data
	$(COMPOSE) --profile tools --profile metrics --profile flows down -v --remove-orphans

.PHONY: compose-ps
compose-ps: ## Show the compose demo's containers and their images
	$(COMPOSE) ps -a --format 'table {{.Service}}\t{{.Image}}\t{{.Status}}'

.PHONY: compose-gateway-logs
compose-gateway-logs: ## Follow the gateway's logs
	$(COMPOSE) logs -f gateway

.PHONY: flows-up
flows-up: ## Start only the data flows clients on a running demo (make compose-up first); SCALE=small|large|huge (large), REPLICAS=n (1)
	@id=$$($(COMPOSE) ps -q gateway); [ -n "$$id" ] && [ "$$(docker inspect -f '{{.State.Health.Status}}' $$id)" = healthy ] || { echo "💥 the gateway is not running and healthy: run make compose-up first"; exit 1; }
	@docker exec $$($(COMPOSE) ps -q gateway) nc -w 2 gateway 9093 </dev/null || { echo "💥 the running gateway has no data flows listener: run make compose-up from this checkout"; exit 1; }
	$(COMPOSE) --profile flows up -d --no-deps --build flows-init
	@[ "$$(docker wait $$($(COMPOSE) --profile flows ps -a -q flows-init))" = 0 ] || { $(COMPOSE) --profile flows logs flows-init; echo "💥 flows-init failed"; exit 1; }
	$(COMPOSE) --profile flows up -d --no-deps --scale flows-simulator=$(REPLICAS) flows-simulator
	@echo "  🌐 data flows ($(SCALE), $(REPLICAS) replica(s)) in kawa studio: http://localhost:5173/admin/   |   make flows-logs"

.PHONY: flows-down
flows-down: ## Stop and remove only the data flows clients; the demo keeps running, topics and grants stay until compose-down
	$(COMPOSE) --profile flows rm --stop --force flows-simulator flows-init

.PHONY: flows-logs
flows-logs: ## Follow the data flows simulator's logs
	$(COMPOSE) --profile flows logs -f flows-init flows-simulator

.PHONY: flows-chaos
flows-chaos: ## Every INTERVAL seconds (120) stop one simulator replica for DOWNTIME seconds (60), until Ctrl-C
	@COMPOSE="$(COMPOSE) --profile flows" scripts/flows-chaos.sh

.PHONY: admin-token
admin-token: ## Print an admin API access token for admin@kawa (export KAWA_TOKEN=$(make -s admin-token))
	@ADMIN_URL=$${ADMIN_URL:-http://localhost:8080} scripts/token.sh

.PHONY: gateway-init
gateway-init: ## Re-run the mission control gateway setup (virtual topics, clients, RBAC)
	$(COMPOSE_RUN) admin /demo/scripts/gateway-init.sh

.PHONY: gateway-reload-governance
gateway-reload-governance: ## Load the governance rules into the gateway again, e.g. after editing governance.sh
	$(COMPOSE_RUN) admin /demo/scripts/governance.sh

.PHONY: gateway-change-alerts
gateway-change-alerts: ## Change the telemetry.alerts transformations in the gateway, live
	$(COMPOSE_RUN) admin /demo/scripts/alerts-v2.sh

.PHONY: gateway-restore-alerts
gateway-restore-alerts: ## Restore the original telemetry.alerts transformations (re-runs gateway-init)
	$(COMPOSE_RUN) admin /demo/scripts/gateway-init.sh

.PHONY: spacecraft-produce-navigation
spacecraft-produce-navigation: ## spacecraft produces Avro state vectors to navigation.raw
	@$(COMPOSE_RUN) -e CLIENT=spacecraft -e TOPIC=navigation.raw avro /demo/scripts/produce-state-vectors.sh

.PHONY: spacecraft-produce-telemetry-burst
spacecraft-produce-telemetry-burst: ## spacecraft produces lots of telemetry to telemetry.raw for DURATION seconds (default 60)
	@$(COMPOSE_RUN) -T -e INTERVAL=0.005 tools $(BURST) || [ $$? = 124 ]
	@echo "burst done"

.PHONY: navigator-consume-artemis-navigation
navigator-consume-artemis-navigation: ## navigator consumes navigation.artemis (served as JSON); MAX=n to stop after n, PROTOCOL=classic|consumer
	@$(call consume,navigator,navigation.artemis,navigator.trajectory)

.PHONY: systems-consume-alerts
systems-consume-alerts: ## systems consumes telemetry.alerts; MAX=n to stop after n, PROTOCOL=classic|consumer
	@$(call consume,systems,telemetry.alerts)

.PHONY: director-produce-command
director-produce-command: ## director produces a command to commands.uplink
	@$(call produce,director,commands.uplink)

.PHONY: spacecraft-consume-commands
spacecraft-consume-commands: ## Follow what spacecraft consumes from commands.uplink
	$(COMPOSE) logs -f --no-log-prefix spacecraft

.PHONY: director-create-topic
director-create-topic: ## director creates topic NAME (PARTITIONS=3, CONFIGS=k=v,...), so governance applies
	@$(COMPOSE_RUN) -e CLIENT=director -e NAME=$(NAME) -e PARTITIONS=$(PARTITIONS) -e CONFIGS=$(CONFIGS) tools /bin/sh /demo/scripts/create-topic.sh

.PHONY: topics
topics: ## List the topics the gateway advertises to CLIENT (default director)
	@$(COMPOSE_RUN) -e CLIENT=$(or $(CLIENT),director) tools /bin/sh /demo/scripts/list-topics.sh

.PHONY: groups
groups: ## List the consumer groups with their type and protocol; GROUP=g shows its members and assignment
	@$(COMPOSE_RUN) tools $(GROUPS_CMD)

.PHONY: client-consume-topic
client-consume-topic: ## CLIENT consumes TOPIC through the gateway (both required); MAX=n, GROUP=g, PROTOCOL=classic|consumer
	$(call require-client-topic,CLIENT=systems TOPIC=telemetry.alerts)
	@$(call consume,$(CLIENT),$(TOPIC))

.PHONY: client-produce-command
client-produce-command: ## CLIENT produces a command to TOPIC through the gateway (both required)
	$(call require-client-topic,CLIENT=director TOPIC=commands.uplink)
	@$(call produce,$(CLIENT),$(TOPIC))

.PHONY: kafka-consume-without-gateway
kafka-consume-without-gateway: ## Consume TOPIC (default telemetry.raw) from the Kafka broker, bypassing the gateway
	@echo "consuming $(KAFKA_TOPIC) from the broker directly (no gateway: no filters, no RBAC)" >&2
	@$(COMPOSE_RUN) tools $(KAFKA_CONSUME)

## Minikube
.PHONY: k8s-up
k8s-up: $(LOCAL_BUILDS) ## Start mission control on minikube (Kafka, schema registry, kawa and kawa-operator charts, telemetry); METRICS=1 adds Prometheus and Grafana, METRICS=0 (default) removes them
	METRICS=$(METRICS_ON) k8s/up.sh

.PHONY: k8s-forward-web
k8s-forward-web: ## Port-forward studio (5173), the admin API (8080) and, if deployed, Grafana (3000) and Prometheus (9090)
	k8s/forward.sh

.PHONY: k8s-forward-kafka
k8s-forward-kafka: ## Port-forward the gateway's external Kafka listener to localhost:9092 (Ctrl-C to stop)
	$(KC) port-forward deploy/kawa-gateway 9092:9093

KC = kubectl --context $${MINIKUBE_PROFILE:-kawa-demo} -n kawa-demo
KC_EXEC = $(KC) exec $$([ -t 0 ] && echo -it || echo -i)

.PHONY: k8s-ps
k8s-ps: ## Show the minikube demo's pods and their images
	$(KC) get pods -o custom-columns='POD:.metadata.name,IMAGE:.spec.containers[0].image,STATUS:.status.phase'

.PHONY: k8s-admin-token
k8s-admin-token: ## Print an admin API access token for the minikube gateway
	@k8s/admin.sh token.sh

.PHONY: k8s-resources
k8s-resources: ## Show mission control's operator resources (virtual topics, clients, roles, groups) and their status
	@$(KC) get $$(source k8s/env.sh && echo $$KAWA_KINDS) -o wide

.PHONY: k8s-gateway-reload-governance
k8s-gateway-reload-governance: ## Load the governance rules into the gateway again
	k8s/admin.sh governance.sh

.PHONY: k8s-gateway-change-alerts
k8s-gateway-change-alerts: ## Change the telemetry.alerts transformations live (patches the VirtualTopic)
	$(KC) patch virtualtopic telemetry.alerts --type merge --patch-file k8s/alerts-v2.yaml

.PHONY: k8s-gateway-restore-alerts
k8s-gateway-restore-alerts: ## Restore the original telemetry.alerts transformations (re-applies mission-control.yaml)
	$(KC) apply -f k8s/mission-control.yaml

.PHONY: k8s-spacecraft-produce-navigation
k8s-spacecraft-produce-navigation: ## spacecraft produces Avro state vectors to navigation.raw
	@$(KC) exec deploy/kawa-avro-tools -- env CLIENT=spacecraft TOPIC=navigation.raw /demo/scripts/produce-state-vectors.sh

.PHONY: k8s-spacecraft-produce-telemetry-burst
k8s-spacecraft-produce-telemetry-burst: ## spacecraft produces lots of telemetry to telemetry.raw for DURATION seconds (default 60)
	@$(KC) exec deploy/kawa-tools -- env INTERVAL=0.005 $(BURST) || [ $$? = 124 ]
	@echo "burst done"

.PHONY: k8s-navigator-consume-artemis-navigation
k8s-navigator-consume-artemis-navigation: ## navigator consumes navigation.artemis (served as JSON); MAX=n, PROTOCOL=classic|consumer
	@$(call k8s-consume,navigator,navigation.artemis,navigator.trajectory)

.PHONY: k8s-systems-consume-alerts
k8s-systems-consume-alerts: ## systems consumes telemetry.alerts; MAX=n to stop after n, PROTOCOL=classic|consumer
	@$(call k8s-consume,systems,telemetry.alerts)

.PHONY: k8s-director-produce-command
k8s-director-produce-command: ## director produces a command to commands.uplink
	@$(call k8s-produce,director,commands.uplink)

.PHONY: k8s-spacecraft-consume-commands
k8s-spacecraft-consume-commands: ## Follow what spacecraft consumes from commands.uplink
	$(KC) logs -f deploy/kawa-spacecraft

.PHONY: k8s-director-create-topic
k8s-director-create-topic: ## director creates topic NAME through the gateway, so governance applies
	@$(KC_EXEC) deploy/kawa-tools -- env CLIENT=director NAME=$(NAME) PARTITIONS=$(PARTITIONS) CONFIGS=$(CONFIGS) /bin/sh /demo/scripts/create-topic.sh

.PHONY: k8s-client-consume-topic
k8s-client-consume-topic: ## CLIENT consumes TOPIC through the gateway (both required); MAX=n, GROUP=g, PROTOCOL=classic|consumer
	$(call require-client-topic,CLIENT=systems TOPIC=telemetry.alerts)
	@$(call k8s-consume,$(CLIENT),$(TOPIC))

.PHONY: k8s-client-produce-command
k8s-client-produce-command: ## CLIENT produces a command to TOPIC through the gateway (both required)
	$(call require-client-topic,CLIENT=director TOPIC=commands.uplink)
	@$(call k8s-produce,$(CLIENT),$(TOPIC))

.PHONY: k8s-kafka-consume-without-gateway
k8s-kafka-consume-without-gateway: ## Consume TOPIC (default telemetry.raw) from the Kafka broker, bypassing the gateway
	@echo "consuming $(KAFKA_TOPIC) from the broker directly (no gateway: no filters, no RBAC)" >&2
	@$(KC_EXEC) deploy/kawa-tools -- $(KAFKA_CONSUME)

.PHONY: k8s-groups
k8s-groups: ## List the consumer groups with their type and protocol; GROUP=g shows its members and assignment
	@$(KC_EXEC) deploy/kawa-tools -- $(GROUPS_CMD)

.PHONY: k8s-down
k8s-down: ## Remove the demo from minikube
	k8s/down.sh
