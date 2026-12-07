# Mission startup performance: source changes and measurement boundaries

This change uses the 2026-12-06 GitHub snapshot as its code baseline. It changes no
database schema, MQTT message, Robot execution rule, or Mission admission decision.

## Measured offline baseline

`MissionRoutePlanIntegrationTest.routePlannerSqlCountForTenRepeatedNavigationSteps`
plans ten MOVE_TO_POINT steps alternating between two existing Endpoints on one Map.
With Hibernate prepared-statement statistics on H2, the pre-change planner executed
11 SQL statements (one Zone read and ten Endpoint reads). After the per-plan load, it
executes 2 (one Zone read and one Endpoint read). This is a query-count result, not a
production latency result. Existing route tests cover patrol waypoint order, Zone
policies, warnings, preview, frozen plans and command output.

The planner now loads the Map's Zones and, for a plan with navigable actions, its
Endpoints once. A context local to that invocation indexes Endpoint keys, Zone keys
and ACTIVE patrol Endpoints by Zone in `zone_sequence_no` order. It is discarded
after the plan; no cross-request cache can serve stale Map data. Actual command
preparation still rechecks target validity before dispatch.

## Backend timing logs

All durations are milliseconds. Intervals inside one process use the monotonic
clock. `missionId` joins start and outbox records; `commandId` joins outbox and
inbound records.

| Event | Boundary |
| --- | --- |
| `mission_start_timing` | API or queue start, individual House/Robot/Mission lock calls, validation, route planning, execution preparation and successful transaction commit. Rejected starts log the exception class and elapsed time. |
| `mission_outbox_timing` | WORKFLOW passed to Paho's asynchronous `publish` call, command age and attempt. This means local enqueue, not broker or Robot receipt. |
| `mission_mqtt_inbound` | Backend transaction processing a COMMAND_ACK or STEP_RESULT has returned. |
| `mission_pool_timing` | Optional 5-second Hikari snapshot and cumulative Micrometer acquire timer. Set `MISSION_LATENCY_POOL_LOG_ENABLED=true` in a controlled deployment to enable it. |
| `mission_outbox_poll_*` and `mission_outbox_prepare` | Optional per-scan start, connection check, pending query and command preparation durations. Set `MQTT_OUTBOX_DIAGNOSTICS_ENABLED=true` only during a short investigation; it logs every poll and is off by default. |

`entryToHouseMs` includes the Mission-to-House lookup and any connection acquisition.
The lock timings include their SQL execution as well as possible row-lock waits; they
do not isolate PostgreSQL lock wait. `routeMs` includes obtaining the Active Map and
start pose. `commandAgeAtPublishMs` starts before transaction commit, so it is an
upper bound on commit-to-outbox delay. Joining `committedAtEpochMs` and
`publishedAtEpochMs` gives an approximate same-host interval for first attempts.
Retries have a deliberately larger command age. The logs do not include payloads.

Run `python3 scripts/mission_latency_report.py /path/to/backend.log` to calculate
nearest-rank P50/P95/max from committed starts and first-attempt local publishes.
The report does not call any API, MQTT broker or database. Its publish metric ends
at the local asynchronous client enqueue, not Robot receipt.

The MQTT Outbox keeps its database-backed polling and retry behavior. Its poll now
uses a dedicated single-thread scheduler so unrelated scheduled jobs cannot delay
the next scan. There is no second publisher, immediate dispatch path or new claim
protocol, so command deduplication rules remain the same.

## Checks before further configuration changes

The Hikari pool default remains three connections. Use the pool snapshot and the
actual Supabase connection limit to compare pool sizes in an isolated environment;
do not raise the production pool on a source-only hypothesis. Actuator HTTP exposure
remains health only.

Robot telemetry already keeps the latest state in memory, writes the Robot row at
most every 10 seconds by default, and writes a history sample every 60 seconds.
The live warning and safety paths must be assessed separately before changing
those intervals. The FE's real create/start actions are sequential because start
requires the Mission ID returned by create; route preview is a separate API.
The Robot's Nav2 adapter constructs its ActionClient in its constructor, not in
`move_to_point`. No Robot startup change follows from that source check.

Production P50/P95, SQL duration, exact connection acquisition per request,
PostgreSQL lock wait, broker delivery, Robot receive, Nav2 goal acceptance and
first movement still require a reviewed live or staging run with synchronized
clocks. Do not use these offline numbers to claim a sub-10-second start or to
explain Mission #141's terminal timeout.

## VPS source/runtime audit on 2026-12-06

The running Backend image was `hsmibot-be:38947f0fd10b2f23a9cd8e0c56368b3caf7d6ed2`.
It logged the older `MQTT commands mission ... payload ...` message on
`pool-2-thread-1`, so the dedicated scheduler and timing events in this working
tree were not yet deployed. The old log includes command payloads; the new
timing log deliberately does not.

FE HTTP access logs show successful Start responses for Missions 141–147. The
interval from those responses to the first old-format Outbox log ranges from
about 7 to 180 seconds; Missions 141, 145, 146 and 147 exceed two minutes.
This interval starts *after* the HTTP response and ends at Paho's local
asynchronous publish call. It does not identify the beginning of an Outbox scan,
query duration, eligibility decision, broker delivery or Robot receipt. No
hard-coded 180-second Outbox delay was found in source. Scheduler contention,
database wait and command eligibility remain unproven hypotheses.

The production container had both `DB_POOL_MAX_SIZE=5` and
`SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=10`; the latter is the direct Spring
override. Pool waiting still needs measurement. Broker logs show the Backend
client connected during the observed Mission intervals; Robot connection
events are a separate path. The Robot was offline at the end of the audit, so
no Pi/ROS/Nav2 or motor measurements were made.
