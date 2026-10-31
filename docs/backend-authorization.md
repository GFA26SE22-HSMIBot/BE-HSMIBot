# Phân quyền backend HSMIBot

Cập nhật 2026-10-18. Mô hình mở rộng hai sơ đồ `ERD_full-Conceptual.drawio.png` và
`ERD_full-Logical.drawio.png`: giữ Account–HouseMember–House, House.owner_account_id,
Workflow–WorkflowTask–TaskStep và Mission.workflow_id. Không thay toàn bộ schema bằng một ERD khác.

## Role và quyền

`account.system_role`: USER/ADMIN. Mọi Account cũ và đăng ký email/Google mới là USER.
`house_member.role`: OWNER/MEMBER. ADMIN không được có bất kỳ membership nào, kể cả lịch sử,
không tạo/tham gia House, không nhận quyền OWNER. Role hệ thống được đọc lại từ DB;
JWT không mang quyền House. `GET /api/accounts/me` và kết quả login có thêm `systemRole`.

| Nghiệp vụ | ADMIN | OWNER | MEMBER |
|---|---|---|---|
| Tài khoản/cấu hình hệ thống/thư viện chung | Có | Không | Không |
| Profile cá nhân | Có | Có | Có |
| House, thành viên, Map/Endpoint/Zone, cấu hình giám sát | Không | Quản lý | Chỉ xem theo API hiện có |
| FaceProfile | Không | Quy tắc House hiện có | Chỉ bản thân theo quy tắc hiện có |
| Camera/lịch sử/media | Không | Có trong House | Chính sách chung của House |
| Binding | Không | Quản lý | Xem Binding được bật và cho MEMBER |
| Tạo Mission | Không | Thủ công hoặc Binding | Chỉ Binding được phép |
| Start/pause/resume/cancel | Không | Trong House | Mission tự tạo qua Binding còn cấp quyền MEMBER |
| Ghi sự kiện robot/phân phối Alert/ghi-xóa metadata media | Không | Có trong House | Không |
| Chuyển OWNER | Không | Khởi tạo/hủy | Người nhận xác nhận |
| Khôi phục OWNER | Quy trình riêng | Không tự bỏ qua | Người nhận xác nhận |

MEMBER không được ghi đè tọa độ hoặc trigger ngoài MANUAL khi tạo Mission. Mission từ Binding
lấy workflowType từ Workflow đã kiểm tra. API hiện chỉ lưu trạng thái DB, chưa gửi lệnh đến robot.
`cancel` vẫn được phép cho Mission của mình sau khi Version bị withdraw để không khóa đường hủy.
Thu hồi `memberExecutionEnabled` chặn quyền điều khiển của MEMBER; OWNER vẫn xử lý được Mission.

House policy có ba cờ chung `memberLiveViewEnabled`, `memberHistoryEnabled`,
`memberMediaEnabled`, mặc định false. Không có phân quyền riêng từng MEMBER.
Camera live: `GET /api/robots/{robotId}/camera/stream` dùng guard LIVE_VIEW (OWNER luôn được, MEMBER theo cờ);
phiên stream tối đa 10 phút rồi client mở lại để kiểm tra lại quyền. Xem [camera-live-stream.md](camera-live-stream.md).
Media API hiện trả metadata/reference, không upload/download file hay phát hành signed URL.
Không triển khai quyền ADMIN hỗ trợ truy cập dữ liệu riêng tư trong đợt này.

Danh tính lấy từ JWT. `X-Account-Id` chỉ là hỗ trợ test opt-in; Spring Security vẫn bắt JWT trên API.
Không bật `app.auth.allow-account-header` ở production. Thay đổi status/role thu hồi refresh sessions;
access JWT bị kiểm tra lại status/role trên từng request. Không có token-version revocation mới:
JWT chưa hết hạn có thể dùng lại sau khi tài khoản được kích hoạt lại nếu trạng thái/quyền cho phép.

## Chuyển/khôi phục OWNER

1. `POST /api/auth/reauthenticate`: password hiện tại hoặc Google ID token khớp identity đã liên kết.
   Proof opaque dùng một lần, 5 phút, chỉ lưu SHA-256; tối đa 5 lần/15 phút/tài khoản.
2. OWNER gọi `POST /api/houses/{houseId}/ownership-transfers` với `targetMemberId`, `proof`.
3. Người nhận gọi `.../{requestId}/accept` với proof riêng. Hết hạn sau 24 giờ.
4. Trong transaction khóa House, kiểm tra lại điều kiện, khóa Account theo ID tăng dần,
   hạ OWNER cũ và flush, nâng người nhận, cập nhật owner_account_id, hoàn tất yêu cầu và audit.
   Xác nhận lại yêu cầu đã thành công của đúng người nhận không chuyển quyền lần hai.

Người nhận phải là MEMBER ACTIVE có Account USER ACTIVE và email đã xác minh.
Hồ sơ không có Account không thể nhận quyền. OWNER cũ trở thành MEMBER.
OWNER không được rời/bị loại. Khóa Account OWNER không xóa membership hoặc sửa role nhà.

Khôi phục dùng chung bảng `ownership_request`, phân biệt `kind=RECOVERY/TRANSFER`:
ADMIN mở hồ sơ với lý do và mã bằng chứng, ADMIN khác phê duyệt, người nhận xác nhận.
API chỉ trả metadata tối thiểu; không cấp quyền đọc House cho ADMIN. Khi chỉ có một ADMIN,
yêu cầu ADMIN độc lập, nhưng quyết định một ADMIN ngày 2026-10-21 khiến luồng này bị chặn; không có đường bỏ qua
phê duyệt. Việc xác minh bằng chứng được thực hiện ngoài hệ thống, API chỉ lưu mã tham chiếu.
Chưa có luồng email/push thông báo chuyển quyền; các bên sử dụng requestId và API trạng thái.

## Workflow dùng chung và tương thích ERD

Các bảng mới: `workflow_definition`, `workflow_version`, `house_workflow_binding`.
Version: DRAFT → PUBLISHED → WITHDRAWN. Nội dung đã publish không sửa/xóa hoặc mở lại DRAFT.
ADMIN tạo Version mới khi cần thay đổi. Thư viện không tham chiếu ID hoặc tài nguyên cụ thể của House.

Blueprint gồm `workflow`, `tasks[{task,steps}]`, `parameters`.
V1 hỗ trợ NAVIGATE: MOVE_TO_POINT, PATROL_ZONE, DOCK theo capabilities hiện tại.
`variableContract`, `inputContract`, `outputMapping` phải rỗng trong thư viện v1;
Workflow riêng cũ vẫn giữ contract phong phú hiện có.
`staticConfig.endpointKey`, `zoneKey`, `dockEndpointKey` phải dùng
`{"$parameter":"tenBien"}` với loại ENDPOINT_KEY/ZONE_KEY tương ứng.
Parameter khác hỗ trợ STRING/INTEGER/NUMBER/BOOLEAN. Không hỗ trợ biểu thức thực thi tùy ý.

OWNER tạo Binding với đúng tập tham số. Backend resolve tham số, tạo Workflow thuộc House,
tạo WorkflowTask/TaskStep và dùng validator hiện có kiểm tra Map READY, tài nguyên của House,
action, tốc độ và capability trước khi activate. Update Binding tạo Workflow House mới, giữ bản cũ.
Không tự nâng cấp Binding khi có Version mới. Withdraw chặn Binding mới/cập nhật và Mission mới.

Mission từ Binding vẫn có `workflow_id` theo logical, thêm `binding_id`, `execution_snapshot` JSONB.
Snapshot lưu cấu trúc Workflow, versionId, bindingId, tham số tại thời điểm tạo; database chặn sửa
nguồn thực thi của Mission đã gắn Binding. Validator kiểm tra lại tài nguyên khi tạo Mission.
Không tự đưa Workflow riêng của House lên thư viện chung. Workflow/Mission cũ giữ nguyên ID/FK;
OWNER vẫn có API Workflow cũ trong giai đoạn chuyển tiếp, MEMBER chỉ xem Workflow có Binding được phép.

## API bổ sung

Contract chính thức khi ứng dụng chạy: `/v3/api-docs`, `/v3/api-docs.yaml`, `/swagger-ui.html`.
Các API mới dùng envelope `data`; các API cũ giữ định dạng hiện hành.

- `/api/admin/accounts`, `/{accountId}`, `/{accountId}/deactivate`, `/{accountId}/reactivate`.
- `/api/admin/system-settings/{key}`: GET/PUT; allowlist hiện có `maintenance.message`, không lưu secret.
- `/api/admin/audit-events`: chỉ đọc, phân trang. Audit append-only ở PostgreSQL, không chứa proof/password/token.
- `/api/admin/ownership-recoveries`: tạo; `/{requestId}/approve`, `/{requestId}/cancel`.
- `/api/houses/{houseId}/access-policy`: GET/PUT với revision.
- `/api/houses/{houseId}/ownership-transfers`: tạo; `/{requestId}` GET; `/accept`, `/cancel`.
- `/api/houses/{houseId}/ownership-recoveries/{requestId}/accept`.
- `/api/admin/workflow-definitions`: GET/POST; `/{id}/versions`: GET/POST;
  `/{id}/versions/{versionId}` PUT; `/publish`, `/withdraw` POST.
- `/api/workflow-library?houseId=...`: OWNER đọc thư viện PUBLISHED, phân trang.
- `/api/houses/{houseId}/workflow-bindings`: GET/POST; `/{bindingId}` PUT; `/{bindingId}/disable` POST.
- API tạo Mission hiện có thêm `bindingId` tùy chọn với OWNER, bắt buộc với MEMBER.

Audit thành công nằm cùng transaction nghiệp vụ; correlationId được tạo trong request HTTP.
Audit quản trị không thay thế access log, xác minh bằng chứng ngoài hệ thống hoặc hệ thống SIEM.

## Admin duy nhất — quyết định ngày 2026-10-21

Theo quyết định của người dùng, toàn hệ thống chỉ có một ADMIN. Backend tự tạo khi
khởi động từ `HSMIBOT_ADMIN_EMAIL` và `HSMIBOT_ADMIN_PASSWORD` trong `.env`.
Theo yêu cầu cập nhật của người dùng, mật khẩu admin không giới hạn độ dài tối thiểu;
không được để trống và tối đa 72 byte UTF-8 theo giới hạn BCrypt. Lưu bằng BCrypt.
Admin được khởi tạo ACTIVE với email được tin cậy từ cấu hình vận hành, không qua OTP.
Không commit credential thật; `.env.example` chỉ chứa email giả và mật khẩu trống.

Khởi động lại kiểm tra admin đã lưu khớp email/password cấu hình; không đổi hash,
không tạo thêm admin, không nâng USER trùng email. Thiếu hoặc lệch cấu hình sẽ dừng
khởi động. V34 tạo unique index cho ADMIN; dữ liệu nhiều admin làm migration thất bại,
không tự hạ quyền/xóa dữ liệu. Advisory transaction lock PostgreSQL tuần tự hóa các lần khởi tạo.

CLI AdminTool bootstrap/grant/revoke đã bị vô hiệu hóa. Admin chỉ dùng email/password
qua WEB; MOBILE login/refresh bị từ chối với ADMIN_WEB_ONLY. Không cho admin đổi
mật khẩu hoặc dùng/liên kết Google (ADMIN_CREDENTIALS_FIXED). X-Client-Type và Origin
chỉ kiểm tra transport, không chứng thực thiết bị; không thể bảo đảm ngăn native client
mô phỏng request web. Access JWT hiện tại vẫn là bearer token.

Phân quyền hiện có chưa được thiết kế lại, chờ người dùng cung cấp. Luồng khôi phục
quyền sở hữu yêu cầu hai ADMIN độc lập hiện không thể hoàn tất dưới quy định một ADMIN;
không thêm đường bỏ qua phê duyệt. Profile test/postgres-test không chạy startup bootstrap;
migration PostgreSQL và bootstrap được kiểm tra trên database tạm riêng, không dùng DB dự án.
Chưa kiểm chứng triển khai và khởi động dịch vụ thật với cấu hình vận hành.

## Migration, triển khai và rollback

V17 thêm system_role (Account cũ → USER), audit, policy, proof, ownership request, system setting.
V18 thêm thư viện và Binding, mở rộng Mission. Không sửa V1–V16, không xóa/di trú Workflow cũ.
Các trường bổ sung không thay những quan hệ cốt lõi trong hai sơ đồ nguồn.

Trước triển khai: backup có kiểm tra restore; xác nhận Flyway đã tới V16 và schema khớp;
kiểm kê OWNER bằng script read-only `tools/authorization-preflight.sql`. Nếu có bất nhất,
dừng và xác định mapping riêng, không tự đoán OWNER. Giá trị policy false sẽ thu hẹp quyền MEMBER
đang có; đây là thay đổi nghiệp vụ đã duyệt, cần thông báo trước khi phát hành backend mới.

Chỉ chạy Flyway theo quy trình triển khai đã duyệt, không tự bật FLYWAY_ENABLED cho DB đang sử dụng.
Sau migration kiểm tra số Account/House/Workflow/Mission không đổi, mọi system_role cũ là USER,
đúng một OWNER mỗi House; bootstrap ADMIN và kiểm tra 401/403/House policy trên môi trường staging.
Web/Mobile chưa được sửa: cần tích hợp API policy/Binding/chuyển quyền trước khi người dùng thao tác
các luồng mới; MEMBER gọi createMission cũ không có bindingId sẽ bị 403.

Rollback ưu tiên sửa tiến. Không quay về backend không biết ADMIN khi còn Account ADMIN.
Không drop bảng/cột sau khi đã có Binding/Mission/audit mới. Nếu buộc restore backup, dừng ghi,
khôi phục toàn bộ snapshot nhất quán, xác nhận khoảng dữ liệu mất và kiểm tra lại ownership/FK.
Không có down migration tự xóa dữ liệu. Giữ FLYWAY_ENABLED=false cho tới khi chủ động triển khai.

## Kiểm thử

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw test
```

PostgreSQL: đặt `PG_AUTH_TEST_URL`, `PG_AUTH_TEST_USERNAME`, `PG_AUTH_TEST_PASSWORD` trỏ DB test riêng,
rồi chạy `./mvnw -Dtest=PostgresRoleAuthorizationIntegrationTest test`.
Test tạo/xóa schema UUID riêng, không migrate schema public. Các integration test Postgres khác
cũng có thể bật bằng cùng biến môi trường để kiểm tra tương thích toàn bộ luồng hiện có.


## Lỗi khởi động thiếu account.system_role

Thông báo `Schema validation: missing column [system_role] in table [account]` nghĩa là
mã nguồn đã có phân quyền nhưng DB chưa có V17/V18. Giữ `ddl-auto=validate`.
Không chỉ thêm riêng cột system_role vì ứng dụng còn cần các bảng/cột khác của hai migration.

Nếu lịch sử Flyway đã được đối chiếu tới V16, triển khai V17/V18 qua Flyway như quy trình trên.
Nếu `flyway_schema_history` rỗng trong một schema đã có bảng, không bật Flyway để chạy lại từ V1
và không tự đoán baseline. Sau khi backup và kiểm tra schema, có thể áp dụng riêng hai SQL đã duyệt:

```bash
# Dùng biến môi trường kết nối libpq/psql đã cấu hình; không đặt password trong command line.
psql -X --set=ON_ERROR_STOP=1 --file=tools/upgrade-authorization.sql
```

Script kiểm tra OWNER và khóa các bảng liên quan, áp dụng V17/V18 cùng một transaction;
lỗi trước COMMIT sẽ rollback toàn bộ. Account cũ nhận USER; dữ liệu nghiệp vụ không bị xóa.
Script không tạo ADMIN, không sửa lịch sử Flyway. Sau đó đối chiếu lịch sử/schema riêng trước
khi sử dụng Flyway tự động trong tương lai. Khởi động lại backend với Flyway vẫn tắt sau nâng cấp thủ công.
