# C4.1 Flyway V34 decision and database isolation

Scope: MQTT branch after `c8fb589`. No database reset, table drop, history edit, baseline or repair is used.
No live Backend staging, container, broker, ROS or hardware was started. The already-running PostgreSQL
server was used for read-only audit and an explicitly separate new MQTT database.

## Root cause from Git, not staging transport scripts

| Migration | Introduction / dependency |
| --- | --- |
| `V34__single_system_admin.sql` | `9442893`, 2026-10-21; creates the partial unique ADMIN index on Account |
| formerly `V34__seed_core_workflow_flow1.sql` | `e75dbd3`, 2026-10-23; despite its Flow 1 filename, upserts nine library definitions with DRAFT v1 documents; depends only on V30 library tables |
| V35 sample robot | same later change; requires House/Map/Zone tables, no Flow 1 dependency; creates no Account/House |
| V36 Map indexes | indexes existing mapping/robot/event tables; no seed dependency |
| V37 Map cleanup | adds cleanup queue/indexes; no seed dependency |
| V38 MQTT transport | adds transport selection/index/CHECK to the existing V19 gateway command queue |

Merge `4d3d3d9` brought both independent V34 assignments into main. Flyway identifies versioned SQL by
version, not filename description; even targeting an earlier version cannot make duplicate discovery safe.
The seed's side branch did not contain the admin migration, so its application elsewhere cannot be ruled
out merely because the merged branch is invalid. No deployment-wide claim is made from Git alone.

## What was actually verified, read-only

On 2026-10-24 the accessible local PostgreSQL 16.15 server exposed the legacy `hsmibot_staging` DB.
Its public history contained 36 successful migrations, including:

| Version | Applied script | Flyway checksum |
| --- | --- | --- |
| 34 | `V34__single_system_admin.sql` | 2022882591 |
| 35 | `V35__robot_realtime_g1.sql` | 1175168191 |
| 36 | `V36__staging_wait_attempt_authorization.sql` | -774521560 |

All audit queries ran inside `BEGIN READ ONLY` / `ROLLBACK`. The ordered history fingerprint over
`version|script|checksum|success` was
`bb79432efb27101e52321a0b4c0637a0eb02100fc7cfeb7af56c7acae4129e82`.
The final audit checks that same fingerprint. No writes were issued against that database.
No other configured deployment connection was available; there was no repository `.env` or DB connection
environment setting. The seed-as-V34 status of other developers'/remote databases is **unknown**.
WSS/G4 V35/V36 are different migrations from this branch's V35/V36 and cannot be treated as interchangeable.

## Smallest correction and explicit compatibility gate

Keep the applied **V34 admin file unchanged**. Move the conflicting seed to
`V39__seed_core_workflow_flow1.sql`, **byte-for-byte** (SHA-256
`42e31b9a75081038109efc142e0f383918e30ce97248180193788d8a7c573b26`).
V35–V38 are unchanged. V39 runs after V38; none of those migrations requires the seed first.
All nine seeded versions remain DRAFT catalogue entries, not runnable MQTT WAIT workflows.
No applied local migration is renamed, edited, merged or removed. This is a scoped correction based on
the verified admin history, not authorization to rename an applied seed in an unknown environment.

| Target history | Action / decision |
| --- | --- |
| New empty dedicated MQTT DB | Supported using the explicit V18 preparation below, then through V39 |
| V34 admin and matching main V35–V38 | V34 checksum is preserved; normal pending upgrades tested |
| V34 Flow 1 seed | **STOP.** Current branch is deliberately validation-incompatible; no repair or automatic rename. The owner must choose a new isolated DB or approve a separate migration lineage/compatibility plan after backup and exact-history review |
| Local WSS/G4 admin V34 + WSS V35/V36 | **STOP for upgrades.** Preserve and run its archived branch; use the separate MQTT DB. An upgrade would require a separately approved reconciliation of its V35/V36 and schema; not an out-of-order/repair shortcut |
| Unknown or mixed history | Read-only inventory first; no migrate/rename/baseline/repair until owner selects a reviewed path |

C4.1 implements the already-requested separate-DB path; it does not attempt an in-place WSS/G4 upgrade.
Flyway's [versioned migration rules](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/versioned-migrations)
require unique versions and favor forward changes after deployment.

## Separate MQTT integration database and the V18 prerequisite

Created `hsmibot_mqtt_integration_c41`, owned by a new non-superuser role, in the existing local server
at `127.0.0.1:55432`. No other database was cloned, reset, repaired or migrated. Private connection settings
were generated outside Git at `/private/tmp/hsmibot-mqtt-c41/db.env` (directory 0700, file 0600).
No Account, House, Robot or runtime execution rows were provisioned; this is schema preparation only.
The public schema is prepared through V39 and passes Flyway history/checksum validation; no live Backend/Hibernate startup was performed. Unique auxiliary migration-test schemas remain
in this new database; tests deliberately do not drop schemas/tables to clean them up.

**The unassisted empty-database chain still fails at historical V18.** Its media index requires `alert_id`
before it exists. This is independent of V34. C4.1 does not edit an old migration or claim raw clean migration
success. It uses the repository's existing `PostgresMigrationCompatibility.prepare` procedure explicitly:

1. On a newly created, confirmed-empty MQTT database/schema, run unchanged migrations through V17.
2. Explicitly add `media.alert_id bigint` in that new schema, exactly as the existing test helper does.
3. Run unchanged V18–V38, then the moved V39 seed; validate checksums and current version 39.

That preparation modifies only a business-schema column in the new database, never history rows.
Do not apply this helper to WSS/G4 or an existing application database. A general unassisted bootstrap fix
for V18 would require a separately reviewed strategy for already-applied histories; it remains a blocker
for `flyway:migrate` directly from an entirely empty database without preparation.

Reproduce the migration regression against another **new** DB owned by a non-superuser, using external
`MQTT_MIGRATION_TEST_URL`, `MQTT_MIGRATION_TEST_USERNAME`, `MQTT_MIGRATION_TEST_PASSWORD`, then:

```sh
mvn -q -Dtest=PostgresMqttMigrationTest test
```

The target database name must match `hsmibot_mqtt_integration_[a-zA-Z0-9_]+`. The public preparation test
requires an empty public schema and stops on rerun instead of resetting it. Create a new disposable DB for
a fresh preparation run; use Flyway validate/read-only inspection on the prepared DB. Do not set
`PG_AUTH_TEST_URL` to WSS/G4 or this DB just to enable all historical suites: those suites have their own
cleanup behavior and are not C4.1's no-drop regression.

## Tests and practical limits

- Offline discovery asserts versions 1–39 are unique and ordered, confirms the historical collision fails
  even with target 17, and pins SHA-256 bytes for V34 admin, V35–V38 and the moved seed.
- PostgreSQL tests actually exercise the V18 raw failure, explicit prepared public chain through V39,
  admin-V34 forward compatibility, and a simulated already-applied seed-V34 history rejected without repair.
- The simulation does not imply such a seed deployment was found. Local history evidence is reported above;
  every unknown environment must pass the compatibility gate before migration.
- PostgreSQL migration tests do not start a Backend or certify MQTT/ROS/hardware integration.

C4.1 verification on 2026-10-24:

| Run | Passed | Failed / errors | Skipped |
| --- | --- | --- | --- |
| `mvn -q clean verify` (offline/default environment) | 213 | 0 / 0 | 154 |
| Dedicated `PostgresMqttMigrationTest` on PostgreSQL 16.15 | 4 | 0 / 0 | 0 |

The offline run's skips include the four dedicated tests already executed separately plus 150 existing
PostgreSQL opt-in tests that were **not** run. The actual PostgreSQL XML report is retained outside the
cleaned build directory at `/private/tmp/hsmibot-mqtt-c41/postgres-migration-results.xml`.
The four-test run includes expected-failure assertions for raw V18 and incompatible seed-V34 history;
those assertions passing does not mean those migration paths are deployable. Final WSS/G4 history
fingerprint matched the initial audit exactly.
