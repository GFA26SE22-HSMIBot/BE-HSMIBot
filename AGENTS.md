> MQ ADC monitoring: Firmware with filtered MQ fields sends 10-bit `environment.mq2Adc` and
> `mq135Adc` on the existing MQTT topic. Only the filtered pair feeds ADC alerts. Each House
> configures separate directional warning, critical and clear limits through `/api/houses/{houseId}/mq-adc`.
> No policy means alerts are disabled for that channel. V91 stores ADC state and seven days of
> sampled history separately from legacy ppm. Apply V91 and deploy Backend before updating the
> Pi gateway to send the new fields.

> MQ monitoring (2026-12-17): existing MQTT v2 environment telemetry carries PROPANE_EQ and CO2_EQ
> from the Pi. Current MQ alerts require fresh in-band verified ppm and configured House thresholds.
> ADC remains available for diagnostics and older Workflow results. Smoke ADC no longer creates
> hazards. GAS_LEAK_SUSPECTED (HIGH) and AIR_QUALITY_WARNING (WARNING) use capture-time locations.
> AI fire remains CRITICAL and can include recent gas context from the same capture zone. No migration.

> House mission speeds (2026-12-17, source): OWNER GET/PUT `/api/houses/{houseId}/navigation-speed`.
> Linear 0.05–0.25 m/s, angular 0.10–0.50 rad/s; restricted ≤ unrestricted. Missing V88 row keeps
> 0.20/0.50 and 0.15/0.50. Dispatch uses house speeds and sends optional MQTT `max_angular`.
> V88 is applied on production.
>
> Robot host telemetry (2026-12-17, source): optional MQTT v2 `TELEMETRY.host` carries Pi hostname, board
> serial/model, CPU, memory and uptime. Status APIs expose `host` only while the Robot is online. No migration.
> Deploy Backend before Robot. See docs/integration/robot-host-telemetry-v1.md.
>
> Alerts prefer verified MQTT poses at capture time. Samples must match the active map, the Mission map
> when available, and the capture window. A running Mission can estimate a zone from a Nav2 path or a
> freshly completed step destination. An alert can reuse a verified preparation pose or request a
> stationary LiDAR match from an idle Robot.
> Both paths require the Robot's odometry to cover the capture. Pi telemetry can report optional
> AMCL or ODOMETRY pose provenance. Deploy Backend before this Pi telemetry update.
> Zone edits and map activation invalidate cached polygons after commit. Delivery proceeds immediately
> and verified locations update the original alert and recipient snapshots.
>
> Schedule conflict and bounded catch-up (2026-12-02, source): estimate occupancy from successful
> Mission timestamps for the same Robot and Workflow version. Active schedule writes check 90 days
> of same-Robot occurrences. Robot-busy slots default to SKIPPED and can opt in to a bounded wait.
> V81 adds the delay setting and duration query index. Schedule time columns and the due query
> use UTC directly. See docs/integration/schedule-conflict-v1.md.
>
> Face enrollment integration follow-up (2026-11-13, source/test): FE's existing
> slot1..slot5 endpoint is unchanged. Pi AI adds the missing /v1/faces/enroll
> compatibility route; Robot adds authenticated IMAGES_READY/READY/ERROR ACKs,
> lost-response retry and optional host systemd polling with pinned SSD UUID.
> FaceService retired-file cleanup is outside rollback so post-commit cleanup
> failure cannot delete the new originals. No old migration or FE source changed.
> VPS read-only probe found no FACE_AI_URL/TOKEN and no deployed ACK/status routes.
> Pi reconnected after a temporary Tailscale outage: isolated ARM64 tests passed,
> candidate loaded both models, rejected a real multi-face JPEG and verified the
> actual SSD/empty VPS gallery (Robot 9, House 10). Candidate stopped; production
> image/worker and Backend configuration/schema unchanged. Live enrollment pending.
> Contract: docs/integration/face-enrollment-fe-be-pi-v1.txt.
> Verification: clean verify 611 executed PASS, 451 opt-in PostgreSQL/ENOSPC skips,
> zero failures/errors; focused 51 PASS; Robot/Linux+Pi ARM64 113 PASS; AI ARM64 28 PASS; actual
> Java manifest/normalized bytes consumed by Python HTTP/SSD client PASS (AI fixture).
>
> Face gallery ACK (2026-11-10, source only): additive V64 records per-Robot
> IMAGES_READY/READY/ERROR reports validated against current House/version/count.
> FE House status expires readiness after 90 seconds and never exposes old-House
> ACK metadata after transfer. Robot polling reports after verified SSD publish
> and local embedding; VPS writes alone never imply Pi sync. No production deploy,
> Pi worker activation or identity-recognition acceptance is implied. Contract:
> docs/integration/face-gallery-sync-status-v1.txt.
>
> Multi-Map per House (2026-11-10, source only, offline H2 + opt-in disposable PostgreSQL): additive V63 replaces
> `uq_map_house` with `UNIQUE(house_id, robot_map_key)`/`(house_id, map_id)`, adds `house.active_map_id`/
> `previous_active_map_id` (composite FKs), `map.image_sha256` and `workflow.map_id`; a verified
> `robot.current_map_id` moves into the House, ambiguous data stays null; no row deleted; policy
> `backward_compatible: false`. `Robot.currentMap/currentZone` are unmapped. Import adds Maps (409 `MAP_KEY_EXISTS`);
> OWNER activates/rolls back through `APPLY_MAP {name, imageSha256}` and the Active Map changes only on confirming
> telemetry `mode` (`activeMapSha256`). Mission start / Direct Goal / Initial Pose enforce `ACTIVE_MAP_NOT_SET`,
> `WORKFLOW_MAP_NOT_ACTIVE`, `ROBOT_MAP_MISMATCH`. T06 promote is now register (never deletes). V63 not applied to
> any shared DB; no broker/Pi/hardware acceptance implied. See [multi-map v1](docs/integration/multi-map-v1.md) §5.

> Mapping Studio T06 (2026-11-10, source only, offline H2 + opt-in PostgreSQL): optional telemetry `mode` (strict,
> null allowed) is exposed on robot status/realtime; live MAPPING/SWITCHING blocks Mission start, Direct Goal and
> Initial Pose/Confirm with 409 `ROBOT_MODE_MAPPING`. START/STOP_MAPPING, SAVE/APPLY/ROLLBACK_MAP reuse the OPERATION
> request registry; Gateway preview/saved-map PGM ingest and the 3 saved bundles live in memory only; promote deletes
> the House Map with the existing MAP_IN_USE rules and imports the bundle in one transaction. No migration, broker,
> Robot or live acceptance implied. See [mapping-studio-v1](docs/integration/mapping-studio-v1.md) and contract E9.

> Direct Goal + Initial Pose (2026-11-10, source only, offline H2 tests): `navigation/goals` creates and starts a
> one-step `MOVE_TO_POINT` Mission from a hidden per-House `SYSTEM_DIRECT_GOAL` Workflow (never listed, edited,
> scheduled or usable for user Missions), so Mission exclusivity, 60 s COMMAND_ACK, 600 s Nav2 deadline and CANCEL
> apply unchanged. OWNER `localization/initial-pose|confirm` publish MQTT `OPERATION` on `{prefix}/operations`;
> `operation-acks` (denied grant only warns) feeds a bounded in-memory registry; TELEMETRY gains optional
> `localization`. No migration, broker, Pi or live acceptance. See [navigation ops v1](docs/integration/navigation-ops-v1.md).

> Navigation execution deadline (2026-11-10, source only): `MOVE_TO_POINT` `timeoutSeconds` is now
> **1..600 with default 600** on the Backend, in `NavigationPayload`, in the Gateway `parameters()` validator
> and in all three copies of `mqtt-v2.schema.json`. `timeout_seconds` is defined as the Nav2 execution
> deadline of one goal, measured from goal acceptance; it never includes the COMMAND_ACK wait. The 60 s
> COMMAND_ACK deadline, the 1 s `WORKFLOW` transport expiry, every safety lease/watchdog and the
> `PATROL_ZONE` per-leg bound (still 1..120) are unchanged, and `MOVE_TO_POINT` remains exempt from the
> Gateway's own expiry fencing (`execution_bounded = false`), so the Backend keeps waiting for the terminal
> STEP_RESULT. A Nav2 execution timeout now reports `NAVIGATION_EXECUTION_TIMEOUT` instead of the generic
> `NAV2_EXECUTION_FAILED`, so a timeout is distinguishable from `CANCELED_BY_BACKEND`; an unconfirmed cancel
> is still never reported as a successful stop. No migration, broker, Pi or hardware acceptance is implied.
> See [FE-BE-ROBOT contract E6.1-E6.3](docs/integration/FE-BE-ROBOT-CONTRACT.md). The Robot change is a
> separate PR that must be rolled out first: an older Gateway rejects a 600 s payload with
> `INVALID_NAVIGATION_TIMEOUT`.

> Face gallery SSD sync (2026-11-10, source only): new registered face files use
> house/member/profile IDs plus a server UUID; legacy UUID keys remain supported.
> Authenticated Gateway manifest/content APIs export only the provisioned Robot's
> ACTIVE House/member/profile gallery, with content-hash versions and SHA-256.
> Robot opt-in sync publishes complete verified SSD snapshots, preserves offline
> reads on network failures and invalidates known revocations/reassignment.
> No schema migration, production deploy, FULL activation or identity recognition
> integration is implied. Contract: docs/integration/face-gallery-sync-v1.txt.
> Backend/H2 selected: 37 PASS; Robot Pi/Linux related: 77 PASS; no failures/errors/skips.
>
> Independent capture queue follow-up (V61, source only): new jobs have immutable
> queued-only deadlines (default 24 h), CANCELED/QUEUE_EXPIRED and stable Media IDs.
> Claimed/local-ready and old null-deadline jobs never expire under this policy.
> This change does not authorize production deployment or alter existing V60 SQL/P0.3.
> FE handoff: docs/integration/independent-capture-fe-acceptance.txt.
>
> Independent capture (V60, Backend implementation): CAPTURE_MEDIA is retired from configurable
> workflows and new Mission creation; persisted old snapshots retain the legacy completion path.
> Standalone HTTP capture jobs reserve Media without fake MissionEvents, bind immutable House/Robot
> ownership, and distinguish LOCAL_READY on Pi from AVAILABLE on VPS. Pi polling/journaling/AI and
> two-copy deletion are not implemented by this Backend change. No production migration or hardware
> acceptance implied. See [independent capture contract](docs/integration/independent-capture-v1.txt).

> Environment monitoring (2026-11-08): MQTT v2 `TELEMETRY` gains one optional `environment` key
> (`ageMs`, `mq2RawAdc`, `mq135RawAdc`, `temperatureC`, `humidityPct`); absent or null keeps older
> payloads fully valid. Backend classifies each sensor LIVE/STALE/UNAVAILABLE from its own receive
> time plus the reported sample age, exposes it in `GET /api/robots/{id}/status` and
> `robot.environment.updated`, and runs a NORMAL->PENDING->ACTIVE->RECOVERED episode per
> House+robot+metric+anomaly in additive V59 `environment_episode` (debounce 5 s, recovery 10 s,
> cooldown 600 s, all configurable under `app.environment.*`). Hazardous numbers stay in
> `sensor_threshold`: an unconfigured metric is displayed, never judged. The global
> `app.alert.cooldown` and the Workflow `READ_ENVIRONMENT`/`SafetyEvaluationService` path are
> unchanged. An absent `environment` key (no source) and an explicit `environment: null` (source with
> no usable sample, so UNAVAILABLE) are distinct, including right after a Backend restart; the 5 s
> debounce counts only one unbroken run of valid observations, so a stale/null sample or an
> unobserved gap longer than `stale-seconds` restarts it rather than completing it. No
> migration, broker, robot or live acceptance is implied: V59 is still unapplied and its
> PostgreSQL verification is opt-in (`PostgresEnvironmentMigrationTest`). See
> [environment telemetry v1](docs/integration/environment-telemetry-v1.md).

> Simple mission dispatch (2026-11-01): a Mission's Robot steps go to the Robot together in one MQTT v2 `WORKFLOW` message (split only at CHECK_IF); the Robot queues and runs them in order and reports each STEP_RESULT. The 50 ms navigation lease is removed and MOVE_TO_POINT no longer needs Sync Now (Backend resolves `endpointKey` from the database). Resend stops at COMMAND_ACK. See [mission-only runtime](docs/mission-only-runtime.md).

> Manual config sync (2026-10-30): 38 active entity tables after additive V48. SAVE only advances desired config data version; explicit OWNER Sync Now freezes a durable request. Robot applies WorldModelStore/ZoneManager at an idle boundary and ACKs via authenticated HTTPS. No live migration/broker/Pi acceptance implied. See [manual config sync](docs/manual-configuration-sync.md) and [offline test report](docs/manual-config-sync-report.md). Historical snapshots below retain their dates.

> Current architecture (2026-10-28): Mission-only execution, MQTT v2, 37 active entity tables; AwayMode and system settings retained. See [mission-only runtime](docs/mission-only-runtime.md). Earlier snapshots below are historical and do not authorize v1 runtime activation.

> Capture media update (2026-10-29): BE and Robot FULL Gateway now implement Backend-reserved
> SNAPSHOT/VIDEO capture, bounded upload retries and compact MQTT v2 completion. BE validates
> stored AVAILABLE media ID/mode/MIME/size/step before accepting success; upload retries serialize
> per Media row and Storage failure persists FAILED. Private content/download URLs enforce House
> MEDIA policy. Budgets: snapshot 45 s, video duration + 75 s, plus 15 s transit. Robot setup is
> `HSMIBot/ops/mqtt/CAPTURE-MEDIA.md`. No migration, live Storage, broker or hardware acceptance
> is implied; consult the task report for actual automated test results.

# HSMIBot API documentation conventions

For every new or changed endpoint, define its OpenAPI contract alongside implementation.
Use controller annotations rather than centralized path switches that overwrite other modules.

- Every controller has a module @Tag. Use Authentication, Accounts, House Management,
  Mapping, Workflow & Mission, and Alert, Media & History as applicable.
- Every operation has a stable unique operationId and concise Vietnamese summary. Omit
  `@Operation.description`; keep detailed rules in parameter/schema/response documentation.
- Document public endpoints explicitly without Bearer security; protected endpoints use bearerAuth.
  Hide injected AuthenticationPrincipal and servlet objects from caller parameters.
- Describe headers, path/query parameters, required/optional behavior, defaults and accepted values.
  X-Client-Type accepts web/mobile, defaults to web, and is not authentication or authorization.
- Annotate request/response DTOs with @Schema descriptions, examples, formats and required fields.
  Passwords use writeOnly/password format; custom byte limits must be explained.
  Use fictitious examples only. Runtime validation is separate from documentation.
- Document each actual success/error status using @ApiResponses, typed schemas and JSON examples.
  Examples must match current runtime envelopes and error codes; never silently change runtime
  response formats just to match an illustrative example.
- Web refresh is HttpOnly cookie based; mobile refresh uses JSON from native clients without
  Origin/Cookie. Swagger runs in web mode and uses {} for refresh/logout.
  Describe cookies, token rotation/reuse, expiry and logout/password-change effects.
- Account stores only system_role USER/ADMIN. House permissions resolve accountId + houseId -> HouseMember; ADMIN cannot own/join any House or bypass House authorization.
  Document OWNER/MEMBER permissions for House endpoints and enforce them at runtime.
- Expand documentation scanning for new modules; do not document endpoints that are not implemented.
- Keep springdoc pinned to a version compatible with the project's Spring Boot major version.
- Verify generated JSON/YAML, schemas/examples/security and UI access after contract changes.
- Local-password accounts start PENDING_VERIFICATION and require email OTP before login, including legacy accounts.
  New Google accounts become ACTIVE with emailVerifiedAt after backend verification of Google's signed email_verified claim; no HSMIBot OTP.
  Account status uses ACTIVE/INACTIVE/PENDING_VERIFICATION only; INACTIVE never gains access through OTP or Google.
  Document OTP as a six-digit string, never return/log it, and keep verification separate from status.
  Verification does not issue a session. OTP request uses a generic acknowledgement and persistent limits.
- Google ID tokens are distinct from HSMIBot JWTs. Document successful (200) and
  link-required (409) responses. Never auto-link matching email; linking requires JWT + current password.
  Account may have no password; first-password setup and recovery are not implemented.

## Luồng và tiến độ dự án hiện tại

Cập nhật: **2026-10-15** (Asia/Ho_Chi_Minh). Đây là snapshot từ mã nguồn và các lần kiểm tra
đã thực hiện, không phải cam kết mọi dịch vụ/phần cứng đang hoạt động. Khi thay đổi nghiệp vụ,
cập nhật snapshot này cùng implementation, Swagger và test. Không ghi credentials, OTP,
token hoặc thông tin cá nhân thật vào tài liệu.

### 1. Phạm vi và mức độ hoàn thành

| Thành phần | Hiện trạng | Chưa hoàn thành |
| --- | --- | --- |
| Backend `BE-HSMIBot` | Account/Auth, House/HouseMember, lời mời SMTP, cấu hình nhà, FaceProfile/ảnh riêng tư, Mapping, Workflow Definition Phase 5A, Swagger và test | Robot/Mission runtime, đồng bộ AI/ROS và FE |
| Frontend `../FE-HSMIBot/web` | React/TypeScript, giao diện và mô phỏng bằng state/localStorage | Tích hợp API backend, Google SDK và robot thật |
| Robot `../HSMIBot` | ROS, driver, motor, SLAM, navigation, camera, node giọng nói/AI | Tích hợp Account/House/Mission của backend; xác nhận vận hành trên phần cứng |
| Mobile | Backend có token transport dành cho native mobile | Chưa thấy source mobile trong repo FE tại thời điểm rà soát |

Chưa có luồng end-to-end Web -> Backend -> Robot -> Backend -> Web. Không dùng mức hoàn thiện
giao diện, bảng/entity hoặc tên node ROS để khẳng định nghiệp vụ đã chạy thật. Không có cơ sở
để gán phần trăm hoàn thành toàn dự án.

### 2. Vòng đời Account — đã triển khai backend

- Dùng enum `account/entity/AccountStatus.java`: `ACTIVE`, `INACTIVE`, `PENDING_VERIFICATION`.
- Đăng ký email/mật khẩu: `PENDING_VERIFICATION`, `emailVerifiedAt=null`.
- OTP thành công: chuyển `ACTIVE`, lưu thời điểm xác minh, không cấp phiên; quay về Login.
- Google mới: backend xác minh Google ID token và signed claim `email_verified=true`, tạo
  `ACTIVE`, lưu `emailVerifiedAt`, cấp phiên ngay; không cần OTP HSMIBot.
- `INACTIVE`: chặn login, refresh và API cần xác thực. OTP/Google không tự kích hoạt lại.
- `Account.deactivate()` giữ nguyên `emailVerifiedAt`. `reactivate()` chỉ từ `INACTIVE`:
  đã xác minh -> `ACTIVE`; chưa xác minh -> `PENDING_VERIFICATION`.
- Helper vòng đời không phải API quản trị. Chưa có endpoint vô hiệu hóa/kích hoạt lại;
  việc sử dụng helper sau này phải nằm trong luồng có kiểm tra quyền.
- `Account.system_role` chỉ chứa USER/ADMIN; JWT không chứa role nhà. `House.owner_account_id` xác định chủ sở hữu;
  quyền theo nhà phải tìm `HouseMember` bằng `accountId + houseId` rồi kiểm tra role.
- Authorization theo House đã có: JWT -> Account đủ điều kiện -> membership ACTIVE -> OWNER/MEMBER.
  HouseMember còn đại diện người không có Account; account_id nullable, không cấp quyền đăng nhập.

### 3. Danh sách API đã triển khai

| Method | Endpoint | Luồng / điều kiện |
| --- | --- | --- |
| POST | `/api/auth/register` | Public; tạo Account chờ xác minh và yêu cầu gửi OTP |
| POST | `/api/auth/login` | Public; email + mật khẩu, Account ACTIVE đã xác minh |
| POST | `/api/auth/google` | Public; Google ID token được backend kiểm chứng |
| POST | `/api/auth/email/otp/request` | Public; yêu cầu gửi/gửi lại OTP, response chung 202 |
| POST | `/api/auth/email/verify` | Public; xác minh OTP, không cấp JWT/cookie |
| POST | `/api/auth/refresh` | Refresh token, không cần Bearer; Account đủ điều kiện |
| POST | `/api/auth/logout` | Refresh token; thu hồi phiên hiện tại |
| POST | `/api/auth/logout-all` | Bearer; thu hồi mọi refresh session |
| GET | `/api/accounts/me` | Bearer; lấy profile của Account trong JWT |
| PUT | `/api/accounts/me` | Bearer; sửa fullName, phone, avatarUrl |
| PUT | `/api/accounts/me/password` | Bearer + mật khẩu hiện tại; đổi mật khẩu |
| POST | `/api/accounts/me/identities/google` | Bearer + mật khẩu hiện tại + Google ID token; liên kết |

Public không có nghĩa bỏ qua validation, Origin/client rules hoặc rate limit. Swagger tại
`/swagger-ui.html`; JSON/YAML OpenAPI tại `/v3/api-docs` và `/v3/api-docs.yaml`.

### 4. Các luồng Auth chi tiết

#### 4.1. Register và Login bằng mật khẩu

1. DTO chuẩn hóa email trim/lowercase; validation email/password/fullName, phone tùy chọn.
2. Register kiểm tra email duy nhất, BCrypt cost 12, tạo Account PENDING_VERIFICATION.
   Mật khẩu tối thiểu 8 Unicode code points, tối đa 72 byte UTF-8; không trim mật khẩu.
3. Account transaction commit trước khi gọi luồng OTP; không tạo House hoặc token.
4. OTP thành công kích hoạt Account. Login kiểm tra BCrypt, trạng thái và xác minh email,
   rồi cấp JWT và refresh session.
5. Mỗi lần login tạo family riêng; hỗ trợ nhiều thiết bị. Không có username.

File chính: `auth/controller/AuthController.java`, `auth/service/AuthService.java`,
`auth/dto/AuthRequests.java`, `auth/validation/ValidPassword.java`, `PasswordValidator.java`.

#### 4.2. Gửi/gửi lại OTP và SMTP

1. Kiểm tra OTP secret/config, giới hạn 30 request/IP/giờ và 5 request/email/giờ.
2. Khóa Account. Chỉ PENDING_VERIFICATION chưa có emailVerifiedAt được gửi.
   Email không tồn tại, ACTIVE, INACTIVE hoặc trong cooldown nhận cùng response 202 nhưng
   không gửi mail. Request bị bỏ qua vẫn tiêu thụ giới hạn theo giờ.
3. Sinh OTP 6 chữ số bằng SecureRandom, lưu HMAC-SHA256 gắn email; không lưu plaintext.
   Mặc định TTL 10 phút, cooldown 60 giây; gửi lại thay mã cũ và reset bộ đếm sai của mã.
4. Commit OTP trước khi `EmailService` gửi mail qua `JavaMailSender`.
   Gửi đồng bộ trong HTTP request, chưa có queue, outbox, async hay retry tự động.
5. SMTP Gmail dùng port 587, STARTTLS, authentication, timeout kết nối/đọc/ghi 5 giây.
6. Gửi thất bại trả 503 EMAIL_SERVICE_UNAVAILABLE. Account, OTP, thời điểm gửi và ngân sách
   request đã ghi vẫn được giữ; sửa cấu hình, chờ cooldown rồi gửi lại, không đăng ký lại.

File chính: `auth/service/EmailVerificationService.java`, `EmailService.java`,
`RateLimitService.java`, các entity/repository EmailVerification và AuthRateLimit.

#### 4.3. Xác minh OTP

1. Nhận email và OTP dạng chuỗi đúng 6 chữ số, giữ số 0 đầu.
2. Giới hạn 50 request/IP/giờ và 10 request/email/giờ; khóa Account trong transaction.
3. Kiểm tra PENDING_VERIFICATION, mã tồn tại, còn hạn, chưa dùng và chưa sai 5 lần.
4. So sánh hash constant-time. Sai: lưu tăng failedAttempts rồi mới trả lỗi.
5. Đúng: lưu consumedAt và emailVerifiedAt, chuyển ACTIVE trong cùng transaction.
6. Trả thông báo 200; không tạo JWT/cookie. Mã đã dùng không xác minh lại được.
   Gửi lại không reset giới hạn xác minh theo giờ.

#### 4.4. Google login và liên kết

1. Client lấy ID token bằng Google SDK rồi POST JSON; backend không có redirect/callback OAuth.
2. `GoogleTokenVerifier` kiểm tra RS256 bằng Google JWKS, issuer, audience allowlist,
   expiry/issued-at, sub, email và signed email_verified=true. Không tin cờ xác minh từ FE.
3. Tra identity bằng GOOGLE + sub, không dùng email làm khóa danh tính.
4. Identity đã liên kết: Account phải ACTIVE đã xác minh mới cấp phiên.
5. Identity mới, email mới: tạo Account ACTIVE không có password, lưu emailVerifiedAt và
   identity, cấp phiên trong transaction; trả 200, không gọi SMTP.
6. Email trùng Account cũ chưa liên kết: 409 GOOGLE_LINK_REQUIRED. Không tự liên kết,
   không kích hoạt pending/inactive bằng email Google.
7. Liên kết: xác minh Account cũ nếu cần -> login -> Bearer + currentPassword + ID token.
   Email phải trùng; sub không thuộc Account khác; mỗi Account một Google identity.
   Liên kết cùng identity có tính idempotent. Không sửa profile hay cấp phiên mới.
8. Google-only Account cũ còn PENDING_VERIFICATION từ phiên bản trước vẫn cần OTP rồi
   Google login lại; không tự nâng trạng thái trong nhánh identity đã tồn tại.

Google login: 60 request/IP/giờ. Link: 30/IP/giờ và 5/Account/15 phút.
Chưa có password recovery hoặc đặt mật khẩu lần đầu cho Google-only Account.

#### 4.5. JWT, refresh và logout

- JWT HSMIBot HS256: access TTL 15 phút, issuer hsmibot, sub=accountId, không có role.
- Refresh token ngẫu nhiên 32 byte, database chỉ giữ SHA-256 hash; family theo phiên,
  gắn loại client WEB/MOBILE. Hạn 7 ngày tuyệt đối từ đầu phiên, không sliding expiry.
- Refresh khóa Account/token, kiểm tra hạn, loại client và eligibility, thu hồi token cũ,
  tạo token mới cùng family và cùng hạn tuyệt đối, cấp access JWT mới.
- Reuse token đã thu hồi: thu hồi cả family và commit dù trả 401. Client phải tuần tự hóa
  refresh; hai request đồng thời có thể khiến phiên vừa xoay bị thu hồi.
- Logout thu hồi family và xóa cookie Web; cho phép dọn phiên cả khi Account mất eligibility.
- Logout-all thu hồi mọi refresh token; đổi password cũng thu hồi mọi refresh token.
- Không blacklist access JWT: logout/password change không tự vô hiệu hóa JWT cũ trước hạn.
  Filter đọc Account từ DB nên INACTIVE/PENDING_VERIFICATION bị chặn dù JWT chưa hết hạn.

#### 4.6. Web/Mobile, security và profile

- Web mặc định: access trong JSON, refresh trong cookie hsmibot_refresh HttpOnly, path
  `/api/auth`, Secure/SameSite theo env; JSON refreshToken=null. Swagger dùng Web,
  body `{}` khi Refresh/Logout; Authorize chỉ dán access token, không thêm Bearer.
- Native mobile: X-Client-Type=mobile, token trong JSON; không gửi Origin/Cookie.
  Header chỉ chọn transport, không xác thực hay cấp quyền.
- Request: CORS -> BrowserAuthFilter tại endpoint liên quan -> Bearer JWT ->
  AccountEligibilityFilter -> route authorization -> controller/service/repository.
- CORS allowlist cụ thể, credentials=true. Spring session stateless; refresh/rate limit
  vẫn có state trong database. Các route chưa được cho phép bị denyAll.
- GET me không trả password hash/role. PUT chỉ thay fullName/phone/avatarUrl;
  phone/avatarUrl thiếu hoặc null sẽ xóa giá trị. Không sửa email/status qua profile.
- Đổi password cần mật khẩu hiện tại, hash mới, thu hồi refresh sessions và xóa cookie.
  Google-only trả PASSWORD_NOT_SET. Chưa có upload avatar, đổi email hoặc 2FA.
- Thành công dùng envelope data; lỗi có code/message/fieldErrors khi áp dụng.
  INACTIVE trả ACCOUNT_INACTIVE, pending trả EMAIL_NOT_VERIFIED; không còn ACCOUNT_SUSPENDED.

### 5. Database và migration

- PostgreSQL + Flyway; Hibernate ddl-auto=validate. `.env` được import theo đường dẫn
  tương đối với thư mục chạy app; sửa env cần khởi động lại. Không coi .env.example là cấu hình thật.
- V1: baseline schema nghiệp vụ. V2: chuẩn hóa/unique email và refresh_token.
- V3: email_verified_at, cho phép password null, account_identity, email_verification,
  auth_rate_limit; yêu cầu xác minh tài khoản cũ và thu hồi refresh cũ.
- V4: preflight dữ liệu; verified ACTIVE giữ nguyên, unverified ACTIVE ->
  PENDING_VERIFICATION, SUSPENDED -> INACTIVE. Giữ nguyên lịch sử xác minh.
  CHECK giới hạn ba trạng thái và nhất quán với emailVerifiedAt; lỗi dữ liệu bất thường
  làm migration thất bại transactionally thay vì âm thầm sửa/xóa Account.
- Không sửa V1/V2/V3 đã áp dụng để tránh checksum mismatch; dùng migration mới.
- Không tự baseline lại DB đã có migration history. Backup/kiểm tra DB đích trước migration.
- V4 đã được kiểm thử trong schema PostgreSQL riêng; chưa xác minh migration history
  hiện tại của schema dữ liệu thật. Startup sẽ áp dụng migration còn thiếu.

### 6. Module nghiệp vụ ngoài Auth

| Module | Mô hình hiện có | Luồng chưa triển khai |
| --- | --- | --- |
| Nhà | Đã có API tạo nhà/OWNER, thành viên, lời mời, phân quyền, AwayMode/threshold | Chuyển OWNER/xóa nhà; danh mục cảm biến chờ xác nhận phần cứng |
| Robot | Robot, Telemetry | Pair/claim robot, trạng thái online, nhận telemetry và gửi lệnh |
| Mapping | Đã có import, metadata/PNG, CRUD Zone/Endpoint/Group và export | Agent tự upload/reload, realtime/ROS và thay Map |
| Workflow | CRUD/version/lifecycle Workflow Definition, Task/Step ordering, contract JSONB và validation NAVIGATE theo Map | Mission executor, runtime context, retry và Robot Agent |
| Schedule | Schedule | Cron engine, liên kết vận hành với workflow, kích hoạt nhiệm vụ |
| Mission | Mission, MissionTask, MissionStep, MissionEvent | Tạo/chạy/hủy nhiệm vụ, tiến độ, retry, kết quả từ ROS |
| Cảnh báo/media | MissionEvent, Media, Alert, AlertRecipient | Nhận sự kiện, lưu media, phân phối thông báo theo HouseMember |
| Face | Đã có API profile, upload/download riêng tư, kích hoạt và dọn ảnh | AI nhận diện/embedding và đồng bộ robot |

Ngoài House/Face/Mapping, các nhóm nghiệp vụ còn lại chưa có API/service thực thi hoặc bridge ROS.
Có trường cron/status/threshold không đồng nghĩa có scheduler, state machine hay detector chạy.

### 7. Các luồng frontend — đang mô phỏng

- Entry `web/src/App.tsx`: đọc hsmibot_user từ localStorage; nếu không có thì tự tạo admin
  demo và vào portal. Logout chỉ xóa state/storage, reload có thể lại vào bằng user demo.
- Login email/password, Google/Apple và Face ID dùng timer/mock, không xác thực backend/SDK.
  Có logic suy đoán member từ email; không được dùng làm authorization thật.
- Register: thông tin cá nhân -> serial/QR robot -> handshake mô phỏng -> vào portal;
  chưa khớp BE chỉ tạo Account chờ OTP. ForgotPassword/OTP/reset trong UI cũng mô phỏng.
- AppLayout: tab qua hash/localStorage, dữ liệu dashboard/telemetry/incidents mẫu;
  nhãn ROS/cloud connected không chứng minh kết nối thật.
- Dashboard: dừng, về dock, dispatch chỉ cập nhật state/timer.
- SLAM Studio/Navigation: bản đồ mẫu/localStorage, chỉnh lớp hiển thị và Endpoint, path calculation
  và robot icon tuần tra bằng timer; không gọi SLAM/Nav2 hoặc publish ROS.
- Workflow service: template mặc định + custom CRUD localStorage, không gọi HTTP.
  createMission chỉ tạo object mô phỏng; orchestrator/simulation cập nhật bước bằng timer.
- Patrol scheduler: lưu lịch/history phía trình duyệt; chưa có lịch chạy trên backend/robot.
- Camera/Teleop/Voice: PTZ/di chuyển/snapshot/record/voice/chat mô phỏng state hoặc keyword;
  chưa có video stream, ghi âm/ASR và lệnh robot thật.
- Face/Fire/Incidents/Telemetry: dataset mẫu, enrollment/threshold/resolve state;
  CSV có thể xuất file thật nhưng dữ liệu đầu vào là demo, không phải sự kiện robot.
- Settings/Profile: sửa state/localStorage; UI đổi email/2FA chưa có API backend tương ứng.
- i18n Việt/Anh và lưu lựa chọn ngôn ngữ là chức năng UI đã có.
- Không thấy fetch/axios/WebSocket/roslib client kết nối backend/robot trong source hiện tại.
  FE UserProfile còn role toàn cục, chưa có lựa chọn House/membership như thiết kế BE.

### 8. Các luồng ROS — độc lập, chưa tích hợp BE/FE

- `start_hsmibot.sh`: kiểm tra alias thiết bị LiDAR/board/Arduino, start Docker, chuẩn bị
  thiết bị trong container; không tự launch toàn bộ ROS.
- Bringup: controller, camera, LiDAR, joystick/init pose/start_app, rosbridge WebSocket,
  web_video_server. Khả năng bridge/stream đã có nhưng FE/BE chưa sử dụng.
- Di chuyển: keyboard/joystick/node -> Twist trên cmd_vel hoặc controller/cmd_vel ->
  tính tốc độ bánh -> ros_robot_controller/set_motor -> serial driver -> board motor.
- Odometry publisher tích phân vận tốc lệnh, không có encoder feedback trực tiếp trong
  node đó; cập nhật vị trí chưa tích phân vy. Controller launch có IMU filter/EKF;
  không mặc định mọi nguồn odometry hoặc driver đều đang chạy trên robot.
- SLAM: launch cảm biến/controller/TF và slam_toolbox; lưu map YAML/PGM ở filesystem ROS.
  Map saver hiện có tên map cố định; chưa đồng bộ RobotMap/PostgreSQL.
- Navigation: launch Nav2 với map/config; navigation_controller nhận mục tiêu, dùng
  BasicNavigator.goToPose, theo dõi kết quả/timeout và phát reach_goal. Chưa nối Mission BE.
- Giọng nói/AI: microphone/wake word -> ASR -> agent_process -> LLM/VLLM -> node hành động
  và TTS -> lệnh ROS. Phải launch/config đúng mode; không phải chat mock trên Web.
- Một số node function_call/vllm_navigation dùng eval với kết quả AI; cần xem xét an toàn
  trước khi mở điều khiển từ bên ngoài hoặc vận hành trên phần cứng.
- Có app/example tracking, line following, tránh vật cản, gesture và driver camera/depth;
  không coi mọi demo là nghiệp vụ patrol/fire/face của HSMIBot đã hoàn thành.
- Chưa chạy kiểm thử phần cứng hoặc xác nhận các launch end-to-end trong các lượt làm việc này.

### 9. Kiểm thử, lỗi đang biết và tiến độ tích hợp

- Lần chạy gần nhất ngày 2026-10-11: **68 test pass, 0 failure/error/skip**, gồm H2,
  PostgreSQL Auth/Identity trong schema riêng, migration V1-V4 và OpenAPI JSON/YAML.
  Báo cáo tại target/surefire-reports; không coi test mock là chứng minh Gmail/Google live hoạt động.
- Test bao phủ register/pending/verify, BCrypt, JWT, refresh/reuse/concurrency, logout,
  profile/password, INACTIVE, Google mới không OTP, linking an toàn, pending Google cũ,
  OTP expiry/resend/rate limit/SMTP failure và chuyển dữ liệu legacy.
- Schema auth_test_* của test được tạo/dọn riêng; không migrate public hay xóa Account thật.
- Chẩn đoán SMTP ngày 2026-10-11: dùng cấu hình .env kiểm tra connect/auth, **không gửi mail**;
  Gmail trả 535 Authentication Failed. MAIL_PASSWORD không khớp độ dài App Password sau khi
  bỏ khoảng trắng. Cần cấu hình App Password hợp lệ rồi restart và kiểm tra lại.
  Đây là kết quả tại thời điểm chẩn đoán, chưa xác nhận đã được người dùng sửa.
- EmailService đang chuyển MailException thành lỗi 503 chung, chưa giữ/log nguyên nhân SMTP.
- Chưa xác nhận gửi/nhận OTP live thành công hoặc Google SDK/login live; không ghi đã hoàn tất.
- Không sửa frontend, credentials hoặc dữ liệu thật trong đợt thay đổi vòng đời Account.

Thứ tự tích hợp đề xuất (chưa phải việc đã được triển khai hoặc tự động được phép thực hiện):

1. Hoàn tất cấu hình SMTP và xác nhận gửi/nhận OTP thật.
2. Nối FE Auth/Profile với API, thêm Google SDK, bỏ auto-login demo và role suy đoán.
3. House/HouseMember đã có backend; tích hợp giao diện và kiểm thử với người dùng.
4. Pair robot, kênh lệnh/telemetry/video và kiểm soát quyền/kết nối.
5. Mapping REST đã có; FE và đồng bộ ROS chưa triển khai.
6. Workflow/Schedule/Mission APIs, executor ROS và phản hồi tiến độ.
7. Events/Media/Alerts/Face và các luồng cảnh báo theo thành viên nhà.
8. Kiểm thử end-to-end với Web/Mobile, database và phần cứng; kiểm tra an toàn vận hành.

Luồng mục tiêu cuối cùng **chưa hoàn thành**:
đăng nhập -> chọn House -> kiểm tra membership -> chọn robot/map/workflow -> tạo Mission ->
robot thực thi -> BE lưu telemetry/events/media -> cảnh báo tới đúng thành viên -> FE hiển thị.

### 10. House/Face phase triển khai ngày 2026-10-12

Phạm vi backend đã bổ sung 28 operation (tổng 40 cùng Auth), xem bảng API đầy đủ trong README.
Giữ /api/houses convention, Account không có role; không thay FE/Auth transport.

- HouseService: tạo House + OWNER + AwayMode tắt cùng transaction; list nhà của tôi,
  chi tiết/cập nhật nhà, roster, tạo người không Account, rename, leave/remove.
  HOUSE_MEMBER dùng OWNER/MEMBER, ACTIVE/LEFT/REMOVED và display_name.
  Account duy nhất trong nhà kể cả lịch sử; rejoin khôi phục membership cũ.
- HouseAccess: khóa House trong transaction trước kiểm tra/mutation, kiểm tra Account,
  membership ACTIVE và quan hệ resource đúng nhà. OWNER mọi FaceProfile; MEMBER chỉ bản thân.
- InvitationService: tạo lời mời gắn email, target account-less MEMBER tùy chọn, hạn 7 ngày;
  danh sách OWNER hoặc recipient, accept/reject/revoke/resend-email.
  Link đúng target giữ face/ảnh; không link bằng tên/nhận diện và không cấp OWNER qua invite.
  Lời mời commit trước SMTP; tạo trả 201 với emailDeliveryStatus=FAILED nếu SMTP lỗi;
  resend lỗi trả 503. Không gia hạn khi resend. SENT chỉ nghĩa SMTP chấp nhận.
  Cooldown 60s, 5/lời mời/giờ, 30/OWNER/giờ; không gửi mail thật trong test.
- AwayMode: một cấu hình hiện hành, giờ cùng null hoặc cùng có và khác nhau, qua đêm,
  timezone hợp lệ. Chỉ cấu hình, không scheduler/robot commands.
- SensorCatalog: danh mục mặc định rỗng; phải cấu hình unit/sensorType/minimum/maximum
  từ phần cứng xác nhận. PUT chưa cấu hình trả 409; không tự đặt ngưỡng hoặc smoke ppm.
- FaceService: profile duy nhất/member, PENDING/ACTIVE/INACTIVE. ACTIVE cần membership
  hoạt động và ít nhất một ảnh. Leave/remove đặt INACTIVE + requiresOwnerActivation=true,
  thu hồi invitation target; rejoin không bật face. OWNER phải xác nhận lại.
- Ảnh: multipart file JPEG/PNG thật, <=5.242.880 byte, <=25 triệu pixel, <=5 AVAILABLE ảnh.
  Re-encode bỏ metadata; không xác minh có khuôn mặt bằng AI. Key UUID backend sinh,
  không trả storage key, URL public hoặc embedding. JWT/resource-scope kiểm tra khi tải.
- PrivateFaceStorage dùng FACE_STORAGE_ROOT riêng tư, default ./var/private-faces, không
  static serving và không Git. Triển khai filesystem hiện tại dành cho một backend instance;
  scale nhiều instance cần thiết kế storage/cleanup phối hợp, không mặc định đã hỗ trợ.
- DELETE ảnh trả 202, đánh dấu DELETING và tạo file_cleanup_job trong transaction.
  Chặn tải ngay, xóa ảnh cuối làm profile INACTIVE. Worker mỗi 60s dọn file/metadata,
  retry lỗi và quét file mồ côi/staging sau grace 24h; rollback upload cố gắng dọn file ngay.
  FACE_CLEANUP_ENABLED=false dùng trong test; không vô hiệu hóa worker lâu dài khi deploy.
- V5: preflight House/member, enum/check/unique, deferred trigger đúng một OWNER,
  HouseInvitation. V6: một AwayMode/nhà, cấu hình legacy tắt khi thiếu, threshold unique.
  V7: FaceImage/cleanup; giữ cột URL/embedding legacy, đưa profile legacy về INACTIVE
  cần OWNER xác nhận thay vì tin URL cũ là ảnh riêng tư đã kiểm tra.
- Không có xóa hẳn nhà/profile, chuyển OWNER, AI, đồng bộ embedding hoặc lệnh ROS.
  Vô hiệu hóa BE chưa làm robot xóa dữ liệu đã đồng bộ.
- Test House chạy H2 và PostgreSQL schema riêng, gồm quyền, concurrency accept/upload,
  rollback House/metadata, retry delete, orphan scan và migration/OWNER constraints.
  Bộ test ngày 2026-10-12: 110 test pass, 0 failure/error/skip, gồm OpenAPI JSON/YAML.
  Báo cáo tại target/surefire-reports; mục 9 là kết quả Auth lịch sử 2026-10-11.
  Không sửa .env, migrate dữ liệu thật, gửi SMTP live hoặc khẳng định phần cứng đã hoạt động.

### 11. Phase 4 Mapping rút gọn — 2026-10-14

- User đã thay thiết kế multi-map/revision/device upload bằng một Map/House cho một robot hiện tại.
  Giữ bản import gốc và cấu hình DB chỉnh sửa; không pairing, upload session, revision hoặc ACK.
- 21 operation dưới /api/houses/{houseId}/map; tổng 61 cùng Auth/House/Face.
  OWNER import/rename/CRUD/export; MEMBER chỉ xem. JWT + HouseAccess, không role Account.
- Import multipart một bước: mapName, pgmFile, mapYamlFile, endpointsYamlFile, zonesYamlFile.
  Đây là OWNER upload file robot đã xuất, không Agent tự upload. Lần hai 409 MAP_ALREADY_EXISTS.
- PGM P2/P5, 8/16-bit, <=25 MiB, <=25 triệu pixel; mỗi YAML <=64 KiB.
  Safe YAML, không mở đường dẫn/URL trong image, key/frame/map_id nhất quán.
  YAML rỗng dùng dictionary rỗng; thiếu file bị từ chối. Không suy luận Dock/Zone chức năng từ tên.
- File gốc bất biến trong MAP_STORAGE_ROOT riêng tư; PNG tạo từ raster grayscale.
  Map resolution/origin/yaw/dimensions không sửa tay; tọa độ mét/radian, lưu numeric(38,18).
  Không thay Robot.currentMap và không khẳng định robot đang dùng Map/config backend.
- endpointKey/zoneKey phân biệt hoa thường, duy nhất trong Map, PUT không đổi key.
- Zone type chuẩn hóa thành KEEP_OUT (cấm vào), SPEED (giới hạn tốc độ), NO_STOP (cấm dừng);
  Endpoint type thành WAYPOINT (điểm đường), CHARGER (điểm sạc), PARK (điểm đỗ/chờ).
  Type được lưu trong DB, trả qua API và giữ trong YAML export/import; V32 preflight không tự
  phân loại dữ liệu cũ thiếu hoặc sai type.
  Zone chỉ là polygon: tách biệt/tiếp giáp được phép; chung diện tích kể cả lồng nhau/trùng bị cấm.
  Convex chỉ bắt buộc khi wallFollowingEnabled, không tự bật WALL_FOLLOWING.
- Group thuộc Map, thứ tự theo endpointIds, không trùng/cross-map; transaction toàn bộ.
  Delete Group không xóa Endpoint; Endpoint trong Group và Zone bị Robot/MissionEvent tham chiếu
  được bảo vệ. Chưa có xóa hoặc thay thế Map.
- Export ZIP endpoints.yaml/zones.yaml từ DB hiện tại, không sửa bản import gốc; Group chưa export
  vì chưa có contract robot. Export không phải đồng bộ hoặc ACK.
- Rollback dọn bundle mới; orphan sweep UUID folder sau 24h, không dọn bundle được DB tham chiếu.
  MAP_CLEANUP_ENABLED=true mặc định, local storage một instance, không public/static serving.
- V8 preflight: nếu có dữ liệu Mapping legacy thì dừng để review/conversion riêng, không xóa/gộp
  hoặc tự sinh key/phỏng đoán liên kết. Migration/test chỉ chạy schema riêng; chưa migrate public.
- Không sửa FE/ROS/Robot Agent/.env hoặc chạy phần cứng. Chi tiết API và giới hạn xem README.
- Kiểm chứng: `mvn test -q` với PostgreSQL opt-in chạy 150 tests, 0 failures/errors/skipped.
  Bao gồm upload/rollback/orphan cleanup, hình học Zone, phân quyền, Swagger và ràng buộc V8;
  các schema PostgreSQL test tạm được dọn sau kiểm thử, không migrate schema ứng dụng thật.

### 12. Phase 5A Workflow Definition — 2026-10-15

- Workflow thuộc House; Account chỉ dùng cho `created_by_account_id`/`updated_by_account_id`.
  OWNER quản lý toàn bộ definition; MEMBER ACTIVE chỉ đọc version ACTIVE của House.
- Mỗi hàng Workflow là một version bất biến sau activation. Các version dùng chung UUID
  `workflow_key`; `version_no` tăng dần và `previous_workflow_id` giữ lineage. PostgreSQL có
  partial unique index để mỗi lineage chỉ có một ACTIVE.
- Lifecycle: DRAFT được sửa/xóa nếu chưa bị tham chiếu; ACTIVE, INACTIVE và ARCHIVED không sửa.
  Tạo version copy toàn bộ Task/Step và remap `stepId`; activate version mới khóa lineage và
  chuyển ACTIVE cũ sang INACTIVE trong cùng transaction.
- Task/Step chạy tuần tự theo `sequence_no`; tên có thể trùng. Reorder dùng endpoint riêng,
  yêu cầu đủ ID không trùng và cập nhật nguyên tử. `timeout_seconds`, retry count/delay là cột riêng.
- JSONB: Workflow `variable_contract`; Step `static_config`, `input_contract`, `output_mapping`.
  Backend giới hạn 32/16/32/16 KiB tương ứng, root object và schemaVersion 1 khi activate.
- Phase 5A chỉ hỗ trợ Step type NAVIGATE với MOVE_TO_POINT, PATROL_ZONE và DOCK. Contract API
  dùng `endpointKey`, `zoneKey`, `dockEndpointKey`; validate key ACTIVE trong Map READY của House,
  maxSpeed <= 0.20 m/s, pathPattern và capability WALL_FOLLOWING. Chưa gửi lệnh Robot Agent.
- V9 không sửa V1-V8 và cố ý fail-fast nếu có Workflow legacy vì schema hiện tại không có nguồn
  ánh xạ Workflow -> House đáng tin cậy. Không tự gán House, không xóa cột `version`/`param_in`/`param_out`.
- Bổ sung 19 operation (18 scoped theo House và một capability endpoint), đưa tổng backend lên 80.
  OpenAPI có operationId, security, success/error examples; test H2 bao phủ ownership, immutable
  version, active swap, deep copy ID, reorder và NAVIGATE validation. PostgreSQL opt-in kiểm tra
  V9 fail-fast và partial unique ACTIVE; chưa chạy trên database thật nếu biến PG_AUTH_TEST_URL vắng.
- Không có WorkflowContext, Mission API/executor, ROS connector, retry runtime hoặc Web/Mobile UI
  trong phase này. Phase 5C mới ánh xạ business key sang field snake_case của Robot Agent.

### Mapping API theo Map ID — 2026-10-18

- Giữ một Map/House; Zone, Endpoint và Group thuộc Map. Không đổi schema/Flyway.
- Chỉ discovery `GET /api/houses/{houseId}/map` và import
  `POST /api/houses/{houseId}/map/import` dùng House ID.
- Metadata GET/PUT, image, export, zones, endpoints và endpoint-groups dùng
  `/api/maps/{mapId}`. Đường dẫn tài nguyên theo House cũ và PUT Map theo House đã bỏ.
- Service tìm Map bằng mapId, khóa House của Map rồi kiểm tra membership ACTIVE/OWNER.
  Resource ID phải thuộc đúng Map; không suy ra Map từ House ID cho các thao tác này.
- MapView.imageUrl trỏ `/api/maps/{mapId}/image`; vẫn cần Bearer, không public/static.
- Snapshot Phase 4 ở trên là lịch sử; contract hiện tại xem mục này và README.


### Phase 1 — Ổn định Backend, 2026-10-18

Mục này cập nhật hiện trạng; các snapshot ở trên giữ lại theo lịch sử.

- Security cho phép `/api/missions/**` với Bearer; service vẫn kiểm tra Account/House/membership ACTIVE.
  OWNER/MEMBER có quyền Mission hiện có; chưa có executor hoặc điều khiển robot.
- GET Mission dựng DTO trong transaction để tương thích open-in-view=false. Timestamp phát sinh dùng UTC.
- Query Mission/Event dùng Specification, chỉ thêm filter có giá trị, tránh lỗi PostgreSQL với null timestamp.
- Event idempotency key của Mission khác trả 409 MISSION_EVENT_KEY_CONFLICT, không trả dữ liệu event khác.
  Gửi lại cùng Mission vẫn trả event cũ; giới hạn reason hủy là 500 ký tự.
- Giữ nguyên JSON runtime: detail/create/action/event có data; ba list Mission/history/event trả Page trực tiếp.
  Swagger có schema tương ứng, ẩn Principal/X-Account-Id và ghi rõ action hiện chỉ đổi trạng thái DB.
- V9 Workflow giữ nguyên; V9 Alert/Media chuyển thành V15, V16 bổ sung alert.updated_at.
  Không sửa nội dung V1–V14 còn lại. Clean build loại resource V9 cũ trong target/classes.
- DB_* có ưu tiên trên SUPABASE_DB_*; FLYWAY_ENABLED mặc định false, ddl-auto vẫn validate.
  Không bật Flyway tự động trên DB hiện tại chỉ vì test PostgreSQL qua.
- Audit DB cấu hình chỉ đọc ngày 2026-10-18: history Flyway rỗng; 400 cột nghiệp vụ khớp định nghĩa
  schema migration, thiếu riêng account.username legacy không được entity ánh xạ. Thiếu named CHECK
  ck_account_status/ck_account_verification_state; chưa chứng nhận mọi constraint tương đương.
  Cần backup/clone staging và reconciliation có kiểm thử trước baseline/rollout; không baseline V1/V16 tùy tiện.
- scripts/audit-schema.sql đọc inventory/history/constraint/index trong transaction read-only.
- Không thay .env, schema/history DB thật, FE/ROS hoặc phần cứng trong phase này.
- Nghiệm thu: clean test với PostgreSQL 18.6 localhost riêng: 193 tests, 0 failures/errors/skipped;
  gồm H2/unit và các suite PostgreSQL opt-in. Backend tạm tự migrate schema mới, validate thành công,
  HTTP/JWT Mission lifecycle/history/event/list và Swagger JSON/YAML qua; đã tắt app sau kiểm tra.
  Kết quả không chứng nhận rollout DB thật hoặc thực thi robot.


## Phân quyền hai cấp — 2026-10-18

- Thiết kế/triển khai: `docs/backend-authorization.md`, dựa trên ERD Conceptual/Logical người dùng cung cấp.
- Account cũ/đăng ký mới là USER; OWNER/MEMBER chỉ thuộc HouseMember. ADMIN độc lập, không có membership.
- Giữ House.owner_account_id đồng bộ với đúng một OWNER ACTIVE; chuyển quyền có xác thực lại và xác nhận người nhận.
- ADMIN chỉ API hệ thống; không đọc FaceProfile/media/camera hoặc điều khiển robot. Khôi phục OWNER cần ADMIN khác phê duyệt.
- MEMBER dùng chính sách House mặc định tắt cho history/media/live; Mission qua Binding được phép, chỉ điều khiển Mission tự tạo.
- Workflow thư viện dùng bảng Definition/Version/Binding bổ sung; Binding materialize Workflow/Task/Step theo logical cũ.
- Mission giữ workflow_id, thêm binding_id và execution_snapshot; dữ liệu cũ không tự đưa lên thư viện chung.
- V17/V18 chỉ bổ sung schema, không tự chạy trên DB đang sử dụng. Chạy preflight và backup trước rollout.
- Bootstrap/cấp/thu hồi ADMIN chỉ bằng AdminTool nội bộ; không hardcode secret hoặc mở API đăng ký ADMIN.
- Luồng mới và cũ vẫn chưa kết nối robot thật; không mô tả cancel DB là xác nhận robot đã dừng.

## Workflow Backend execution phase 1 — 2026-10-18

- Baseline and limits: `docs/workflow-execution.md`, GFA 2026-10-16. Backend only.
- Retain Definition/Version/Binding; runtime supports only NAVIGATE/MOVE_TO_POINT.
  Catalog lists six types/twelve actions but does not imply runtime/robot support.
- Bound Mission admission validates all enabled steps and local adapter availability,
  reserves robot transactionally, snapshots config and creates runtime Task/Step.
  No adapter returns 503; no production simulation. Legacy unbound Mission cannot start.
- Executor sends via RobotExecutionPort outside DB transactions. Reservation and
  dispatch journal persist; no blind retry, no queue, no forced release endpoint.
- Timeout/restart/ambiguous delivery means RECONCILING and retains robot. Cancel
  acceptance means CANCEL_REQUESTED, not terminal; physical result determines outcome.
  Pause/resume return unsupported. DB history is not physical confirmation.
- Context RAM is reconstructed from persisted step input/output; no context table.
  Nonempty variable/input/output mappings and navigation retries are rejected in v1.
- V19 is additive and not applied to application DB by this work. Flyway remains
  opt-in. Dedicated PostgreSQL schemas test constraints and concurrency.
- Recovery startup assumes one executor instance. No real Gateway/ROS/FE or hardware
  changes; NOTIFY/CONDITION/other handlers await subsequent Backend phases.
- Verification for this phase: full BE regression with dedicated PostgreSQL 18.6
  test cluster passed 293 tests; final seven affected suites rerun passed 86 tests
  (overlapping counts), no failures/errors/skips. Temporary cluster stopped.
  Application DB and `.env` unchanged; hardware E2E remains unverified.

### Quyết định admin ngày 2026-10-21

Một ADMIN duy nhất, tự khởi tạo từ HSMIBOT_ADMIN_EMAIL/HSMIBOT_ADMIN_PASSWORD.
Cấu hình phải khớp dữ liệu đã tạo, không cập nhật mật khẩu khi restart. V34 giới hạn
một ADMIN; CLI cấp/thu hồi admin vô hiệu hóa. Admin chỉ đăng nhập WEB bằng password,
không đổi password qua API hoặc liên kết Google. Phân quyền mới chờ người dùng;
khôi phục House cần hai admin đang bị chặn bởi quyết định này.

Cập nhật theo yêu cầu người dùng: bỏ độ dài tối thiểu mật khẩu admin; vẫn bắt buộc
không trống và tối đa 72 byte UTF-8 theo BCrypt. Không đổi validation mật khẩu USER.

## Backend MQTT first slice — 2026-10-24

- Base source `origin/main` 4d3d3d9; dùng WorkflowRun/TaskRun/StepRun, không nối Mission executor.
- MQTT 5 TLS opt-in `MQTT_ENABLED=false` mặc định. Một robot wire ID `hsmibot` ánh xạ
  `MQTT_ROBOT_DATABASE_ID`; chỉ một CONDITION/WAIT `duration_seconds=1` trong mỗi definition mới.
- V38 chỉ thêm gateway_command.transport HTTP/MQTT và index/CHECK. Queue hiện có là durable outbox;
  publish sau commit, retry cùng commandId/expiry. Robot phải lưu dedupe/cache result bền vững.
- MQTT command không ra HTTP polling/HTTP ACK hoặc backend WAIT, kể cả khi tắt MQTT sau đó.
  Receipt không hoàn tất step; StepResult cập nhật state machine/graph/context/history cùng transaction.
  RESULT_ACK và inbound PUBACK sau commit; payload xung đột không ghi đè kết quả.
- Expired chưa gửi -> CANCELED; đã dispatch -> RECONCILING, không tự gửi lệnh mới.
  Reconnect giữ broker session, tạo MQTT client mới và phục hồi queue từ DB.
- Bổ sung matcher JWT cho API WorkflowRun hiện có; create kiểm tra Workflow và robot cùng House.
  Broker TLS/credentials và ACL từng principal là trust boundary, không dùng Account JWT trên MQTT.
- Definition editor hiện vẫn validate NAVIGATE; fixture SQL riêng chỉ tạo definition trên staging cô lập,
  không tạo/sửa WorkflowRun/StepRun/result và không thuộc Flyway. Chi tiết: docs/mqtt-transport.md.
- Main có hai file V34 và yêu cầu reconciliation lịch sử/schema cũ; không sửa migration đã có,
  không migrate DB ứng dụng, không khởi chạy staging hoặc thay .env/FE/ROS/phần cứng trong task này.
- Test bổ sung: MQTT 5/TLS loopback bằng Paho thật + JWT HTTP tạo run mới tới SUCCEEDED,
  reconnect/delayed result, duplicate/concurrency, expiry/schema/auth, commit failure/no ACK,
  full application restart với H2 file, outbox retry và chống double execution qua legacy transport.
  Đây là nghiệm thu tự động cô lập; chưa nghiệm thu broker staging/robot thật hoặc migration chain PostgreSQL.
- Kiểm chứng cuối: `mvn -q clean verify` đạt 205 test thực thi, 0 failure/error; 150 test PostgreSQL
  opt-in skip do không cấu hình PG_AUTH_TEST_URL. 22 test MQTT pass; OpenAPI JSON/YAML/UI pass.
  Test House/Mapping dùng temp path canonical để tương thích macOS, không nới kiểm tra storage runtime.

## C4.1 MQTT contract / Flyway V34 — 2026-10-24

- Audit Git: V34 admin từ 9442893 (2026-10-21); seed trùng V34 từ e75dbd3 (2026-10-23),
  merge 4d3d3d9. Tên seed Flow 1 nhưng chứa chín definition/version DRAFT, chỉ phụ thuộc bảng V30.
- Audit read-only local PostgreSQL 16.15: hsmibot_staging đã áp dụng V34 single_system_admin
  checksum 2022882591, V35 robot_realtime_g1, V36 staging_wait_attempt_authorization.
  Không sửa DB/history WSS/G4; fingerprint history trước/sau giống nhau. Không biết history môi trường khác.
- Giữ nguyên byte V34 admin và V35–V38 trên branch MQTT. Chuyển seed nguyên byte thành V39;
  các migration V35–V38 không cần seed chạy trước. DB đã áp dụng seed dưới V34 phải dừng để chọn
  DB mới hoặc kế hoạch compatibility riêng; không rename/repair lịch sử đã áp dụng.
- DB WSS/G4 có V35/V36 khác branch MQTT nên không phải đích nâng cấp. Tạo DB riêng
  hsmibot_mqtt_integration_c41 + owner không superuser, không tạo Account/House/Robot/run.
  Config kết nối chỉ trong /private/tmp/hsmibot-mqtt-c41/db.env, không Git.
- Raw bootstrap vẫn lỗi lịch sử V18 thiếu media.alert_id. Test chứng minh lỗi; DB MQTT mới dùng
  helper PostgresMigrationCompatibility hiện có: V1–V17 -> thêm cột rõ ràng -> V18–V39, Flyway validate pass.
  Không sửa V18 hay history. Bootstrap tự chạy từ DB hoàn toàn rỗng vẫn cần kế hoạch review riêng.
- Canonical schema giữ docs/mqtt-v1.schema.json; handoff Robot: docs/robot-gateway-mqtt-v1.md;
  audit/migration gates: docs/flyway-v34-c41.md; broker template không đặc quyền: deploy/mqtt/.
  MQTT mặc định tắt; TLS/credentials/ACL riêng, một principal Backend được publish command và một laptop
  giữ credential tại một thời điểm. Username-derived session chỉ là guard, không dùng client ID để cấp quyền.
- Không sửa Java transport/state machine hoặc thêm fleet. Không start live Backend staging, container,
  broker, ROS hay phần cứng. Chỉ dùng PostgreSQL server đã chạy cho audit read-only và DB MQTT mới.
- Kiểm chứng: offline `mvn -q clean verify` 213 pass, 0 failure/error, 154 skip. Bốn test PostgreSQL C4.1
  chạy riêng thực tế 4 pass, 0 skip (nằm trong 154 skip của lượt offline); 150 test PG cũ chưa chạy.
  Schema test phụ được giữ trong DB MQTT, không DROP để cleanup. OpenAPI JSON/YAML/UI và MQTT C4 regression pass.

## C7 Backend MQTT E2E readiness — 2026-10-24

- Thêm harness test-only `scripts/c7.py` và `src/test/java/com/hsmibot/c7`, tái dùng Spring Boot,
  HTTP WorkflowRun API, Paho/outbox/inbox/state machine C4; không sửa production transport hay MQTT v1.
- Pin DB `hsmibot_mqtt_integration_c41` tại 127.0.0.1:55432, owner không superuser;
  kiểm tra identity/checksum V1–V39, Hibernate validate, runtime Flyway tắt. Không truy cập DB WSS/G4.
- Offline 36 test pass; PostgreSQL thực chạy 6 test pass, 0 failure/error/skip cho các test được chọn.
  Bao gồm schema validation và fixture rollback; ba regression C4.1 dùng schema riêng được giữ lại.
  Không chạy lại bootstrap public đã chuẩn bị hoặc toàn bộ 150 test PostgreSQL lịch sử.
- Operator đã xác nhận độc quyền principal hsmibot-backend-active cho C7. Live vẫn NO-GO:
  chưa có raw client password, Mac CA/truststore xác minh hoặc standalone Mock Robot sẵn sàng.
  Artifact-only preflight dừng MISSING_PRIVATE_FILE; không start live Backend/workflow/MQTT/ROS/hardware.
- Hướng dẫn Mac, private artifact formats, API create/start, evidence commit-before-ACK và stop/rollback:
  `docs/c7-mqtt-e2e.md`. Private config `/private/tmp/hsmibot-c7/c7.json`; không ghi secret vào Git.

## C7-UNBLOCK phased orchestration — 2026-10-24

- Harness test-only tạo fixture qua HouseService/WorkflowService và repository hiện có rồi dùng API
  runtime tạo đúng một run QUEUED; export ID thật, expiry/sessionId trong dispatch.json trước khi chờ Mock.
  Chỉ start sau CONNACK thành công và SUBACK QoS 1 cho commands/result-acks; SESSION_CLAIMED không đủ.
  Observer chặn publish command trước gate; timeout/failure/SIGTERM cancel bằng state machine hiện có.
  MQTT-disabled `cancel` xử lý interrupted attempt, giữ marker/evidence; không tự retry run cũ.
- Audit: không có API provision Robot; account cần fixture xác minh riêng. Workflow definition activation
  vẫn chỉ NAVIGATE/Map READY và DTO không có paramIn. Dùng Account/Robot repository test-only, HouseService,
  WorkflowService tạo DRAFT WAIT rồi TaskStepRepository đặt legacy input. Không tạo Map giả hay ACTIVE giả,
  không nới validation production; runtime API hiện có chấp nhận definition DRAFT.
- Python observer dành riêng test import Mock b86a42b/C5 transport và dùng cùng một MQTT client;
  ghi actual callback/wire metadata vào JSONL và readiness snapshot riêng. Không sửa repo Robot/C5/ROS.
  Adapter kiểm tra đủ actual events/IDs/payload/timestamp/elapsed/ACK, atomically publish summary,
  giữ nguyên JSONL gốc và hash; không tự tạo success/ACK hoặc nhận log không có SUBACK evidence.
- Kiểm chứng: 46 Java offline + 13 Python pass; 9 PostgreSQL test thực chạy pass; 0 failure/error/skip.
  PG orchestration dùng schema mqtt_c7_* riêng được giữ lại, không tạo runtime row trong public;
  broader 150 PG test lịch sử và public bootstrap không chạy lại. Production migrations/transport/schema v1 nguyên vẹn.
- CA Mac/truststore đã xác minh; Pi host key verified trước read-only SSH public runbook/source.
  Live vẫn NO-GO khi chưa provision Backend password/stage observer/confirm coordinated principals và clocks.
  Không start live Backend, Mock, MQTT Gateway, ROS, broker/container hoặc hardware; không truy cập DB WSS/G4.

## C7 final unblock / Robot 4caef9c — 2026-10-24

- Xác minh read-only SSH public source/runbook khớp commit Robot 4caef9c. Readiness bắt buộc actual
  SUBSCRIPTIONS_READY với ba ID đã commit, broker/port, epoch >0, qos=1 và đúng hai topic commands/result-acks;
  đối chiếu callback cùng epoch và giữ sourceEvent nguyên dạng. SESSION_CLAIMED hay callback SUBACK riêng không đủ.
- Activation production đúng là chỉ NAVIGATE, nhưng không chặn DRAFT tại C4 runtime/outbox. Regression mới
  chứng minh DRAFT WAIT qua API create/start -> production MqttOutbox -> MqttInbound -> DB SUCCEEDED -> ACCEPTED,
  kiểm tra commit bằng connection riêng trước publish và đúng một command duration_seconds integer 1.
  Không gọi activate, đổi ACTIVE giả hoặc mở rộng production activation; fixture C7 hiện có là đủ.
- Gate còn kiểm tra thời điểm SESSION_CLAIMED cho bounded session 60s; phải còn >10s lúc start. Publish bị chặn
  trước session deadline/command expiry 2s và lỗi publication được latch để cancel ngay, không replay sau timeout.
- Kiểm chứng cuối: 54 Java offline (gồm 5 NAVIGATE definition regression) + 16 Python pass;
  10 PostgreSQL test thực chạy pass trong schema riêng, 0 failure/error/skip. Không chạy broader historical PG suite
  hay public bootstrap. Public C41 giữ 39 migration; không tạo fixture/run live trong public.
- Live chưa chạy; cần Backend password, stage observer mới kèm c7_evidence.py trên Pi chạy Mock 4caef9c,
  Robot credential/venv, clock sync và coordinated authorization. Giữ CA/truststore/config private ngoài Git.
  MQTT v1, toàn bộ production source/migration và legacy WSS/G4 không đổi.

## C8-BE-HANDOFF-PREP — 2026-10-26

- Bổ sung harness test-only C8 dùng lại C7Fixtures và production WorkflowRunService/MQTT outbox/inbox;
  ID do Backend tạo, run scope mới, chỉ CONDITION/WAIT duration_seconds là integer 1.
  Guard giới hạn đúng một command/prepare/publication, giữ duplicate inbox và commit trước RESULT_ACK;
  readiness/result timeout, cancellation, private consumed marker/scope và helper advisory lock cùng C7.
- `python3 -B scripts/c8.py offline` chỉ chạy test in-process/H2, Maven offline và không import .env.
  Không chạy PostgreSQL/migration, live Backend/broker/Gateway/ROS, SSH hoặc phần cứng; không sửa C7 evidence.
- C8-LIVE vẫn NO_GO: source Robot chuẩn ở Pi commit d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3,
  không phải ../HSMIBot. Chưa có export native readiness/ownership/handoff/result/cleanup contract trên Mac.
  Không đoán schema/CLI hoặc dùng Mock evidence thay ROS. `check/run/cancel/fenced` C8 đều fail-closed.
- Cần export source không nhạy cảm và hoàn tất binding/launcher/recovery trước live; danh sách file,
  gates/evidence/thứ tự shutdown ở docs/c8-backend-handoff.md. Checkout có V39; fact staging chỉ xác nhận
  V38 nên phải đối soát read-only sau khi được phép, không tự migrate/repair dữ liệu C7.
- Kiểm chứng cuối: 55 Java + 30 Python pass, 0 failure/error/skip; gồm 21 Java và 3 Python C8 mới.
  Hai regression socket fixture/listener trong selection ban đầu bị sandbox chặn và đã loại khỏi
  target C8 offline; không tính là live test thành công. `git diff --check` pass.

## C8 Verified Robot Source Handoff — 2026-10-26

- Đã review 27 file source export Robot d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3 ngoài Git Backend;
  SHA256 archive khớp 591ebc58091d869612cface04e110b983b1543f24a8d76f4a176f7abe88e4834.
  Không có symlink/private-key/JWT/credential URL hoặc literal nhạy cảm được phát hiện; không import/chạy
  source export, đọc config/journal/credentials runtime hoặc sửa export. Lock chỉ lưu hash/path source.
- C8NativeRobotSide triển khai binding test-only cho native report 5s/epoch/tuple, Agent owner status,
  disabled config projection và ROS event + journal mapping/fingerprint/deadline/ACKED. Dùng lại Session,
  production outbox/inbox và fixture C7; native shape được kiểm thử bằng collection mô phỏng, không phải ROS live.
- Report native không có timestamp/sessionId/lease; owner status ghi READINESS_UNVERIFIED; stdout không có
  RESULT_ACK persisted event. Không tái dùng C7 Mock readiness/evidence. Live cần owned collector kiểm tra
  nguồn/freshness/ownership và ACKED row theo quyền riêng; CLI vẫn fail-closed, không tự bắt đầu runtime.
- Export thiếu 9 module Agent pure closure (xem docs/c8-backend-handoff.md); chưa chạy pipeline Agent/Gateway
  thực từ export. Python local thiếu jsonschema/Paho/PyYAML; không tải dependency hoặc thay validator bằng giả.
- Audit C4.1 đã ghi C41 public qua V39; MigrationDiscoveryTest pin V34/V35–V39 và unique V1–V39.
  Fact V38 success không đồng nghĩa thiếu V39. Chỉ xác minh source/historical evidence; không query DB hiện tại.
  Không sửa production source/migration, C7 code/evidence hoặc thực thi live/SSH/Docker/ROS/MQTT.
- Kiểm chứng selected cuối: 69 Java + 35 Python pass, 0 failure/error/skip; gồm native report/64-bit ID,
  mapping/fingerprint/ACKED, timeout/epoch/ownership loss, production commit-before-ACK/duplicates và
  MigrationDiscoveryTest. `git diff --check` pass; 27 file export vẫn khớp archive, live vẫn NO_GO.

## C8 Final Offline Integration — 2026-10-26

- Allowlist 9 file Agent còn thiếu được suy ra từ lệnh git archive trong runbook Robot đã pin;
  chỉ isolated_wait/registry/request_pipeline được chứng minh là direct import. Sáu file còn lại thuộc
  staging closure khai báo, chưa khẳng định import graph bên trong khi source chưa được export.
  Manifest docs/c8-agent-source-export.txt và `scripts/c8.py export-list` chứa đúng path repo-relative.
  Test upstream còn thiếu helpers.py và test_isolated_wait_agent.py theo import/load_source thật;
  hai file test này không nằm trong manifest runtime tối thiểu.
- C8CliObservations buffer native report/result trên owned stream, sequence/capture metadata nội bộ;
  duplicate không gia hạn freshness, epoch/ID/conflicting result sai bị latch, epoch 0 disconnected
  chỉ chờ connection đầu tiên. Không đọc journal và không suy diễn RESULT_ACK từ stdout.
- Cleanup chỉ phối hợp request Gateway stop -> Agent down -> status với budget 20/10/10s; runner mặc
  định bị chặn, không thực thi Docker. Stop request/status exit 2 không chứng minh native exit;
  luôn giữ C8_NATIVE_CLEANUP_UNCONFIRMED nếu chỉ có CLI evidence. Session giữ nguyên lỗi gốc cùng cả
  lỗi cleanup Backend/native, không retry mù. Không mở rộng đảm bảo recovery của Robot.
- Dừng tại boundary cần Agent modules để import/chạy pipeline thực và cần authorized owned collector
  để chứng minh current custody/freshness/ACKED/exit. Source export, C7 evidence/code, production và
  migration không thay đổi; không SSH/runtime/credentials/private config/journal hoặc staging writes.
- Kiểm chứng cuối: 80 Java + 38 Python pass, 0 failure/error/skip; `git diff --check` pass,
  27 file export vẫn khớp archive. CLI live vẫn bị chặn; chưa nhập/chạy Agent pipeline thực.

## C8 Agent Source Verification — 2026-10-26

- Supplement 11 file khớp archive SHA256 8fcb234177520c6c7aa01b9c743363c8a92a0b52751dca5e7125450509aff5de;
  review nội dung/path/type/hash và xác minh đủ 9 module runtime + 2 file test. Cả 38 file của hai export
  giữ nguyên ngoài Git Backend; lock chỉ chứa provenance/path/hash. Không đọc secrets/config/journal runtime.
- Đã đóng import graph 10 module WAIT-only (gồm entrypoint và package init); external chỉ stdlib,
  rclpy/std_msgs, không adapter/hardware. Không còn thiếu source runtime Agent. Pipeline thực giữ private
  ROS IDs; Gateway journal ánh xạ numeric tuple. WAIT chỉ int 1, actual ConditionStep/StepResult;
  duplicate Agent là in-memory FAILED, cancellation WAIT không được hỗ trợ và không chứng minh exit.
- Runner mới chạy 11 upstream Agent test không sửa source, dùng fake ROS/manual executor/sleep đã export
  trong temp tree ngoài Git, chặn network/process/device/private-state I/O. Ba test normal/historical không
  được chọn vì thiếu source ngoài WAIT closure. Gateway suite chưa chạy: thiếu jsonschema/PyYAML/Paho;
  không cài dependency hoặc thay protocol validator. rclpy/std_msgs local cũng không có.
- Kiểm chứng selected: 80 Java + 42 Python Backend + 11 Python upstream Agent pass, 0 failure/error/skip
  trong selection. Production MQTT/migration/C7 code/evidence giữ nguyên; không SSH/start runtime/DB writes.
- C8-LIVE vẫn NO_GO: chưa có authorized owned collector/launcher, durable ACKED observation, actual Agent
  exit và same-container Gateway stopped proof. Runbook nêu path observation hiện có và đề xuất Robot helper
  tối thiểu có điều kiện nếu chỉ dùng stdout/status; không sửa Agent execution/MQTT để tạo evidence giả.

## C8 Backend ↔ Robot Observation Integration — 2026-10-26

- Observation export Robot 3785029b1d63d8b1bbbddebf7e98803b89bdae22 khớp archive SHA256
  4803f74764475e4641eb9a45f74a2659c5f5a17595ae4bcda85e8b3d7b19df7c. Review đủ 8 file,
  supersede đúng 5 path cũ; tổng 46 entry / 41 file effective từ ba export vẫn nguyên ngoài Git Backend.
- C8ObservationCoordinator test-scope dùng lại native readiness, strict tuple và production fixture/outbox/
  inbox: pin snapshot instance/PID/start/epoch, giữ freshness khi duplicate, xác minh observer Agent trước
  dispatch; sau Backend commit đóng gate, stop/wait exact Gateway, kiểm metadata, down original PID/start,
  giữ pidfd exit + launch status, rồi so ACKED summary hash/ROS mapping sau stop. Không dựng journal row giả.
- Native Agent exit_code=null chỉ chứng minh đã thoát; cần launch status 0 riêng. status exit 2 không phải
  exit proof. ACK inspector đòi uid 10001/lock/writer stopped/WAL sạch; live_execution_verified vẫn false.
  Cleanup/inspection one-shot, bounded, giữ lỗi gốc và cleanup errors; không nới acceptance deadline.
- CLI live và default Port vẫn bị chặn. Không SSH/Docker/ROS/MQTT/Backend live, đọc credentials/config/
  journal runtime, staging write hoặc migration. Production MQTT, migrations và C7 code/evidence giữ nguyên.
- Selected regression: 92 Java + 45 Python Backend + 11 upstream Agent pass, 0 failure/error/skip.
  Gateway upstream chưa chạy tại Mac: thiếu jsonschema/PyYAML/Paho và môi trường Linux pidfd/proc cho
  observation tests; không download/install/stub dependency. Ba Agent normal/historical test vẫn không chọn.
- C8-LIVE NO_GO: cần authorized owned Port/launcher, pinned offline Gateway/observation/transport regression,
  current custody/readiness/TLS/ACL/DB/clock/DDS/image và actual tuple/result/ACKED/exit evidence. Source
  observation gap đã có interface; không cần sửa Agent execution hoặc MQTT protocol để tạo evidence.

## C8 Final Backend Preflight — 2026-10-26

- User đã cho phép cài tạm jsonschema 4.19.2, PyYAML 6.0.2, paho-mqtt 2.1.0 và dependency bắt buộc
  trong venv riêng /private/tmp; không cài global/project/Pi. Xác minh version và pip check pass.
  Runtime transitive thực tế: attrs 26.1.0, jsonschema-specifications 2025.9.1, referencing 0.37.0,
  rpds-py 2026.9.1; đây là resolution trên Mac Python 3.14.6, không phải pin mới cho Robot.
- Gateway upstream selected 93 pass: protocol 12, engine 29, config/ROS 14, Paho transport 13,
  C8 actual WAIT→ACKED 15, observation portable 10. Schema test dùng Backend contract thật làm reference
  ở expected temp path, đã đối chiếu bytes Robot package; không tạo deployment template giả.
- Sáu Linux/owner-path test và năm deployment test thiếu sáu source template không được chọn, không
  tính pass/skip; test_journal.py chưa export nên không gán count. Không thêm pidfd/API stub.
  scripts/c8_upstream.py --require-gateway vẫn exit 2 vì full coverage chưa đủ; C8-LIVE NO_GO.
- Tổng selected: 92 Java + 47 Python Backend + 11 upstream Agent + 93 upstream Gateway pass,
  0 failure/error/skip. Hai test mới chỉ kiểm exact dependency gate và inventory/exclusion coverage.
- docs/c8-preflight.md tách pre-command GO khỏi result/ACKED/exit evidence chỉ có khi chạy live;
  source mapping/result summary ở docs/c8-upstream-verification.json. Owned Port/launcher còn thiếu,
  runtime health/identity/TLS/ACL/DB/clock/DDS và actual acceptance evidence chưa kiểm chứng.
- Venv/build files đã dọn, giữ test/dependency summaries ngoài Git. Production/migrations/C7 evidence,
  Robot exports và staging config giữ nguyên. Không SSH/start service/MQTT/staging write/hardware.


## C8 Bounded Launcher Alignment — 2026-10-26

- Backend baseline 8ea0347815b0dce11b2c83818b76842e4b257af7; Robot launcher source
  2cb10262faff7060747d91398a734ca988cba530 reviewed read-only. Four-file individual SHA256 lock,
  no archive supplied; newest overlay wins (50 supplied entries / 43 effective files).
- Test-scope C8BoundedLauncher requires C8_OWNED_READY + actual ready.json and matching native helper,
  IDs/process/instance/epoch/readiness/freshness. Conservative local 60-second deadline includes startup;
  no cross-host monotonic subtraction. Preserves two 10-second startup windows and stricter expiry.
- One request-stop STOP newline delegates all normal Robot cleanup to the retained launcher; bounded
  post-stop wait/inspection, primary + cleanup failures retained, no second native cleanup owner.
- C8PayloadExports observes actual production COMMAND/inbound STEP_RESULT/post-commit RESULT_ACK,
  raw immutable private bodies. Inbox callback wire capture covers Paho raw-this proxy bypass;
  no synthetic result/ACK or blind resend. Explicit collector-host path mapping avoids Mac/Pi path assumptions.
- Selected offline: 108 Java + 50 Backend Python + 11 Agent + 107 Gateway pass, 0 failure/error/skip.
  Gateway includes all 13 Paho transport and 14 launcher/collector tests. Exact approved dependency pins
  and pip check verified in disposable /private/tmp venv, removed afterward; no global/project/Pi install.
- Full Gateway still incomplete: six Linux/owner-path, five deployment tests, missing test_journal.py;
  strict Gateway gate exits 2. Three Agent historical/normal tests remain outside WAIT closure.
- C8-LIVE NO_GO. Default Channel/CLI remain blocked; an authorized owned runtime binding, current
  live preflight/readiness and actual post-run evidence are still required. No SSH/services/live MQTT,
  staging DB/migration, hardware, private runtime state, production MQTT or C7 evidence changes.
- Current source mapping, commands, pre-run vs post-run gates and recovery: docs/c8-backend-handoff.md,
  docs/c8-preflight.md; exact counts/exclusions: docs/c8-upstream-verification.json.


## C8 Real Runtime Adapter — 2026-10-27

- Operational executable C8Runtime/C8SshChannel/C8Processes on the existing C7/C8 harness classpath;
  real bounded OS/SSH and authenticated production HTTP, not the simulated unit-test Channel.
  No production MQTT/JAR/schema migration or C7 behavior/evidence changes.
- Default disabled. Explicit --live-approved + enabled private config + exact config/source-bound
  ≤15-minute owner approval + <24h passing source/compiled-artifact stamp are all required.
  Runtime checks canonical C41 identity/checksums/DB lock/clock, existing admin, no other active run,
  pinned CA/principal, fixed SSH host pin, 43 Robot source + 13 staged file hashes and inspector uid10001.
- Existing user token and fresh accessible preprovisioned WAIT-only definition are inputs; no JWT
  issuance, fixture/account repair or House/AccountEligibility bypass. Existing authenticated controllers
  create/start/cancel/query; production transactions/outbox/inbox/publish and command scope remain intact.
- One fresh committed queued tuple held ≤45s for tuple/session-bound one-shot operator launch release;
  native C8_OWNED_READY/ready.json is still mandatory before dispatch, within the same startup-inclusive
  60s deadline. Approval revocation/expiry also fences actual publication. No blind retries.
- The real channel retains the original launcher, writes STOP once, waits for native-owned cleanup,
  uses an existing separate uid10001 inspection SSH login with no sudo/provisioning, copies only actual
  private payloads/ACK summary and invokes unchanged collector. Recovery is authenticated, MQTT-disabled,
  history-checked and explicitly leaves Robot exit uncertain until independent owner evidence.
- Selected offline: 119 Java + 55 Backend Python + 11 Agent + 107 Gateway pass; no failures/errors/skips.
  Includes real controller JWT/House checks, injected process/source/clock/UID/timeouts, successful actual
  body transfer, ambiguous launch/STOP and unchanged prior readiness/expiry/missing-ACK/cancellation tests.
- C8-LIVE NO_GO: no runtime, SSH, live MQTT, staging DB access/migration, secrets or Robot commands here.
  Valid runtime inputs/approval, real token + accessible fixture, existing inspection login, incomplete
  Linux/deployment coverage disposition and actual live safety/acceptance evidence remain required.
  Exact activation/rollback/config/approval: docs/c8-preflight.md and c8-*.example.json.


## C8 Academic MVP manual acceptance — 2026-10-27

- Supersedes dedicated uid10001 inspector SSH and hardcoded host-key prerequisites in the previous
  runtime-adapter snapshot. Real channel uses existing hsmibot with standard strict SSH host
  authentication; unchanged source/staged WAIT hashes, authority, readiness and expiry/one-shot fences.
- No automatic journal access/collector/final PASS. After confirmed launcher STOP/cleanup and actual
  payload transfer, c8-manual-evidence-pending.json records independent authenticated Backend terminal
  GET only. Locally authorized Pi operator runs unchanged ACKED inspector as existing journal UID
  (e.g. existing local sudo authorization), then native collector as evidence owner. No new account,
  permission change, fabricated summary or journal transfer. Actual ACKED remains mandatory for PASS.
- Existing normal verified USER login supplies JWT; accessible fresh preprovisioned WAIT definition
  remains required because definition API does not expose legacy param_in and robot has no provisioning
  API. No auth/fixture bypass added. Exact future commands: docs/c8-preflight.md.
- This task is offline only; production MQTT, migrations and C7 evidence remain unchanged; C8-LIVE NO_GO.


## C8 staging-only fixture preparation — 2026-10-27

- JDBC-only C8StagingFixture + scripts/c8_fixture.py plan/apply, no Spring startup or MQTT.
  Reuses existing ACTIVE/verified USER with real BCrypt password; never creates/repairs account or JWT.
  Explicit --approve-staging-writes is required for seven new fixture rows (House/OWNER/disabled
  AwayMode/OFFLINE Robot/DRAFT Workflow/Task/WAIT Step) in one transaction, canonical C41/V1–V39
  checks and Backend advisory lock. Same unused scope is repeatable; used/changed scope refuses.
- Exact legacy param_in duration_seconds integer1, timeout120, retry0. No seed/C7/runtime rows mutated.
  Normal HTTP login uses implemented native transport (X-Client-Type mobile, no Origin/Cookie), verifies
  /api/accounts/me and saves only genuine access token privately. No runtime/DB operation executed here.
- docs/c8-fixture-prep.md lists exact writes and approval commands; actual normal login needs a separately
  authorized issuer. No retained pinned C8 interpreter found; full offline stamp must not be fabricated.

- Selected staging preparation: 125 Java + 60 Backend Python + 11 Agent + 107 Gateway PASS, no failures,
  errors or skips. Recreated prior-approved pinned disposable environment only; pip check/version proof
  saved outside Git, environment removed. Full offline stamp refreshed and fingerprint matched.
- User confirms no existing verified USER/password. Actual status C8_FIXTURE_PREP_BLOCKED: normal
  registration/received-email OTP needs separately authorized Backend/SMTP and auth writes; fixture
  inserts await explicit approval. No staging DB or real auth endpoint was accessed in this task.
