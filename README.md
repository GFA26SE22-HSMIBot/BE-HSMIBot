# HSMIBot Backend

Spring Boot 4.1.1, Java 21, PostgreSQL. Authentication is independent of House membership.
Account has no role. House authorization will resolve accountId + houseId through HouseMember
(OWNER/MEMBER) when House APIs are implemented. JWT has no role/permission claims.

## Configuration and startup

Set DB_URL, DB_USERNAME, DB_PASSWORD and JWT_SECRET through environment variables,
or copy [.env.example](.env.example) to .env in the backend working directory.
Spring imports that file as properties; use unquoted values without shell export statements.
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

**Before starting this version against an existing database:** back up and review V3.
Startup automatically applies pending Flyway migrations. V3 marks every legacy Account as
unverified and revokes existing refresh sessions. This is intentional: users must verify and
log in again. The code change itself does not apply V3 to your running database.

For a **new empty database**, migrations run automatically:

```bash
./mvnw spring-boot:run
```

For an **existing Hibernate-created database**, first back up and review its schema against V1.
Do not apply V1 directly to existing tables or enable baseline-on-migrate globally.
The database inspected on 2026-10-10 had 24 business tables, an empty flyway_schema_history,
and zero accounts before the local database fix.
The local database was subsequently baselined at V1 and migrated to V2 on 2026-10-10;
its original empty history table was archived. Do not repeat baseline on this migrated database.
After verifying the target DB_URL and schema, explicitly mark its existing schema as V1:

If flyway_schema_history already exists but is empty (as in the inspected database),
first run [scripts/prepare-legacy-baseline.sql](scripts/prepare-legacy-baseline.sql)
using psql with `-v ON_ERROR_STOP=1`. It verifies the history is empty and renames
that table and its indexes to archive them. Flyway refuses baseline over an existing empty
history table. The script stops if real migration history exists.

```bash
./mvnw flyway:baseline
./mvnw flyway:info
./mvnw spring-boot:run
```

Baseline writes only Flyway metadata; startup then applies pending V2/V3/V4 and Hibernate validates all entities.
The Flyway Maven commands require all three DB_* environment variables (the plugin does not
load Spring's .env import). Use baseline only on a reviewed
legacy schema matching V1, never to bypass migration errors.
V2 rejects null/blank emails, missing names/password hashes, unsupported account status
and duplicate normalized emails before altering data. It normalizes emails, adds constraints
and creates refresh_token. The unused legacy username column is deliberately retained;
it is not mapped to Account and is never accepted/returned by these APIs.
Legacy data problems require explicit remediation; do not delete accounts to make migrations pass.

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

```bash
./mvnw test
```

Default tests use isolated H2, no external database, and do not run PostgreSQL migrations.
To verify real migrations, Hibernate validate and the same API/concurrency tests on PostgreSQL:

```bash
export PG_AUTH_TEST_URL='jdbc:postgresql://localhost:5432/hsmibot-db'
export PG_AUTH_TEST_USERNAME='postgres'
# Export PG_AUTH_TEST_PASSWORD securely.
./mvnw test
```

The opt-in PostgreSQL tests create unique auth_test_* schemas and drop only those test schemas
after the run. They never migrate public or write real account data.
Tests cover normalization, duplicates, BCrypt, Unicode limits, JWT tampering/expiry/issuer,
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
{"endpointKey":"EP_START","name":"Điểm bắt đầu","frameId":"map","x":-2.056,"y":-1.79,"yaw":2.757}
```

```json
{"zoneKey":"ZONE_A","name":"Vùng A","frameId":"map","wallFollowingEnabled":false,"polygon":[{"x":0,"y":0},{"x":2,"y":0},{"x":2,"y":2},{"x":0,"y":2}]}
```

```json
{"endpointIds":[201,202]}
```

Create key is stable, case-sensitive and unique within Map; PUT omits key and cannot change it.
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
