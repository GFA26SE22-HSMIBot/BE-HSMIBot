Manual configuration sync (2026-10-30): [implementation and later live runbook](docs/manual-configuration-sync.md). SAVE never sends Robot configuration; Sync Now requires an actual Robot ACK.

> Current architecture (2026-10-28): Mission-only execution, MQTT v2, 37 active entity tables; AwayMode and system settings retained. See [mission-only runtime](docs/mission-only-runtime.md). Earlier snapshots below are historical and do not authorize v1 runtime activation.

# HSMIBot Backend

Spring Boot 4.1.1, Java 21, PostgreSQL. Authentication is independent of House membership.
Account has no role. House authorization resolves accountId + houseId through an ACTIVE HouseMember
(OWNER/MEMBER). JWT has no role/permission claims.

## Configuration and startup

Set DB_URL, DB_USERNAME, DB_PASSWORD and JWT_SECRET through environment variables,
or copy [.env.example](.env.example) to .env in the backend working directory.
Spring imports that file as properties; use unquoted values without shell export statements.
For Supabase runtime, `SUPABASE_RUNTIME_DB_URL` should use the Transaction Pooler (port 6543),
while `SUPABASE_DB_URL` remains available for Flyway/migration commands. Optional
`DB_RUNTIME_URL/DB_RUNTIME_USERNAME/DB_RUNTIME_PASSWORD` override runtime settings explicitly;
otherwise runtime Supabase settings are preferred, then the generic DB_* local settings.
The application pool defaults to three connections and disables server-side prepared statements
for Transaction Pooler compatibility. Do not terminate idle sessions belonging to other users.
The .env file is ignored by Git. Environment variables override its values.
Generate a JWT signing secret using `openssl rand -base64 32`; do not commit the result.
JWT_SECRET must decode to at least 32 random bytes. All backend instances must use the same secret.
AUTH_ALLOWED_ORIGINS is a comma-separated list of exact web origins; no wildcard.
AUTH_COOKIE_SECURE defaults to true. Set false only for local HTTP development.
SameSite defaults to Lax; cross-site HTTPS deployments can set None with Secure=true.

Google/email verification configuration is listed in `.env.example`. Set
GOOGLE_ALLOWED_CLIENT_IDS to the exact ID-token audiences used by the Web/Android/iOS clients.
Set EMAIL_OTP_SECRET to a separate base64 random key of at least 32 bytes (not JWT_SECRET).
Set MAIL_USERNAME, MAIL_PASSWORD (Google App Password) and MAIL_FROM for Gmail SMTP.
OTP defaults to 10 minutes and a 60-second resend cooldown. Missing Google/OTP configuration
does not prevent startup, but the corresponding endpoint returns 503; there is no insecure fallback.
Never publish OTPs, ID tokens, SMTP credentials or signing keys in logs or Git.

### Database migration policy (2026-10-18)

Hibernate always uses `ddl-auto=validate`; it does not create/update the application schema.
Flyway defaults to **disabled**, controlled by `FLYWAY_ENABLED=false`. This protects the existing
configured database until its schema and migration history have been reconciled. Starting the
application does not apply migrations unless explicitly enabled.

For a **new empty database**, supply DB_* for that database, JWT_SECRET and enable migrations:

```bash
FLYWAY_ENABLED=true ./mvnw spring-boot:run
```

V1–V16 then run before Hibernate validation. Keep baseline-on-migrate disabled.
Migration V9 is the existing Workflow definition migration; the conflicting Alert/Media migration
has moved to V15. V16 adds the missing `alert.updated_at` audit timestamp without rewriting records.
V1–V14 SQL content, including V9 Workflow, is unchanged by phase 1.
A renamed resource can linger in target/classes: use `./mvnw clean test` after this change.

For an **existing database**, inspect its exact target/schema read-only before migration:

```bash
psql -X -v ON_ERROR_STOP=1 -f scripts/audit-schema.sql
```

Supply connection details securely through your usual PostgreSQL environment, and set the intended
search_path if it is not public. The script reads history, column types/nullability, constraints and
indexes, never business rows. Compare against a disposable database migrated from these sources.
Do not baseline V1, baseline V16, repair checksums or replay V3/V4 solely to bypass an error.
V3 intentionally resets legacy verification/revokes sessions; V8/V9 and V11–V13 reject some populated
legacy tables because their conversion cannot be inferred safely.

The configured database inspected read-only on 2026-10-18 has an **empty** flyway_schema_history,
although current application columns already exist. Its 400 business columns match the migrated
reference's definitions; the reference additionally retains the unmapped legacy account.username.
Named Account CHECK constraints from V4 are absent; other equivalent constraints have not been
fully established. Presence of columns does not certify the complete migration state.
Keep Flyway disabled there. Back up, clone to staging, review data/constraints/triggers/indexes,
implement and test an explicit reconciliation, then approve a baseline/rollout for that exact schema.
No live schema or migration history was modified during phase 1.

The Maven Flyway plugin uses exported DB_URL/DB_USERNAME/DB_PASSWORD and does not import .env.
The historical [V1 baseline preparation script](scripts/prepare-legacy-baseline.sql) applies only to
a reviewed schema matching V1; it is not the procedure for the current configured database.

### Mission API stabilization

`/api/missions/**` now requires Bearer authentication and passes through ACTIVE Account/House
membership checks. OWNER and MEMBER have the existing Mission permissions; X-Account-Id cannot
replace authentication or override JWT identity. Reading Mission details builds the DTO inside the
transaction with open-in-view disabled. Optional date filters work on PostgreSQL without untyped
null parameters. Event keys remain globally unique; replay on the same Mission returns the existing
event, whereas using another Mission's key returns 409 MISSION_EVENT_KEY_CONFLICT without exposing it.
Mission-generated timestamps use UTC; cancel reasons are limited to the history column's 500 characters.

Success responses for detail/create/transitions/events use `{ "data": ... }`. The existing list,
history and event-list responses remain direct Spring Page JSON (`content`, `totalElements`, etc.).
Swagger documents their separate schemas and hides internal identity parameters.
Start/pause/resume/cancel currently update database state only; they do not execute or stop robot actions.
The Workflow Executor and Gateway server remain later phases.

## API contract

All new endpoints follow the contract documentation conventions in [AGENTS.md](AGENTS.md).
Controller annotations define tags, operation IDs, purpose, security, permissions, parameters,
request examples and each supported response status with typed schemas and JSON examples.
DTO fields document validation, required/optional behavior and fictitious examples.
OpenAPI configuration contains shared API metadata/security only; it does not rewrite module
contracts through centralized path switches. New module controllers are automatically scanned
under com.hsmibot. Tags are added when their endpoints exist (House Management, Mapping,
Workflow & Mission, Alert, Media & History); no placeholder endpoints are published.
Documentation mirrors the existing runtime success/error envelopes.

### Swagger UI

Start the backend, then open http://localhost:8080/swagger-ui.html.
OpenAPI JSON: http://localhost:8080/v3/api-docs.
Springdoc 3.1.1 is used for Spring Boot 4 ([official documentation](https://springdoc.org/)).

1. Register with a real inbox you control. Keep X-Client-Type as web.
2. Read the OTP from email and call `/api/auth/email/verify`; then Login.
   Existing unverified accounts use `/api/auth/email/otp/request` first.
3. Copy data.accessToken, click **Authorize**, paste just the token, and confirm.
4. Try the Accounts endpoints or logout-all.
5. Refresh/Logout use the browser's HttpOnly cookie; keep their body as `{}`.
   After refresh, update Authorize with the new data.accessToken.

The Swagger origin must appear in AUTH_ALLOWED_ORIGINS. Local defaults include
http://localhost:3000 and http://localhost:8080. If you use a different host or port,
add its exact origin. For local HTTP, AUTH_COOKIE_SECURE must be false.
Swagger runs in a browser, so use web mode; mobile mode is for native clients/Postman.
Bearer authorization is not persisted after reloading Swagger.

Success JSON: `{"data": ...}`.
Error JSON: `{"code":"INVALID_CREDENTIALS","message":"Email hoặc mật khẩu không đúng.","fieldErrors":{}}`.
Field names/codes are English; user messages are Vietnamese. Timestamps are UTC.
No API returns password hashes, token hashes, role or permission.

| Method | Path | Authentication | Result |
| --- | --- | --- | --- |
| POST | /api/auth/register | Public + client rules below | 201: Account profile; no tokens |
| POST | /api/auth/email/otp/request | Public + client rules below | 202: generic request acknowledgement |
| POST | /api/auth/email/verify | Public + client rules below | 200: verified; no tokens, return to login |
| POST | /api/auth/google | Google ID token + client rules below | 200: verified Google Account/session, no HSMIBot OTP; 409: link required |
| POST | /api/accounts/me/identities/google | Bearer + current password + Google ID token + client rules | 200: Google identity linked |
| POST | /api/auth/login | Public + client rules below | 200: access JWT and refresh session |
| POST | /api/auth/refresh | Refresh token + client rules below | 200: rotated refresh and new access JWT |
| POST | /api/auth/logout | Refresh token + client rules below | 200: revoke current session family |
| POST | /api/auth/logout-all | Bearer access JWT | 200: revoke all account refresh sessions |
| GET | /api/accounts/me | Bearer access JWT | 200: Account profile |
| PUT | /api/accounts/me | Bearer access JWT | 200: updated profile |
| PUT | /api/accounts/me/password | Bearer access JWT | 200: password changed; all refresh sessions revoked |

Register body:

```json
{"email":"user@example.com","password":"password123","fullName":"Nguyễn An","phone":"0901234567"}
```

Email is trimmed/lowercased and unique. Registration creates an unverified Account and sends OTP;
it never creates a House or issues login tokens. Username is not supported.
Password requires at least eight Unicode code points, at most 72 UTF-8
bytes, and is hashed using BCrypt cost 12. Password whitespace is not trimmed.
fullName is required (max 255 characters); phone is optional (max 30).

Login body: `{"email":"user@example.com","password":"password123"}`.
Login response data:

```json
{
  "accessToken": "<JWT>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "refreshToken": null,
  "account": {
    "accountId": 1,
    "email": "user@example.com",
    "fullName": "Nguyễn An",
    "phone": "0901234567",
    "avatarUrl": null,
    "status": "ACTIVE",
    "emailVerified": true,
    "emailVerifiedAt": "2026-10-10T04:00:00Z",
    "hasPassword": true,
    "createdAt": "<UTC timestamp>",
    "updatedAt": "<UTC timestamp>"
  }
}
```

Profile update is a PUT replacement of editable fields:
`{"fullName":"Tên mới","phone":null,"avatarUrl":"https://example.com/avatar.png"}`.
fullName is required. Omitted/null phone and avatarUrl clear those fields.
avatarUrl is optional, max 255 characters, and must use HTTP/HTTPS when nonempty.
Email, status and roles cannot be changed through this DTO.

Change password body:
`{"currentPassword":"password123","newPassword":"newpassword123"}`.
Requires the current password; revokes every refresh session and clears the web refresh cookie.
Forgot password, email changes and avatar upload are deferred.
Google-only accounts have no password. Password login returns INVALID_CREDENTIALS;
change-password returns PASSWORD_NOT_SET. Setting a first password is deferred.

Common failures: 400 validation/malformed request/current password incorrect;
401 invalid credentials/JWT/refresh token/reused refresh token;
403 unverified/suspended account or rejected client origin; 409 duplicate email/data conflict;
429 rate limit; 503 email/Google service unavailable.
X-Client-Type is optional (defaults to web) and accepts only web/mobile.
An invalid value returns 400 with INVALID_CLIENT_TYPE. It does not grant permissions.

## Web and native mobile

**Web:** omit X-Client-Type or set it to web. Browser POST requests to register/login/refresh/logout,
Google login, email OTP/verification and Google linking
must have an Origin in AUTH_ALLOWED_ORIGINS. Refresh tokens are issued only in the
hsmibot_refresh HttpOnly cookie (path /api/auth, SameSite=Lax by default, Secure by default).
Use `credentials: 'include'` for login/refresh/logout. Refresh/logout accept an empty body or `{}`;
they reject a refreshToken supplied in JSON. Access JWT is sent explicitly in the Authorization header.
Keep access JWT in memory. Serialize refresh requests in the client to avoid reuse detection.
Browser-generated Origin plus an exact allowlist protects the cookie-authenticated endpoints against
CSRF; ordinary profile/logout-all endpoints require an explicit Bearer header.

**Native mobile:** send `X-Client-Type: mobile` and no Origin or Cookie headers.
Login/refresh return refreshToken in JSON, never in Set-Cookie. Store it in OS secure storage.
Refresh/logout body: `{"refreshToken":"<opaque-token>"}`.
Tokens are bound to their WEB/MOBILE transport; a WEB token cannot be refreshed through MOBILE.
For Postman/curl choose this native mode, or supply the trusted Origin and cookie jar for web mode.

## Session lifecycle

Access JWT expires after 15 minutes. Refresh token is 32 random bytes; only its SHA-256 hash is stored.
Each login creates an independent family_id (device session). Rotation preserves that family's absolute
seven-day expiry; it does not extend the session indefinitely. Consumed/revoked token hashes remain
so reuse can revoke all refresh tokens in the same family, without affecting other device families.
Logout with a known token is idempotent and revokes its entire family.
Do not delete revoked token history before its family expires.
The frontend must coordinate refresh between tabs/requests; two concurrent refreshes of one token
cause one success and one reuse rejection, after which the whole family is revoked.

Logout/logout-all/password changes do not blacklist existing access JWTs:
they remain usable until expiry, at most 15 minutes. Account lifecycle status is checked
against the account for profile/session operations.
Email verification is also checked centrally for authenticated APIs, so a legacy JWT cannot
bypass the verification requirement. Refresh checks it too. Public logout still accepts a known
refresh token for cleanup. Account remains role-free.

## Email OTP and Google authentication

OTP request: `{"email":"user@example.com"}`. Verification:
`{"email":"user@example.com","otp":"012345"}`. OTP is a string, not an integer.
Local-password registration creates PENDING_VERIFICATION and requires OTP. Successful verification
sets ACTIVE and emailVerifiedAt but never sets a refresh cookie or returns JWT: the user returns to login.
New Google accounts become ACTIVE immediately after backend validation of the signed email_verified=true
claim; they receive a session without HSMIBot OTP or SMTP dependency.

The only lifecycle states are ACTIVE, INACTIVE and PENDING_VERIFICATION. Only ACTIVE accounts with
emailVerifiedAt can log in, refresh or access protected APIs. Only PENDING_VERIFICATION accounts
receive/verify OTP. INACTIVE accounts are disabled and cannot be activated by OTP or Google login.
Deactivation preserves emailVerifiedAt; authorized reactivation chooses ACTIVE if verified,
otherwise PENDING_VERIFICATION. There is no account-administration API in this phase.
V4 checks legacy data before conversion: verified ACTIVE stays ACTIVE, unverified ACTIVE becomes
PENDING_VERIFICATION, and SUSPENDED becomes INACTIVE. Unexpected/inconsistent values abort migration.
Back up and review the target database before applying V4. PostgreSQL constraints enforce the three
states and their verification consistency; the Java entity maps a string-valued enum.

Only a keyed HMAC of the OTP is stored. Codes expire, are consumed once, and resend replaces
the old code. Five incorrect attempts lock a code. Limits stored in PostgreSQL survive restarts:
5 send requests/email/hour, 30/IP/hour; 10 verification requests/email/hour, 50/IP/hour.
Cooldown requests return the same generic 202 without sending. All requests consume hourly
budgets, including nonexistent emails, so resend cannot reset the guessing budget.
Registration itself is also limited to 30 requests/IP/hour before creating an Account.
Unknown/ACTIVE/INACTIVE emails receive the same generic acknowledgement without sending OTP.
SMTP runs after the database transaction commits. If registration returns 503 or 429 after
creating an Account, request another OTP later instead of registering again.
Reverse proxies must be configured deliberately: limits use the servlet remote address;
untrusted X-Forwarded-For is not read directly. Without trusted proxy configuration users
behind the same proxy share its IP budget.

Web uses Google Identity Services popup/callback JavaScript; mobile uses its Google SDK.
Send the resulting Google **ID token** as `{"idToken":"<google-id-token>"}` to
`/api/auth/google`. Google validates identity; HSMIBot owns its Account and session lifecycle.
Backend verifies Google RS256 signatures using cached/rotating Google public keys, issuer,
allowed audience, expiry/issued-at and email_verified. Provider identity is keyed by Google sub,
never email. No Google access/refresh tokens or client secret are needed for this ID-token flow.
Frontend/mobile SDK configuration is still required; no backend redirect callback is implemented.
For a popup JS callback, submit JSON using fetch with credentials and the trusted Origin.
This API does not accept a direct Google form POST/redirect; do not bypass its Origin checks.
Google login is limited to 60 requests/IP/hour.

New Google identities create an ACTIVE Account without a password, record emailVerifiedAt,
and immediately return 200 with the existing Web/Mobile token format. No OTP is sent.
Previously linked accounts must still be ACTIVE and verified; Google login never automatically
reactivates INACTIVE or upgrades PENDING_VERIFICATION accounts from the old implementation.
Google login does not overwrite the Account email/profile on subsequent logins.

An existing matching email without a Google identity returns 409 GOOGLE_LINK_REQUIRED.
Verify the old Account, log in with its existing credentials, then call
`/api/accounts/me/identities/google` with Bearer JWT and
`{"idToken":"<google-id-token>","currentPassword":"password123"}`.
The emails must match, the current password must be correct, and the Google sub must not
belong to another Account. One Google identity per Account; repeating the same link is idempotent.
Reauthentication is limited to 5 attempts/Account/15 minutes and 30/IP/hour.
Forgotten passwords are not bypassed by matching a Google email; password recovery is deferred.
Swagger can submit a Google ID token obtained from a configured client, but Authorize only
accepts an HSMIBot JWT and does not open Google login itself.

## Verification

Phase 1 acceptance on 2026-10-18: `./mvnw clean test -q` with PG_AUTH_TEST_* pointing to a
fresh localhost PostgreSQL 18.6 instance: **193 tests, 0 failures, 0 errors, 0 skipped**.
This includes H2/unit tests and all opt-in PostgreSQL suites with Flyway + Hibernate validate.
A separate temporary application on localhost:18089 migrated a new schema and passed actual
HTTP/JWT checks for Mission create/get/lifecycle/history/events/lists, outsider denial,
idempotent replay, invalid transition and public OpenAPI JSON/YAML. It was stopped afterwards.
The configured live database was inspected read-only; these results do not certify a live migration
or any Robot/Gateway execution. Surefire reports are generated under target/surefire-reports.


```bash
./mvnw test
```

Default tests use isolated H2, no external database, and do not run PostgreSQL migrations.
To verify real migrations, Hibernate validate and the same API/concurrency tests on PostgreSQL:

```bash
export PG_AUTH_TEST_URL='jdbc:postgresql://localhost:5432/hsmibot_test'
export PG_AUTH_TEST_USERNAME='postgres'
# Export PG_AUTH_TEST_PASSWORD securely.
./mvnw test
```

Use a dedicated disposable PostgreSQL database. The opt-in PostgreSQL tests create unique
auth_test_*, identity_test_*, house_test_*, mapping_test_*, workflow_test_* and mission_test_* schemas
and drop only those test schemas
after the run. They never migrate public or write real account data.
Mockito is loaded as a test JVM agent through Surefire, avoiding runtime self-attachment on JDK 21.
Mission tests exercise HTTP handlers with signed JWTs on H2 and PostgreSQL: house access, lifecycle,
history, optional filters, event replay/cross-Mission key conflicts and validation.
Tests also cover normalization, duplicates, BCrypt, Unicode limits, JWT tampering/expiry/issuer,
profile scope, password changes, refresh expiry/rotation/reuse, device-scoped logout,
logout-all, inactive accounts, concurrent refresh and web/mobile CSRF boundaries.
Legacy migration tests also verify baseline with preserved data and transactional rejection of duplicate emails.
OTP/Google tests cover pending legacy JWTs, hashed OTPs, committed attempt budgets, expiry,
resend, SMTP failure, single-use concurrency, safe linking and Web/Mobile cookies.
Google verifier unit tests use locally signed tokens and mocked JWK HTTP responses to exercise
signature/audience/issuer/expiry checks without calling Google. Email tests never send real mail.
PostgresIdentityIntegrationTest repeats the identity suite in its own isolated schema;
Migration tests verify legacy verification, refresh revocation, V4 lifecycle conversion and
transactional rejection of inconsistent data without deleting accounts.

## Phase 5A — Workflow Definition

Phase 5A implements backend definition management only. It does not create or execute Missions,
hold a runtime WorkflowContext, publish ROS commands, or apply timeout/retry behavior.

- Workflow is owned by a House. OWNER can create/edit DRAFT definitions, reorder Task/Step,
  validate, activate/deactivate/archive, and create immutable versions. MEMBER can read ACTIVE only.
- Each version has a shared `workflowKey`, increasing `versionNo`, and optional previous version.
  Activating a DRAFT atomically changes the old ACTIVE version in that lineage to INACTIVE.
- NAVIGATE supports `MOVE_TO_POINT`, `PATROL_ZONE`, and `DOCK`. API contracts use business keys
  (`endpointKey`, `zoneKey`, `dockEndpointKey`) and validate them against the House's READY Map.
- `timeoutSeconds`, `retryCount`, and `retryDelaySeconds` are dedicated Step fields.
  `variableContract`, `staticConfig`, `inputContract`, and `outputMapping` are definition JSON only.

Main routes:

| Method | Path | Purpose |
| --- | --- | --- |
| GET / POST | `/api/houses/{houseId}/workflows` | List visible versions / create DRAFT v1 |
| GET / PUT / DELETE | `/api/houses/{houseId}/workflows/{workflowId}` | Read tree / edit or delete eligible DRAFT |
| POST | `/api/houses/{houseId}/workflows/{workflowId}/versions` | Deep-copy ACTIVE/INACTIVE into a new DRAFT |
| POST | `/api/houses/{houseId}/workflows/{workflowId}/validate` | Validate definition without changing state |
| POST | `/api/houses/{houseId}/workflows/{workflowId}/{activate,deactivate,archive}` | Lifecycle transition |
| POST / PUT / DELETE | `/api/houses/{houseId}/workflows/{workflowId}/tasks[...]` | Task CRUD |
| POST / PUT / DELETE | `/api/houses/{houseId}/workflows/{workflowId}/tasks/{taskId}/steps[...]` | Step CRUD |
| PUT | `.../tasks/order` and `.../tasks/{taskId}/steps/order` | Atomic ordering with the complete ID set |
| GET | `/api/workflow-capabilities` | Supported contract metadata |
| GET | `/api/step-types` | Danh mục Step Type/Action, owner, trạng thái executable và schema tham số |
| GET | `/api/step-types/{stepType}` | Chi tiết một Step Type; yêu cầu Bearer JWT |

Migration V9 deliberately aborts if legacy Workflow rows exist because V1-V8 contain no reliable
Workflow-to-House mapping. Resolve that data explicitly before migration; V9 never assigns the first
House or silently deletes legacy definitions. It retains the old `version`, `param_in`, and `param_out`
columns for a later verified cleanup.

## House, HouseMember and private FaceProfile APIs

Implemented backend-only phase: no frontend integration, AI recognition, robot commands,
house deletion or ownership transfer. All routes require an ACTIVE, verified Account and Bearer JWT.
House permissions always resolve Account ID from JWT -> ACTIVE HouseMember in the requested house.
Account has no role. OWNER manages house/config/invitations and all face profiles; MEMBER reads
the house/config/active roster, edits their own display name and manages only their own face profile.

### House and membership

| Method | Path | Purpose |
| --- | --- | --- |
| POST / GET | /api/houses | Create house atomically with OWNER/AwayMode; list my active memberships |
| GET / PUT | /api/houses/{houseId} | Read house/my membership; OWNER replaces editable house fields |
| GET / POST | /api/houses/{houseId}/members | List members; OWNER creates an account-less MEMBER |
| GET / PUT / DELETE | /api/houses/{houseId}/members/{memberId} | Read/rename/soft-remove |
| POST | /api/houses/{houseId}/members/me/leave | MEMBER leaves; OWNER is protected |

Create House: `{"houseName":"Nhà gia đình","address":null,"description":null}`.
Create/rename member: `{"displayName":"Bé An"}`. Client never assigns accountId/role/status.
Account-less members are people in the household, not login identities.
States: ACTIVE, LEFT, REMOVED. One Account has at most one membership per house across its history;
rejoining restores that membership instead of creating a duplicate.
Removal/leaving disables FaceProfile, requires OWNER approval to activate it later, and revokes
pending invitations targeting that profile. No historical rows or face files are erased by leaving.

### Invitations and SMTP

| Method | Path | Purpose |
| --- | --- | --- |
| POST / GET | /api/houses/{houseId}/invitations | OWNER creates/lists invitations |
| GET | /api/houses/invitations/me | Recipient lists invitations matching their verified Account email |
| POST | /api/houses/invitations/{invitationId}/accept | Recipient accepts once |
| POST | /api/houses/invitations/{invitationId}/reject | Recipient rejects once |
| POST | /api/houses/{houseId}/invitations/{invitationId}/revoke | OWNER revokes |
| POST | /api/houses/{houseId}/invitations/{invitationId}/resend-email | OWNER retries SMTP |

Body: `{"email":"member@example.com","targetMemberId":null}`.
If targetMemberId identifies an ACTIVE, account-less MEMBER in the house, acceptance links the
Account to that exact member and preserves the FaceProfile/images. Otherwise acceptance creates
or restores the recipient's normal membership. Name or face similarity never links identities.
The recipient does not need house membership before acceptance, but email must match the DB Account.

Invitations expire after seven days; reject/revoke/accept are terminal. No invitation token or
frontend callback URL is needed: email tells the recipient to log in and open the in-app list.
Creating an invitation commits before synchronous SMTP. SMTP failure still returns 201 with
emailDeliveryStatus=FAILED; the invitation remains usable in-app. SENT means SMTP accepted the
message, not proof of inbox delivery. Explicit resend returns 503 on SMTP failure.
Cooldown: 60 seconds/invitation; 5 send attempts/invitation/hour and 30/OWNER/hour.
Resend never extends expiry. Fix Gmail credentials/restart before testing real email;
tests mock mail and do not send messages.

### Configuration only

GET/PUT `/api/houses/{houseId}/away-mode`: one configuration per house, initially disabled.
PUT includes enabled, startTime, endTime, timezone, movementDetectionEnabled,
intrusionDetectionEnabled, fireDetectionEnabled, notificationEnabled.
Times are both null or both present/different; overnight windows are allowed.
Timezone defaults to Asia/Ho_Chi_Minh. This does not schedule or command a robot.

GET `/api/houses/{houseId}/sensor-metrics` and `/sensor-thresholds`.
PUT `/api/houses/{houseId}/sensor-thresholds/{metricType}` accepts
warningThreshold, criticalThreshold, unit, enabled. OWNER only.
The catalog `app.house.sensors.metrics` is deliberately empty. A metric must have confirmed
unit, sensorType, minimum and maximum before writes are enabled. No default thresholds or assumed
smoke ppm are supplied. Unsupported/unconfirmed metrics return SENSOR_METRIC_NOT_CONFIGURED (409).
Current catalog supports increasing-danger thresholds (critical > warning); decreasing-danger
metrics require a future contract update. Configuration alone does not provide fire detection.

### FaceProfile and private files

Base path: `/api/houses/{houseId}/members/{memberId}/face-profile`.

| Method | Suffix | Purpose |
| --- | --- | --- |
| POST / GET | (base) | Create PENDING profile / read profile and image metadata |
| PUT | /status | Body `{"status":"ACTIVE"}` or INACTIVE |
| POST | /images | Multipart field file |
| GET | /images/{imageId} | Authorized binary JPEG/PNG, Cache-Control: no-store |
| DELETE | /images/{imageId} | 202: block access immediately and queue physical deletion |

One profile per member. Activation needs ACTIVE membership and an AVAILABLE image.
After leaving/removal, only OWNER can approve reactivation; rejoining never automatically does so.
No hard-delete-profile endpoint, embedding input/output, public URLs or direct static file access.

JPEG/PNG content is decoded and re-encoded, ignoring supplied filename/MIME and stripping metadata.
Maximum 5,242,880 bytes before and after normalization, 25 million pixels, five AVAILABLE images.
This validates image content, not whether a human face is present.
Files use server-generated keys under FACE_STORAGE_ROOT (default ./var/private-faces), not public.
Keep that directory private, backed up, persistent across deployment and outside static serving.
It is ignored by Git. FACE_CLEANUP_ENABLED defaults true; worker runs every 60 seconds.
The initial local-filesystem implementation assumes a single backend instance sharing its dedicated
storage; multi-instance deployments need a coordinated/shared storage and cleanup design.

DB rollback tries to delete newly written files; failed cleanup is persisted as a job.
Physical deletion failure retries while the image remains inaccessible. Removing the final AVAILABLE
image makes the profile INACTIVE. A daily-age grace scan removes generated files with no metadata
and old staging files after 24 hours, covering a crash between file write and transaction commit.
Do not delete private files manually or expose storage_key through API.
Backend invalidation does not remove embeddings previously copied to a robot; synchronization is deferred.

### Migrations and test safety

V5 adds membership rules and invitations; deferred PostgreSQL triggers enforce exactly one active
OWNER matching house.owner_account_id at commit. V6 enforces one AwayMode/house and threshold keys.
V7 adds private images/cleanup jobs. Preflight stops on invalid/duplicate legacy data, not silent deletion.
Existing legacy image_url/embedding fields are retained; legacy FaceProfiles become INACTIVE and
require OWNER approval. Old URLs are not downloaded or treated as validated private uploads.
Back up and review production data before startup applies pending V5–V7; Hibernate remains validate.

HouseIntegrationTest covers permissions, linking/rejoin, SMTP failure, upload validation,
concurrent accepts/uploads, rollback and file cleanup. PostgresHouseIntegrationTest repeats the suite
in an isolated house_test_* schema and tests OWNER constraints/unsafe legacy migration rejection.
Tests use generated fixture images and temp storage; they do not migrate public or send real email.

## Phase 4 — simplified Backend Mapping

One imported Map per House, intended for the current single-robot setup. Existing Account/House
membership behavior is unchanged. No device provisioning, Agent auto-upload/reload, revisions,
deployments/ACK, WebSocket, SLAM or navigation is implemented in this phase.

All routes use Bearer JWT and DB membership. OWNER writes/exports; ACTIVE MEMBER reads.
House discovery/import: `GET /api/houses/{houseId}/map` and
`POST /api/houses/{houseId}/map/import`. Discovery returns `mapId`.
All operations on an existing Map use `/api/maps/{mapId}`. Authorization resolves
Map -> House -> ACTIVE HouseMember; OWNER writes/exports, MEMBER reads.
The old house-scoped resource paths and `PUT /api/houses/{houseId}/map` have been removed.
One Map per House and Zone -> Map database relationships are unchanged; no migration is needed.

| Method | Path (relative resource paths start at `/api/maps/{mapId}`) | Purpose |
| --- | --- | --- |
| POST | `/api/houses/{houseId}/map/import` | OWNER imports the complete robot bundle |
| GET | `/api/houses/{houseId}/map` | Discover the House's Map and its mapId |
| GET / PUT | (base) | Read metadata / OWNER renames only |
| GET | /image | Private PNG, Bearer required, Cache-Control no-store |
| GET | /export | OWNER ZIP of current endpoints.yaml and zones.yaml |
| GET / POST | /zones | List/create Zone |
| GET / PUT / DELETE | /zones/{zoneId} | Read/update/delete Zone |
| GET / POST | /endpoints | List/create Endpoint |
| GET / PUT / DELETE | /endpoints/{endpointId} | Read/update/delete Endpoint |
| GET / POST | /endpoint-groups | List/create Group |
| GET / PUT / DELETE | /endpoint-groups/{groupId} | Read/update/delete Group |
| PUT | /endpoint-groups/{groupId}/members | Replace ordered Endpoint IDs atomically |

Swagger tag: Mapping. Login, Authorize with access token, create/use a House where you are OWNER,
then POST `/api/houses/{houseId}/map/import` using fields mapName, pgmFile, mapYamlFile, endpointsYamlFile, zonesYamlFile.
Import is manual OWNER upload of robot-generated files, not autonomous HTTP from Robot Agent.
File parts are required; empty configuration uses `endpoints: {}` / `zones: {}`, not empty files.
PGM P2/P5 supports 8/16-bit samples, max 25 MiB (26,214,400 bytes), max 25 million pixels.
Each YAML max 64 KiB; multipart total max 27 MiB. Actual content is parsed, not trusted by extension.
Face uploads still enforce their independent 5 MiB service limit despite the larger shared multipart ceiling.

Map YAML requires image (PGM basename only, never URL/path), resolution > 0, origin [x,y,yaw],
negate 0/1, 0 <= free_thresh < occupied_thresh <= 1; mode defaults trinary and accepts trinary/scale/raw.
No referenced image path is opened. Endpoint/Zone YAML map_id must match; frame defaults to map
and must equal map. SnakeYAML safe parsing rejects custom objects, duplicate keys, collection aliases
and multiple documents; nesting and input sizes are bounded.
Each Endpoint entry must include endpoint_type (WAYPOINT, CHARGER, or PARK), and each Zone entry
must include zone_type (KEEP_OUT, SPEED, or NO_STOP); the importer never infers type from a key or name.
PNG preserves the PGM raster as grayscale for display (16-bit samples scaled to 8-bit).
It is not an occupancy classification, obstacle/reachability analysis or realtime map.

Metadata (resolution, origin including yaw, width/height) is immutable after import.
Import only persists READY after validating the entire bundle; invalid input creates no partial Map.
Second import returns MAP_ALREADY_EXISTS (409), never replaces files/config or updates Robot.currentMap.
The raw imported files are retained byte-for-byte. CRUD changes only current DB configuration.
No revision history is created. Export has map_id and robot keys compatible with existing resolvers;
it does not apply configuration to the robot. Groups stay backend-only until a robot Group contract exists.

Examples:

```json
{"endpointKey":"EP_START","name":"Điểm bắt đầu","endpointType":"WAYPOINT","frameId":"map","x":-2.056,"y":-1.79,"yaw":2.757}
```

```json
{"zoneKey":"ZONE_A","name":"Vùng A","zoneType":"KEEP_OUT","frameId":"map","wallFollowingEnabled":false,"polygon":[{"x":0,"y":0},{"x":2,"y":0},{"x":2,"y":2},{"x":0,"y":2}]}
```

```json
{"endpointIds":[201,202]}
```

Create key is stable, case-sensitive and unique within Map; PUT omits key and cannot change it.
Zone type is one of KEEP_OUT (khu vực cấm vào), SPEED (khu vực giới hạn tốc độ), or
NO_STOP (khu vực cấm dừng). Endpoint type is one of WAYPOINT (điểm đường/điểm trung gian),
CHARGER (điểm sạc), or PARK (điểm đỗ/chờ). These values are persisted and included in export.
Coordinates are metres in Map frame; yaw is radians. Bounds use inverse origin rotation and include
outer raster boundaries with 1e-9 metre numerical tolerance. Rendering uses image Y downward:
for local coordinates lx/ly, continuous pixel boundary u=lx/resolution, v=height-ly/resolution.
Pixel centres use the corresponding half-pixel offsets; do not confuse pixel indices with boundaries.
This does not check whether an Endpoint is occupied or reachable by the robot.

Polygon: 3–256 distinct vertices, simple/no holes, nonzero area; do not repeat the first vertex.
Zones may be disjoint or share boundary/vertices, but no shared interior area:
partial overlap, containment and equality all return ZONE_OVERLAP.
Concave valid polygons are allowed unless wallFollowingEnabled=true, which requires convex.
That flag only triggers validation, not a robot command or smoke/fire function.
The sample classroom/smoke Zones from the robot are nested and therefore rejected together.
Use actual compatible polygons; backend never silently moves or clips robot coordinates.
JTS validates topology/interior intersection, no PostGIS dependency.

Group supports an empty ordered list, no duplicate Endpoint, max 1000 members, all from the same Map.
Bad replacement rolls back entirely. Endpoint deletion is blocked while referenced by a Group;
Zone deletion is blocked by Robot.currentZone or MissionEvent.detectedZone. Deleting a Group
removes only membership rows, not Endpoints. No Map delete/replacement endpoint in this phase.

MAP_STORAGE_ROOT defaults ./var/private-maps, never static/public and ignored by Git.
Immutable files are five fixed filenames in a generated UUID directory. Keep root private,
backed up and persistent; only single-instance local storage is supported.
Rollback attempts to delete a new bundle; failed cleanup/crash orphans are swept after a 24-hour grace
by MAP_CLEANUP_ENABLED=true (every minute). Referenced bundles are never removed by that sweep.
Heavy imports are serialized within the backend instance; DB House lock and unique index prevent duplicates.

V8 checks for existing Mapping data before conversion. If any legacy Map/Zone/Endpoint/Group rows exist,
it deliberately stops with 'Mapping migration requires review'; it does not guess robot keys, delete data
or offer an automatic destructive workaround. Review/back up data and design explicit conversion first.
For empty legacy mapping tables V8 adds one-Map/House, stable keys, same-Map Group FKs,
sequence uniqueness, storage metadata and numeric(38,18) coordinates. Lost legacy precision cannot be recovered.
Tests cover H2/PostgreSQL, malformed files, geometry, access control, concurrency, rollback,
immutable originals/export, orphan retention/cleanup, cross-Map constraints and legacy preflight.
No test launches ROS, modifies the robot config or sends email.

Implementation references:

[Spring Security JWT](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html),
[Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html).
[Google ID-token verification](https://developers.google.com/identity/gsi/web/guides/verify-google-id-token),
[Spring Boot Mail](https://docs.spring.io/spring-boot/4.0/reference/io/email.html),
[Google App Passwords](https://support.google.com/accounts/answer/185833).

## Phân quyền ADMIN / OWNER / MEMBER

Thiết kế, API, bootstrap ADMIN, migration và kiểm thử: [Phân quyền backend](docs/backend-authorization.md).

### Workflow Backend execution (phase 1)

Backend has an execution port and durable runtime for `NAVIGATE/MOVE_TO_POINT`,
with robot reservation, dispatch/results, cancellation and restart reconciliation.
The default adapter is unavailable (503); no real robot connector or simulation
is enabled in production. See [execution contract and rollout limits](docs/workflow-execution.md)
for APIs, V19 migration, state semantics and dedicated database tests.

### MQTT command/result — first slice (2026-10-24)

MQTT 5 TLS is opt-in and disabled by default. One configured robot (`hsmibot`) can execute a newly
created WorkflowRun containing one CONDITION/WAIT step for one second. The committed gateway command
queue is the outbox; transport ownership excludes HTTP polling and backend WAIT execution. Result ACK
follows database commit. This is separate from the Mission executor and does not claim live robot acceptance.

See [contract, source audit and exact staging runbook](docs/mqtt-transport.md),
[shared JSON schema](docs/mqtt-v1.schema.json) and
[explicit isolated-staging definition fixture](scripts/mqtt-wait-definition.sql).
C4.1 preserves admin V34 and moves the conflicting seed unchanged to V39. See the
[history audit and migration gates](docs/flyway-v34-c41.md),
[Robot Gateway Integration Contract](docs/robot-gateway-mqtt-v1.md), and
[nonprivileged Raspberry Pi broker templates](deploy/mqtt/README.md).
Legacy WSS/G4 is a separate database lineage; raw empty-DB setup still requires the documented V18 preparation.

C8's source-pinned Gateway/ROS contract binding and **NO_GO** interlock are documented in
[the C8 Backend runbook](docs/c8-backend-handoff.md) and [executable preflight plan](docs/c8-preflight.md).
Offline tests verify the external Robot export,
native readiness/result correlation and production Backend persistence. The four verified Robot exports
now bind C8_OWNED_READY/ready.json, the launcher-owned 60-second observation deadline, one-shot STOP,
actual production MQTT payload exports, original Agent exit and post-stop ACKED hashes.
The complete WAIT-only Agent import closure and selected upstream Agent tests pass offline.
The previous runtime-adapter selection passed 119 Java, 55 Backend Python, 11 Agent and 107 Gateway cases
(including 13 Paho transport and 14 bounded-launcher tests) in the approved disposable environment. Remaining
Linux/full-suite coverage and current live preflight/evidence are required before live GO.
The real guarded operator adapter now uses authenticated production HTTP/MQTT and standard strict SSH;
activation requires explicit approval, private provisioned inputs and independent Robot readiness.
The academic adapter leaves final ACKED/collector verification to a locally authorized Pi operator;
no dedicated inspector SSH account is needed and pending evidence is never final PASS.
See the preflight plan for exact login/run/launch/manual acceptance/cancel commands; default activation remains disabled.
The exact nine-file supplement is listed in [the export allowlist](docs/c8-agent-source-export.txt)
and printed by `python3 -B scripts/c8.py export-list`; runtime operations stay blocked.

C7 Mac preparation and the phased Spring Boot/PostgreSQL/MQTT test are documented in
[the C7 runbook](docs/c7-mqtt-e2e.md). The harness exports committed QUEUED IDs, waits for actual
Mock CONNACK/both SUBACKs and Robot 4caef9c's native SUBSCRIPTIONS_READY, then starts once.
The DRAFT WAIT fixture completes through the existing outbox/inbox without an activation call.
A test-only observer and JSONL adapter preserve
real wire evidence. Offline checks passed; live execution requires private credentials,
the staged Pi observer and explicit authorization. Production transport/contracts are unchanged.
