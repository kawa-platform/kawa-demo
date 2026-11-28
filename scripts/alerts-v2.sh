#!/usr/bin/env bash
# Changes the telemetry.alerts transformations live, through the admin API: the alert gets an
# `acknowledged` flag, `met` becomes `missionElapsedSec`, and every record carries two more headers.
# A running consumer gets the new shape from its next fetch; nothing is written to telemetry.raw.
#
#   before  content-type:application/json
#           {"craft":"gateway","severity":"warning","alert":"thermal: cabin_temp 26.5 C","met":86403}
#   after   content-type:application/json,x-console:systems,x-alert-version:2
#           {"craft":"gateway","severity":"warning","alert":"thermal: cabin_temp 26.5 C",
#            "missionElapsedSec":86403,"acknowledged":false}
#
# scripts/gateway-init.sh puts the original transformations back. The minikube demo makes the same
# change with k8s/alerts-v2.yaml.
#
#   ADMIN_URL=http://localhost:8080 scripts/alerts-v2.sh
set -euo pipefail
source "$(dirname "$0")/lib.sh"

wait_for_admin
ensure_token

echo "🔧 telemetry.alerts v2"
api PUT '/topics/telemetry.alerts?consistency=applied' <<'JSON'
{"type": "virtual", "topic": "telemetry.raw", "exposePhysicalTopic": true,
 "valueFormat": {"type": "json"},
 "filter": {"type": "cel", "expression": "value.severity in [\"warning\", \"critical\"]"},
 "transformations": [
   {"type": "cel", "expression": "{\"craft\": value.craft, \"severity\": value.severity, \"alert\": value.subsystem + \": \" + value.metric + \" \" + string(value.value) + \" \" + value.unit, \"met\": value.met}"},
   {"type": "renameField", "from": "met", "to": "missionElapsedSec"},
   {"type": "defaultField", "field": "acknowledged", "value": false},
   {"type": "setHeader", "header": "content-type", "value": "application/json"},
   {"type": "setHeader", "header": "x-console", "value": "systems"},
   {"type": "setHeader", "header": "x-alert-version", "value": "2"}]}
JSON
