# C8 staging fixture and normal JWT — approval required before writes

Target only `jdbc:postgresql://127.0.0.1:55432/hsmibot_mqtt_integration_c41`, public schema,
non-superuser `hsmibot_mqtt_c41`. This tool never starts Spring Boot, MQTT or Robot services and
never migrates a database. Commands below are **prepared, not executed against staging**.

## Current identity blocker and exact normal registration path

The operator confirmed **no existing ACTIVE/verified USER with a known password**. Therefore actual
fixture/JWT preparation is currently **C8_FIXTURE_PREP_BLOCKED**, despite the tested provisioning tool.
The smallest legitimate fix is normal register → received email OTP → verify → login. Current task
forbids Backend startup/staging writes, so none of these requests was executed. Do not create a
verified account by SQL, reset a C7 password or issue a JWT directly.

Approve separately: a normal staging Backend login/registration session using the canonical C41
configuration with MQTT disabled and migrations disabled, plus required SMTP delivery. No reviewed
auth-only startup CLI is supplied by c8.py; `run`/`cancel` are not substitutes. An already running,
owner-authorized normal staging issuer can serve these existing endpoints. If none exists, its
startup authorization is the precise remaining dependency, not an undocumented command to invent.
The existing token helper never starts it automatically.

Normal API writes needing approval: register inserts account as PENDING_VERIFICATION and commits it
before OTP delivery; OTP issuance writes email_verification/auth_rate_limit; verify updates that same
account to ACTIVE with email_verified_at and consumes OTP/rate limits; login creates refresh_token.
SMTP delivery is an external side effect. No migration/fixture/runtime command is part of these calls.
Account data remains in the real user's private files, not this repository.

Once a normal issuer is authorized, set C8_AUTH_BASE to its actual matching HTTPS/loopback origin.
C8_REGISTER_REQUEST, C8_OTP_REQUEST and C8_VERIFY_REQUEST are pre-existing external 0600 JSON files
with the implemented request shapes: register email/password/fullName (phone optional); OTP request
email; verify email/otp (exact six-digit string preserving leading zeros). Never put real values in
argv/chat/logs. Existing native client transport requires mobile header and no Origin/Cookie.

```sh
curl --fail --silent --show-error -H 'Content-Type: application/json' -H 'X-Client-Type: mobile' --data-binary @"$C8_REGISTER_REQUEST" --output /dev/null "$C8_AUTH_BASE/api/auth/register"
# Only after the user receives the genuine email OTP and saves the private verification request:
curl --fail --silent --show-error -H 'Content-Type: application/json' -H 'X-Client-Type: mobile' --data-binary @"$C8_VERIFY_REQUEST" --output /dev/null "$C8_AUTH_BASE/api/auth/email/verify"
```

If registration returns 503 for SMTP, account/OTP may already be committed: do not register again.
Fix delivery under its owner, respect cooldown, request a new OTP using the existing endpoint and
verify the genuinely received code. A generic 202 is not evidence of delivery/verification:

```sh
curl --fail --silent --show-error -H 'Content-Type: application/json' -H 'X-Client-Type: mobile' --data-binary @"$C8_OTP_REQUEST" --output /dev/null "$C8_AUTH_BASE/api/auth/email/otp/request"
```

Then stop the issuer for exclusive read-only plan/fixture apply, follow the seven-row approval below,
and obtain a fresh normal-login JWT near the live attempt (issuer startup again requires authority).
Registration/verification never creates a House/Robot/workflow or JWT automatically.

## Shortest supported identity

Reuse an existing ACTIVE, email-verified **USER** whose real password the operator knows.
The tool checks the production-normalized login DTO, eligibility and BCrypt password before any
fixture insert. It never prints email/password/hash, changes account eligibility/password/role,
creates an account or issues a JWT. ADMIN and C7's passwordless accounts are refused.
If no such USER exists, use existing normal registration + real email OTP verification, then login;
do not stamp a new password account ACTIVE or fabricate verification. That requires separately
authorized Backend/mail operation and is outside this offline task.

V39 seeds nine DRAFT shared-library workflows, not an account or single-step WAIT fixture.
Its WAIT steps belong to larger voice/sentry loops with other actions. Reusing whole seeds would
violate the one-WAIT slice; V35's sample robot also does not prove login/House ownership. Keep both
seeds unchanged. The new isolated definition uses the already-supported CONDITION/WAIT contract.

## Prepare local inputs, no database access

Compile/test on the existing harness classpath (offline Maven; H2/MockMvc only). This creates no live IDs:

```sh
TMPDIR=/private/tmp mvn -o -q -Dspring.config.import= -Djava.io.tmpdir=/private/tmp -Duser.timezone=UTC -Dtest=C8StagingFixtureTest,C8RuntimeTest,C8BackendTest,C8SessionTest,C8BoundedLauncherTest test dependency:build-classpath -DincludeScope=test -Dmdep.outputFile=target/c7-classpath.txt
```

C8_DB_PROPERTIES must refer to the **existing private** canonical DB properties; do not paste its
contents into argv or Git. Run prepare in an interactive terminal; it prompts for the existing
user's email/password, hiding the password. Keep the generated directory outside the empty C8
runtime attempt directory. Do not send these inputs through chat.

```sh
umask 077
C8_FIXTURE_DIR=$(mktemp -d /private/tmp/hsmibot-c8-fixture-XXXXXX)
python3 -B scripts/c8_fixture.py prepare --directory "$C8_FIXTURE_DIR" --db-properties "$C8_DB_PROPERTIES"
```

Generated external 0600 files: login.json (normal login body), provision.json (references plus fresh
UUID **fixture scope**, not command/workflowRun/stepRun IDs). No secrets are printed. Preserve this
same scope if interrupted; do not recreate inputs to resolve an ambiguous commit.

## Review, then explicitly approve the seven inserts

The read-only plan validates canonical DB/owner, all V1–V39 checksums, no live runtime owner, existing
user credentials and any previous matching scope. It takes the same Backend advisory lock. It does
not connect to SSH/MQTT or create rows. This is an authorized read-only staging check, not an offline test:

```sh
python3 -B scripts/c8_fixture.py plan --config "$C8_FIXTURE_DIR/provision.json"
```

Expected plan: authenticated eligible ownerAccountId, scope, inserts=7, accountWrites=0, runtimeWrites=0.
If scope already exists and remains unused/unchanged, inserts=0. Missing USER/password/verification
is a precise NO_GO; the tool cannot repair the account.

**Approval requested before executing the next command:** insert exactly one row in each of house,
house_member (existing USER becomes OWNER of the new House), away_mode (all flags false), robot
(OFFLINE, no map/zone), workflow (DRAFT, new scope), workflow_task (ENABLED, sequence 1), task_step
(ENABLED, sequence 1). These are seven new fixture rows in one transaction plus their generated
identity sequence increments. No existing row, C7 artifact, account, V39 seed, run, StepRun, command,
receipt or migration history is updated/deleted. Transaction failure rolls back rows; sequence values
may still advance, which is normal PostgreSQL behavior.

```sh
python3 -B scripts/c8_fixture.py apply --config "$C8_FIXTURE_DIR/provision.json" --approve-staging-writes
```

This exact command is the only provisioning writer. It requires explicit approval, canonical identity/
history and exclusive advisory lock, validates the resulting scope before commit, then saves external
0600 fixture.json. Exactly one CONDITION/WAIT: integer legacy param_in `{"duration_seconds":1}`,
timeout_seconds=120, retry_count=0, retry_delay_seconds=0; static_config
`{"schemaVersion":1,"durationSeconds":1}`, input_contract/output_mapping `{}`. House and active
OWNER match; production runtime authentication/House authorization stay authoritative.

Repeat apply on the **same unused scope** only validates it, with no additional rows. Any existing
workflow_run for that workflow refuses reuse, even if canceled. Changed/conflicting fixture refuses.
If commit/receipt is uncertain, preserve scope and use plan to reconcile; never blindly create a new
scope. No automated rollback deletes evidence. Before commit the transaction rolls back automatically;
after commit the harmless unused DRAFT/OFFLINE fixture can remain for the authorized attempt.

## Normal login and token file

An actual normal Backend HTTP issuer using the **same C41 database and runtime JWT configuration**
must already be running under separate authorization. This task starts none. If none exists, authorize
a normal MQTT-disabled Backend login session first; do not use C8 run/cancel as an auth-server launcher,
issue a JWT directly or bypass the current guards. C8_AUTH_BASE is its actual HTTPS or loopback origin.
Login normally writes a refresh_token session; approve that normal authentication write separately
from fixture inserts. The helper never starts a service and refuses redirects or non-loopback HTTP.

Set C8_ACCESS_TOKEN_FILE to a fresh external destination matching runtime accessTokenFile. Its parent
must already exist privately. The native-client header `X-Client-Type: mobile`, no Origin/Cookie,
uses the implemented normal login flow; the header grants no authentication/authorization itself.
The helper discards refresh credentials, verifies `/api/accounts/me` equals the fixture owner and
writes only the genuine returned access token to a CREATE_NEW/0600 file. It never displays it.

```sh
python3 -B scripts/c8_fixture.py token --config "$C8_FIXTURE_DIR/provision.json" --base-url "$C8_AUTH_BASE" --output "$C8_ACCESS_TOKEN_FILE"
```

Stop the temporary/normal issuer before C8 takes exclusive Backend ownership. Access JWT default TTL
is 15 minutes; obtain it near execution. An existing account without a password requires its legitimate
normal Google flow, not a manufactured password/JWT; this small helper intentionally supports password
login only. Normal eligibility, rate limits and House checks apply unchanged.

## Ready for C8 preflight, not permission to launch

Copy only ownerAccountId/robotDatabaseId/workflowId from external fixture.json into the private runtime
config's fixture object; set accessTokenFile to the actual saved token. Keep the fresh runtime attempt
empty/0700. Complete remaining runtime inputs/approval as in [preflight](c8-preflight.md).

Full selected verification for this revision: **125 Java + 60 Backend Python + 11 Agent +
107 Gateway PASS**, zero failures/errors/skips. The newly recreated disposable environment used
only the previously approved jsonschema==4.19.2, PyYAML==6.0.2, paho-mqtt==2.1.0 and required
transitives; versions and pip check passed. It was removed after verification. Source exports and
production MQTT/migrations/C7 evidence remain unchanged. The full offline stamp was refreshed and
verified against the actual source/compiled fingerprint, liveApproved=false. It expires after 24h
or source/compiled changes; it is not live authorization. Existing Linux/deployment coverage
limitations remain in c8-upstream-verification.json; no live operation was tested.

After normal account verification, approved fixture inserts, genuine token and remaining private
runtime inputs/owner approval, the next implemented command is:

```sh
python3 -B scripts/c8.py preflight --config "$C8_CONFIG" --live-approved
```

This reads staging/SSH/TLS under separate runtime preflight authorization; it creates no command
IDs, starts no Backend/Robot observation window and dispatches nothing. Do not run `run`/`launch`
until the ordinary pre-dispatch gates pass. Logs: /private/tmp/c8-fixture-full-offline.log,
c8-fixture-pip-check.log and c8-fixture-dependency-versions.json. **C8-LIVE remains NO_GO.**
