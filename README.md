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

Baseline writes only Flyway metadata; startup then applies V2 and Hibernate validates all entities.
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

1. Register an account with the example body (replace the email when needed).
2. Login with that account. Keep X-Client-Type as web.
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

Email is trimmed/lowercased and unique. Username/email verification/House creation are not
part of registration. Password requires at least eight Unicode code points, at most 72 UTF-8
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

Common failures: 400 validation/malformed request/current password incorrect;
401 invalid credentials/JWT/refresh token/reused refresh token;
403 suspended account or rejected client origin; 409 duplicate email/data conflict.
X-Client-Type is optional (defaults to web) and accepts only web/mobile.
An invalid value returns 400 with INVALID_CLIENT_TYPE. It does not grant permissions.

## Web and native mobile

**Web:** omit X-Client-Type or set it to web. Browser POST requests to register/login/refresh/logout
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
they remain usable until expiry, at most 15 minutes. ACTIVE/SUSPENDED status is checked
against the account for profile/session operations.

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
logout-all, suspension, concurrent refresh and web/mobile CSRF boundaries.
Legacy migration tests also verify baseline with preserved data and transactional rejection of duplicate emails.

Implementation references:
[Spring Security JWT](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html),
[Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html).
