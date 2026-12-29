# kawa-demo

Mission control on the kawa platform. A spacecraft streams telemetry through **kawa gateway** into Kafka, and
sends state vectors the same way on demand. Each flight controller's console gets exactly the view it needs, and
only the flight director may uplink commands to the crew. Governance keeps the mission's topics in order, and
everything is managed from **kawa studio**.

![Mission control: the spacecraft streams through kawa gateway, which serves filtered and transformed virtual topics to the systems and navigator consoles and lets only the flight director uplink commands](docs/mission-control.svg)

The demo shows **SASL clients**, **RBAC**, **filtered and transformed virtual topics (JSON and Avro)**
and **governance rules**, with live data. There are two ways to run it, and both tell the same story:

|               | Docker Compose                        | minikube                                              |
|---------------|---------------------------------------|-------------------------------------------------------|
| Start         | `make compose-up`                     | `make k8s-up`                                         |
| Studio        | http://localhost:5173/admin/          | `make k8s-forward-web`, then http://localhost:5173/admin/ |
| Kafka clients | `localhost:9092`, or `make systems-consume-alerts` | `make k8s-systems-consume-alerts` (inside the cluster) |
| Stop          | `make compose-down`                   | `make k8s-down`                                       |
| Metrics       | add `METRICS=1` (see [Metrics](#metrics)) | add `METRICS=1`                                       |

Studio login: `admin@kawa` / `admin`. For another password, set `KAWA_ADMIN_PASSWORD`, e.g.
`KAWA_ADMIN_PASSWORD=s3cret make compose-up`. The gateway creates the admin user with it on its
first start only, so on an existing stack run `make compose-down` first.

## Prerequisites

- Docker with Compose v2, plus `make`, `curl` and `jq`.
- For minikube: `minikube`, `kubectl`, `helm` and `envsubst` (`brew install gettext`). 

## Resources
### Topics

**Physical topics.** An init job creates them on the broker:

- `telemetry.raw`: JSON readings, one per second, for two crafts (`artemis-3`, `gateway`) and four
  subsystems (power, thermal, life-support, propulsion). Most readings are `nominal`, the rest
  `caution`, `warning` or `critical`.
- `navigation.raw`: Avro state vectors ([`schemas/state-vector.avsc`](schemas/state-vector.avsc)).
- `commands.uplink`: commands to the crew.

**Virtual topics.** Each is a server-side CEL filter plus transformations, applied when a consumer fetches. The
physical topic keeps the original records:

- `telemetry.alerts` over `telemetry.raw` keeps `value.severity in ["warning", "critical"]`. A `cel` step
  turns each reading into a one-line alert, and a `setHeader` step adds `content-type: application/json`:
  ```json
  {"craft":"gateway","severity":"warning","alert":"thermal: cabin_temp 26.5 C","met":86403}
  ```
- `navigation.artemis` over `navigation.raw` keeps `value.craft == "artemis-3"`. The gateway decodes the
  Avro values with the schema registry, drops `craft` (`dropFields`), renames `groundStation` to `station`
  (`renameField`) and serves the result as JSON (`convert`), so the navigator needs no schema registry:
  ```json
  {"met":87600,"altitudeKm":150000.0,"velocityKms":2.8,"station":"madrid"}
  ```

Read by their own name, the physical topics are served as stored.
 
### Clients

**SASL clients.** The password is `<name>-secret`, and each client's consumer groups are
`<name>.*`.

| Client       | Who                     | May                                                              |
|--------------|-------------------------|------------------------------------------------------------------|
| `spacecraft` | the flight computer     | write `telemetry.raw` and `navigation.raw`; receive `commands.uplink` |
| `director`   | the flight director     | read everything, uplink to `commands.*`, create topics           |
| `systems`    | the systems engineer    | read `telemetry.alerts` only                                     |
| `navigator`  | the navigation officer  | read `navigation.artemis` only                                   |

**Gateway init.** On Compose, [`scripts/gateway-init.sh`](scripts/gateway-init.sh) loads all of this through the
admin API. It logs in headlessly with [`scripts/token.sh`](scripts/token.sh), which performs the OAuth
authorization-code + PKCE flow without a browser. On minikube, the **kawa operator** does it instead, from the
custom resources in [`k8s/mission-control.yaml`](k8s/mission-control.yaml).

## The client commands

The Kafka client targets run Kafka's own CLI in a container, as one of the SASL clients. A target
named after a client always runs as that client, on the topic its name says:

| Target | Who does what | Parameters (default) |
|---|---|---|
| `make spacecraft-produce-navigation` | `spacecraft` produces Avro state vectors to `navigation.raw` | |
| `make spacecraft-produce-telemetry-burst` | `spacecraft` produces lots of telemetry to `telemetry.raw`, on top of its steady one reading per second | `DURATION` (`60` seconds) |
| `make navigator-consume-artemis-navigation` | `navigator` consumes `navigation.artemis` (served as JSON) | `GROUP` (`navigator.trajectory`), `MAX`, `MAX_WAIT`, `PROTOCOL` (`classic`) |
| `make systems-consume-alerts` | `systems` consumes `telemetry.alerts` | `GROUP` (`systems.console`), `MAX`, `MAX_WAIT`, `PROTOCOL` (`classic`) |
| `make director-produce-command` | `director` produces a command to `commands.uplink` | |
| `make spacecraft-consume-commands` | follow what `spacecraft` consumes from `commands.uplink` | |
| `make director-create-topic` | `director` creates a topic, so governance applies | `NAME`, `PARTITIONS` (`3`), `CONFIGS` (`key=value,...`) |
| `make topics` | list the topics the gateway advertises to a client | `CLIENT` (`director`) |
| `make groups` | list the consumer groups on the broker, with their type and protocol; with `GROUP`, the members and partitions of one group | `GROUP` (all groups) |
| `make client-consume-topic` | any client consumes any topic through the gateway | `CLIENT` and `TOPIC` (required), `GROUP` (`<client>.console`), `MAX`, `MAX_WAIT`, `PROTOCOL` (`classic`) |
| `make client-produce-command` | any client produces a command to any topic through the gateway | `CLIENT` and `TOPIC` (required) |
| `make kafka-consume-without-gateway` | consume from the broker directly, with no gateway, filters or RBAC | `TOPIC` (`telemetry.raw`), `MAX` |
| `make gateway-change-alerts` / `make gateway-restore-alerts` | change the `telemetry.alerts` transformations live (more headers, a renamed and a defaulted field) / restore them | |

`MAX` has no limit by default; with `MAX`, a consume also stops after `MAX_WAIT` seconds (`30`).
`PROTOCOL` picks the consumer group protocol: `classic` (the default) or `consumer` (KIP-848).
`PROTOCOL=consumer` needs a gateway with [kawa-gateway#222](https://github.com/kawa-platform/kawa-gateway/issues/222)
(planned for 0.3.0); the gateway pinned in `versions.env` does not have it yet.
On Compose these commands use the running gateway and never start or recreate it, so run
`make compose-up` first.

For example, the navigator trying to read the systems engineer's topic gets nothing, because RBAC
hides `telemetry.alerts` from it. After 30 seconds it stops with *"navigator cannot see
telemetry.alerts"*:

```bash
make client-consume-topic CLIENT=navigator TOPIC=telemetry.alerts MAX=1
```

On minikube the same targets have a `k8s-` prefix and take the same parameters. `make topics` has no
minikube version.

### Try the consumer group protocol

With a gateway that has [kawa-gateway#222](https://github.com/kawa-platform/kawa-gateway/issues/222), run a consumer
on the new protocol, check its group, then add a second member to see the partitions rebalance. Stop each consumer
with Ctrl-C.

1. In one terminal, start `systems` on the new protocol:

   ```bash
   make systems-consume-alerts PROTOCOL=consumer
   ```

2. In another terminal, check the group. `make groups` lists it with its type: `Consumer` for the new protocol,
   `Classic` for the old one. `make groups GROUP=systems.console` shows its members and their partitions of the
   physical topic `telemetry.raw`, as the broker sees them:

   ```bash
   make groups
   make groups GROUP=systems.console
   ```

3. In a third terminal, start a second `systems` consumer with the same command. Run `make groups GROUP=systems.console`
   again: the partitions are split between the two members. The second consumer may print nothing, because the
   spacecraft's records often sit in one partition.

## Walkthrough (Compose)

```bash
make compose-up
```

1. **Studio.** Open http://localhost:5173/admin/ and sign in. Under topics, RBAC and clients you'll
   find what gateway-init created.
2. **The alerts console.** The systems engineer consumes `telemetry.alerts` and sees only the
   warnings and criticals, not the nominal readings, each as a one-line alert:
   ```bash
   make systems-consume-alerts
   ```
   To check that nominal and caution readings are produced too, read the physical topic
   `telemetry.raw` from the broker itself, bypassing the gateway:
   ```bash
   make kafka-consume-without-gateway TOPIC=telemetry.raw
   ```
3. **Change a view live.** Keep the systems engineer's consumer from step 2 running. In another
   terminal, change the `telemetry.alerts` transformations: `met` is renamed to `missionElapsedSec`
   (`renameField`), the alert gets `"acknowledged": false` (`defaultField`), and two headers are added
   (`setHeader`):
   ```bash
   make gateway-change-alerts
   ```
   The running consumer gets the new shape from its next fetch, with no restart and nothing rewritten in
   `telemetry.raw`:
   ```
   content-type:application/json,x-console:systems,x-alert-version:2	{"craft":"gateway","severity":"warning","alert":"thermal: cabin_temp 26.5 C","missionElapsedSec":86403,"acknowledged":false}
   ```
   Studio shows the new steps under topics. To restore the original transformations:
   ```bash
   make gateway-restore-alerts
   ```
4. **Commands and RBAC.** Only the flight director talks to the spacecraft. The director uplinks a
   burn command to `commands.uplink`:
   ```bash
   make director-produce-command
   ```
   The spacecraft consumes `commands.uplink` and prints each command it receives:
   ```bash
   make spacecraft-consume-commands
   ```
   When the systems engineer tries the same, the gateway hides `commands.uplink` from it, and the
   produce times out with *"not present in metadata"*:
   ```bash
   make client-produce-command CLIENT=systems TOPIC=commands.uplink
   ```
   A consumer group outside the client's own `systems.*` is refused with
   `GroupAuthorizationException`:
   ```bash
   make client-consume-topic CLIENT=systems TOPIC=telemetry.alerts GROUP=other
   ```
5. **Avro to JSON.** The spacecraft produces eight Avro state vectors to `navigation.raw`:
   ```bash
   make spacecraft-produce-navigation
   ```
   Then the navigator consumes `navigation.artemis` with the plain console consumer and gets only the
   four for artemis-3, as JSON without `craft`:
   ```bash
   make navigator-consume-artemis-navigation MAX=4
   ```
6. **Governance.** `make compose-up` loads these rules right after gateway-init:
    - topic names are `<domain>.<name>`, with domain one of telemetry, navigation, commands, comms
      or payload;
    - partition counts must be 1, 3, 6 or 12;
    - command topics keep at least 7 days of data for the post-flight review;
    - consumer groups are `<client>.<purpose>`.

   After editing [`scripts/governance.sh`](scripts/governance.sh), reload them with:
   ```bash
   make gateway-reload-governance
   ```
   Try them, creating topics as the director. `comms.loop-a` is created:
   ```bash
   make director-create-topic NAME=comms.loop-a
   ```
   These three are rejected with `PolicyViolationException`, one per rule:
   ```bash
   make director-create-topic NAME=Houston
   ```
   ```bash
   make director-create-topic NAME=payload.big PARTITIONS=5
   ```
   ```bash
   make director-create-topic NAME=commands.abort CONFIGS=retention.ms=60000
   ```
   A consumer group named against the rule gets `InvalidGroupIdException`:
   ```bash
   make client-consume-topic CLIENT=systems TOPIC=telemetry.alerts GROUP=systems.Bad_Name
   ```
   The rules also show up in Studio under governance.
7. **The admin API directly:**
   ```bash
   export KAWA_TOKEN=$(make -s admin-token)
   ```
   ```bash
   curl -s -H "Authorization: Bearer $KAWA_TOKEN" localhost:8080/topics | jq
   ```

Kafka clients on your machine can connect to `localhost:9092` with one of the configs in
[`clients/`](clients). The broker itself is on `localhost:19092` and the schema registry on
`localhost:8081`, for inspection.

## Walkthrough (minikube)

```bash
make k8s-up
```

`make k8s-up` does the following:

1. Starts minikube if needed, in a profile of its own (`kawa-demo`; set `MINIKUBE_PROFILE` to
   change it). It uses the kubectl context of the same name, so your other clusters stay untouched.
   Resources: `MINIKUBE_CPUS` (default 4) and `MINIKUBE_MEMORY` (default 4g).
2. Installs Kafka and the schema registry ([`k8s/`](k8s)) in the namespace `kawa-demo`.
3. Installs the kawa chart (gateway and studio) with [`k8s/values-minikube.yaml`](k8s/values-minikube.yaml)
   and the kawa-operator chart with [`k8s/operator-values-minikube.yaml`](k8s/operator-values-minikube.yaml),
   both with the versions from `versions.env`.
4. Applies mission control as operator resources ([`k8s/mission-control.yaml`](k8s/mission-control.yaml)):
   the virtual topics, SASL clients, RBAC roles and groups. The operator writes them to the gateway, and
   `make k8s-up` waits until each one is Ready.
5. Runs the governance job (governance rules have no operator resource), then starts the spacecraft and the
   tool pods.

Re-run it to roll out new versions.

To open Studio, start the port-forwards and keep them running in their own terminal:

```bash
make k8s-forward-web
```

Studio is then at http://localhost:5173/admin/. The admin API is forwarded to `localhost:8080`,
because the studio rc image calls it there from the browser.

The walkthrough steps match the Compose ones, with a `k8s-` prefix and the same parameters:

```bash
make k8s-systems-consume-alerts
```

```bash
make k8s-kafka-consume-without-gateway TOPIC=telemetry.raw
```

```bash
make k8s-director-produce-command
```

```bash
make k8s-spacecraft-consume-commands
```

```bash
make k8s-client-produce-command CLIENT=systems TOPIC=commands.uplink
```

```bash
make k8s-gateway-change-alerts
```

```bash
make k8s-gateway-restore-alerts
```

```bash
make k8s-spacecraft-produce-navigation
```

```bash
make k8s-navigator-consume-artemis-navigation MAX=4
```

```bash
make k8s-gateway-reload-governance
```

```bash
make k8s-director-create-topic NAME=Houston
```

### Mission control as Kubernetes resources

On minikube, mission control lives in the cluster as `VirtualTopic`, `Client`, `Role` and `Group` resources,
and the kawa operator keeps the gateway in sync with them. To see them and whether the gateway has them:

```bash
make k8s-resources
```

To change mission control, edit [`k8s/mission-control.yaml`](k8s/mission-control.yaml) and apply it again:

```bash
kubectl --context kawa-demo -n kawa-demo apply -f k8s/mission-control.yaml
```

`make k8s-gateway-change-alerts` is the minikube version of walkthrough step 3: it patches the `telemetry.alerts` resource
with [`k8s/alerts-v2.yaml`](k8s/alerts-v2.yaml), and the operator writes the change to the gateway.
`make k8s-gateway-restore-alerts` re-applies `k8s/mission-control.yaml`.

Studio shows the same topics, clients and RBAC. The operator owns them, so change them in the resources, not in
Studio: the operator reverts changes made elsewhere.

To see each pod and the image it runs:

```bash
make k8s-ps
```

`make k8s-down` removes the release and the namespace. To delete the cluster too, run:

```bash
minikube delete -p kawa-demo
```

## Data flows at scale

A second, much larger story for the gateway's data flows graph: an online shop with eleven teams, each a SASL
client of its own, whose applications produce and consume through the gateway. It has hot and trickle topics with
bursts, an `audit.events` hub, transactional pipelines and enrichers, Kafka Streams and Kafka Connect shaped
applications, virtual topics, topics nobody reads or writes, and an unidentified `rdkafka` client. The company is
described in [`flows/scenario.yaml`](flows/scenario.yaml); [`flows/simulator`](flows/simulator) runs it.

Start the demo, then add the scenario:

```bash
make compose-up
make flows-up
```

`make flows-up` starts only the scenario's two services and never starts or recreates the rest of the demo. It stops
with a hint if the gateway is not running and healthy, or has no listener on 9093 (one started from another checkout). `flows-init` creates the scenario's topics, clients, roles, groups and virtual
topics and switches the module on; `flows-simulator` then runs the applications. It also adds the governance
exemption `flows-scenario`, so mission control's naming rules do not apply to the scenario's teams and topics.

| Parameter  | Values                                                                                                  |
|------------|---------------------------------------------------------------------------------------------------------|
| `SCALE`    | `small` (30 topics, the core applications), `large` (default, about 100), `huge` (about 500: the shop once per region) |
| `REPLICAS` | simulator containers that split the application instances, so applications run on several hosts (default `1`) |

`make flows-logs` follows the simulator, `make flows-chaos` keeps stopping and restarting a replica, and
`make flows-down` stops and removes the scenario's two services, leaving the rest of the demo running. Its topics and grants stay until `make compose-down`, which you also need
before switching to a smaller `SCALE`.

## Metrics

The gateway serves Prometheus metrics on a port of its own, 9404 (`metrics.port` in the gateway config), so
`curl localhost:9404/metrics` works on Compose. To see them in Prometheus and Grafana, start the demo with the
flag `METRICS=1`. `METRICS=0`, the default, leaves them out, and re-running `compose-up` or `k8s-up` without
`METRICS=1` removes a stack that an earlier run started.

```bash
make compose-up METRICS=1       # minikube: make k8s-up METRICS=1, then make k8s-forward-web
```

|            | URL                   | Login                                                                 |
|------------|-----------------------|-----------------------------------------------------------------------|
| Grafana    | http://localhost:3000 | none to view; to edit, `admin` / `admin` (`GRAFANA_ADMIN_PASSWORD` sets it) |
| Prometheus | http://localhost:9090 |                                                                       |

Grafana opens on the **kawa gateway** dashboard, which Prometheus feeds every 5 seconds:

- **Requests per second** by Kafka api and result (`routed`, `forwarded`, `short-circuited`, `answered-locally`, `rejected-unauthenticated`).
- **Error responses per second** by api. It stays at 0 until a request fails, e.g. a client with a wrong password.
- **p99 latency added by kawa per api**: the total without the network and Kafka, so a slow broker does not raise it.
- **p99 total latency per api**, including the time Kafka takes. Fetch sits around 0.5 s when a consumer waits for new records.
- **Active connections** from clients and to brokers.
- **Bytes per second** in and out.
- **JVM heap** used against its maximum.

The spacecraft streams telemetry from the start, so the panels fill by themselves. Generate more traffic with
the [client commands](#the-client-commands), e.g. `make systems-consume-alerts`, `make director-produce-command`
or `make spacecraft-produce-navigation`. For a clear peak in the dashboard, run
`make spacecraft-produce-telemetry-burst` (`DURATION` seconds, 60 by default). The Prometheus and Grafana config
is in [`metrics/`](metrics), shared by both setups. `make compose-down` and `make k8s-down` remove the metrics stack too.

`metrics.port` is always in the gateway config, so the demo needs a gateway that knows it, even with metrics off.
The pinned version does not: until a release does, run with `GATEWAY_VERSION=local` (set `GATEWAY_SRC` if your
checkout is not `../kawa-gateway`). On minikube, Prometheus also needs the Service's `metrics` port: that chart
change is merged to kawa-charts `main` but not released, so use `KAWA_CHART=../kawa-charts/charts/kawa`, e.g.
`make k8s-up METRICS=1 GATEWAY_VERSION=local KAWA_CHART=../kawa-charts/charts/kawa`. The "added by kawa" panel
stays empty on a gateway without `kawa_request_gateway_duration_seconds`.

## Layout

| Path                        | What                                                                                                                                  |
|-----------------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| `metrics/`                  | Prometheus config and the Grafana datasource, dashboard provisioning and the kawa gateway dashboard, for both setups (`METRICS=1`)    |
| `versions.env`              | Image and version of every component                                                                                                  |
| `Makefile`                  | Every entry point (`make help`)                                                                                                       |
| `config/gateway.yaml`       | Startup config of the Compose gateway (minikube: the chart renders it)                                                                |
| `compose/`                  | `docker-compose.yml`                                                                                                                  |
| `k8s/`                      | Kafka, schema registry and demo workloads; mission control as operator resources; the governance job; chart values; up/down/forward scripts |
| `scripts/`                  | `token.sh` (headless admin login), `gateway-init.sh`, `alerts-v2.sh`, `governance.sh`, the telemetry and state vector producers, and the Kafka client scripts |
| `flows/`                    | The data flows scenario and the simulator that runs it                                                                                |
| `clients/`                  | SASL client configs for spacecraft, director, systems and navigator                                                                            |
| `schemas/state-vector.avsc` | Avro schema of the state vectors                                                                                                      |

## Versions

Every component is pinned in [`versions.env`](versions.env):

```
GATEWAY_IMAGE=ghcr.io/kawa-platform/kawa-gateway
GATEWAY_VERSION=0.2.0-rc.2
STUDIO_IMAGE=ghcr.io/kawa-platform/kawa-studio
STUDIO_VERSION=0.2.0-rc.1
OPERATOR_IMAGE=ghcr.io/kawa-platform/kawa-operator
OPERATOR_VERSION=0.2.0-rc.1
OPERATOR_CHART=oci://ghcr.io/kawa-platform/charts/kawa-operator
KAFKA_VERSION=4.3.1
SCHEMA_REGISTRY_VERSION=8.0.0
KAWA_CHART=oci://ghcr.io/kawa-platform/charts/kawa
KAWA_CHART_VERSION=0.2.0-rc.1
```

The operator runs on minikube only.

To pin a version for good, edit the file. To override one for a single run, set it on the command
line or in the shell; those values win over the file:

```bash
make compose-up GATEWAY_VERSION=0.1.0-rc.3
```

```bash
STUDIO_VERSION=edge make k8s-up
```

Image tags have no leading `v`: git tag `v0.1.0-rc.2` is image `0.1.0-rc.2`. `make versions` shows
the effective versions and checks that every tag exists, for amd64 and arm64.

To run unreleased code, set a component's version to `local`. `make compose-up` and `make k8s-up`
then build that component's image from its source checkout first, as `<image>:local`. The checkouts
are `GATEWAY_SRC` and `STUDIO_SRC` in `versions.env`, relative to this directory; they default to
`../kawa-gateway` and `../kawa-studio`. You can mix local and released components, for example a
local gateway with the released studio:

```bash
make compose-up GATEWAY_VERSION=local
```

To build without starting anything, use `make build-gateway`, `make build-studio` or
`make build-local` (both).

