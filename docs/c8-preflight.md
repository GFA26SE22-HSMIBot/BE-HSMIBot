# C8 single-WAIT preflight — offline preparation, C8-LIVE NO_GO

Backend starting point: `1218e08478869f16724f13cb1a5d57ff260d0272`.
Robot observation source: `3785029b1d63d8b1bbbddebf7e98803b89bdae22`, over the verified
`d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3` Agent/Gateway base. Detailed source mapping,
startup/stop commands and recovery: [handoff](c8-backend-handoff.md).

## Exact offline commands — Mac only

The following installation was explicitly approved for this task only. It uses a disposable venv,
no global/project environment changes, and only the three Robot pins plus required dependencies.
PyYAML 6.0.2 built successfully for the existing Python 3.14.6; no other interpreter was installed.
Keep logs outside Git. This block starts no robot service or Backend listener.

```sh
(
set -eu
C8_DEPS_ROOT=$(mktemp -d /private/tmp/c8-final-deps-XXXXXX)
trap 'case "$C8_DEPS_ROOT" in /private/tmp/c8-final-deps-*) rm -rf -- "$C8_DEPS_ROOT";; esac' EXIT
python3 -B -m venv --without-pip "$C8_DEPS_ROOT/venv"
env -i PATH="$PATH" LANG=en_US.UTF-8 PIP_CONFIG_FILE=/dev/null TMPDIR="$C8_DEPS_ROOT" python3 -B -m pip --python "$C8_DEPS_ROOT/venv/bin/python" install --index-url https://pypi.org/simple --disable-pip-version-check --no-cache-dir --no-compile 'jsonschema==4.19.2' 'PyYAML==6.0.2' 'paho-mqtt==2.1.0'
env -i PATH="$PATH" PIP_CONFIG_FILE=/dev/null python3 -B -m pip --python "$C8_DEPS_ROOT/venv/bin/python" check
"$C8_DEPS_ROOT/venv/bin/python" -B scripts/c8.py offline > /private/tmp/c8-final-preflight-regression.log 2>&1
"$C8_DEPS_ROOT/venv/bin/python" -B scripts/c8_upstream.py --require-gateway > /private/tmp/c8-final-gateway-strict.log 2>&1
)
```

The last command intentionally exits **2**, even after the selected tests pass: full Gateway
regression remains blocked by the exclusions below. `scripts/c8.py check` also exits 2 after verifying
source integrity. The subshell's EXIT trap removes its disposable environment even on failure.
Neither exit 2 grants execution authority. Do not install optional extras, alter
Robot exports or use API stubs to hide exclusions. Required dependency versions and results are
recorded in [the verification summary](c8-upstream-verification.json).

## Pre-command GO requirements

All rows must pass before a real COMMAND; **none is authorized to run on Pi by this offline task**.
Result, ACKED and exit evidence are deliberately absent from this table.

| Requirement | Exact check / stop condition |
| --- | --- |
| Offline regressions | Selected tests pass; close the six Linux/ownership exclusions and obtain/review deployment-test source if claiming the full Gateway suite. Current full-suite status is incomplete. |
| Backend launcher | An owned bounded implementation of `C8ObservationCoordinator.Port` must exist and be verified. Defaults and `scripts/c8.py run` still refuse; there is no working Mac live launch command to substitute. |
| Authorization/custody | Separate live approval; one Backend principal/canonical DB lock, one Gateway and isolated Agent, original full container identities, no C7 Mock or extra DDS participant. |
| Broker/DB/environment | Current owner-verified Broker health, DNS/TLS/ACL and retained-message policy; current canonical DB/history/checksums, synchronized clocks and expiring authority. No auto-migrate, reset, credential transfer or data repair. |
| Robot baseline | Reviewed ARM64 image containing 3785029; benign retained ROS PID1, exact source/XML/helper staging, Humble/CycloneDDS dependencies and loopback domain 78 containment. Resolve historical Exited(255)/Exited(137) observations with owners; do not infer current state. |
| Fresh handoff | Backend commits new workflowRunId/stepRunId/commandId, one isolated scope, exact CONDITION/WAIT integer duration_seconds=1, expiry and one-shot guard. Operator enables only that tuple after all other gates. No CLI publication or fabricated IDs. |
| Startup readiness before delivery | Start only the approved isolated entrypoints under separate authorization; retain Agent observer before delivery; inspect fresh Gateway snapshot with exact IDs, then pinned instance. Require zero diagnostics, authority/clock true, full/minimal false, exact two-node graph and current custody. |
| Cleanup capability | Verify availability/permissions of identity-bound down, observer/foreground statuses, exact-container metadata and post-stop inspector as existing uid 10001 with source/jsonschema. This is capability verification, **not a demand for successful exit or ACKED before execution**. |

Future local Pi checks, after separate approval, from `/home/hsmibot/GFA26SE22-HSMIBot`:

```sh
python3 -B ops/mqtt/c8_preflight.py --status
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B -m robot_mqtt_gateway --config "$HSMIBOT_C8_CONFIG_FILE" --check-config
```

`--status` is metadata-only and always exits 2 / live_ready=false. `--check-config` checks shape only;
it does not establish TLS, graph, authority or dispatch readiness. Neither is a positive live GO.

After authorized isolated startup and original container pinning, these are the existing readiness
interfaces (not executed here; retain the observer job and first PID/start event):

```sh
docker exec -u ubuntu "$C8_ROS_ID" python3 -B /tmp/hsmibot-c8-agent-owner.py observe --timeout 95 > "$C8_EVIDENCE_DIR/agent-observation.jsonl" &
C8_AGENT_OBSERVER_JOB=$!
docker exec -u 10001 "$C8_GATEWAY_ID" python3 -B /tmp/c8-observe.py ready --directory /tmp/c8-observation --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID"
docker exec -u 10001 "$C8_GATEWAY_ID" python3 -B /tmp/c8-observe.py ready --directory /tmp/c8-observation --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID" --instance "$C8_GATEWAY_INSTANCE"
```

`C8_ROS_ID` and `C8_GATEWAY_ID` are original verified full IDs, not names discovered anew during cleanup.
The second ready call uses the instance from the first. Duplicate snapshots do not refresh age.

## Acceptance evidence — collected only during/after the authorized attempt

- Four correlated MQTT v1 messages: Backend COMMAND, Gateway COMMAND_ACK/RECEIVED, actual Agent-derived
  STEP_RESULT/SUCCEEDED and Backend RESULT_ACK/ACCEPTED. Canonical Backend terminal run/task/step and
  immutable receipts must show the same tuple and one command attempt.
- Owned ROS_WAIT_RESULT_ACCEPTED event with private ROS IDs and actual one-second WAIT output; compare
  its mapping and the canonical result hash with the post-stop inspector. No synthetic adapter.
- Close publication first; stop/wait the original Gateway, retain matching Agent pidfd exit and
  foreground launch status 0, verify exact clean Gateway metadata, then inspect ACKED after stop.
  Status exit 2, stop return 0 or MQTT PUBACK alone never proves these outcomes.

Exact future shutdown/inspection commands and metadata template are in the handoff. Inspector command:

```sh
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_observe.py acked --directory "$HSMIBOT_C8_STATE_DIR" --namespace 'hsmibot.tailefcec3.ts.net:8883/hsmibot/v1' --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID"
```

Run only after verified Gateway stop, as already-authorized uid 10001. A nonempty WAL, inaccessible
state, timeout, mismatch, uncertain delivery or missing evidence is NO_GO: preserve state, fence the
unique Backend scope, attempt independent owned cleanup, keep the original failure and reconcile.
Never retry the same command, delete state/locks, change credentials or resume C7 as rollback.
