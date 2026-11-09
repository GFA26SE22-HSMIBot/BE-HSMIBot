# Camera trực tiếp: Robot → Backend VPS → Web

Cập nhật 2026-11-09. Tài liệu kiến trúc và hướng dẫn tích hợp Camera Live Stream.

Live view là một hệ con độc lập: mở/đóng stream **không** tạo, huỷ, tạm dừng hay sửa bất kỳ
Workflow, Step Type, Action hoặc Mission nào, và không phát lệnh MQTT. Không có payload video nào
đi qua MQTT. Mission đang chạy và một viewer đang xem có thể tồn tại song song.

```
ROBOT CAMERA (Aurora930 / Raspberry Pi 5)
     │
     ▼
MJPEG HTTP SERVER (8081)
     │  /stream  (X-Robot-Camera-Key: <secret>)
     │  /health  (X-Robot-Camera-Key: <secret>)
     │  Private Network / Tailscale
     ▼
SPRING BOOT BACKEND
     │  - Xác thực (Bearer JWT)
     │  - Phân quyền (RobotCameraAccess: House LIVE_VIEW policy)
     │  - Shared Upstream Relay (RobotCameraRelay: 1 upstream / robot)
     │  - Fan-out độc lập cho từng viewer (bounded latest frame buffer)
     │
     ▼
FRONTEND WEB (React)
     │  GET /api/robots/{robotId}/camera/stream (Bearer fetch)
     │  GET /api/robots/{robotId}/camera/status (Bearer fetch)
     ▼
CAMERA VIEWER (<img> / Canvas)
```

---

## 1. Nguyên tắc kiến trúc & Phân định trách nhiệm

1. **Robot (Raspberry Pi 5)**:
   - Thu thập khung hình từ camera (RGB 15 fps, ROS 2 topic `/aurora/rgb/image_raw`).
   - Mã hoá JPEG và cung cấp endpoint MJPEG HTTP tại cổng 8081 (`GET /stream`).
   - Cung cấp endpoint kiểm tra sức khoẻ (`GET /health`).
   - Xác thực **cả hai** endpoint qua header `X-Robot-Camera-Key: <shared-secret>`, so sánh
     constant-time (`hmac.compare_digest`); secret không bao giờ được log hay trả về.
   - Fail closed: khi `HSMIBOT_STREAM_HOST` được đặt mà thiếu/không hợp lệ secret
     (`HSMIBOT_STREAM_KEY` hoặc `HSMIBOT_STREAM_KEY_FILE`, tối thiểu 16 ký tự) thì listener
     **không** mở. CAPTURE_MEDIA, Vision và Mission vẫn chạy bình thường trên cùng subscription.

2. **Backend (Spring Boot 4.1.1)**:
   - Xác thực người dùng bằng Bearer JWT (không dùng token trên query string).
   - Kiểm tra quyền truy cập camera qua `RobotCameraAccess`:
     - Kiểm tra Robot tồn tại trong CSDL và thuộc House hợp lệ.
     - Kiểm tra người dùng là thành viên ACTIVE của House.
     - Kiểm tra quyền `LIVE_VIEW`: OWNER luôn được xem, MEMBER cần House cho phép (`memberLiveViewEnabled`), ADMIN hệ thống bị chặn tuyệt đối.
   - Quản lý kết nối upstream dùng chung (`RobotCameraRelay`):
     - Tất cả viewer của một robot dùng chung **1 kết nối upstream duy nhất**.
     - Kết nối mở khi có viewer đầu tiên và tự động đóng khi viewer cuối cùng rời đi.
     - Cơ chế fan-out frame độc lập: mỗi viewer chỉ giữ 1 khung hình mới nhất (`latest frame`), viewer mạng chậm sẽ tự bỏ khung hình cũ thay vì làm phình bộ nhớ đệm (bounded buffer, không memory leak).
   - Không lưu trữ video/ảnh vào CSDL, không đi qua MQTT, không ảnh hưởng đến Mission/Workflow hay lệnh CAPTURE_MEDIA.

3. **Frontend (Web React)**:
   - Sử dụng `authFetch` kèm Bearer JWT header để gọi stream và status.
   - Hiển thị MJPEG stream và quản lý trạng thái kết nối.

---

## 2. API Contract Backend

### 2.1. Stream Camera trực tiếp

- **Endpoint**: `GET /api/robots/{robotId}/camera/stream`
- **Header**: `Authorization: Bearer <JWT>`
- **Response thành công (200 OK)**:
  - `Content-Type: multipart/x-mixed-replace; boundary=hsmibotframe`
  - `Cache-Control: no-store`
  - `X-Accel-Buffering: no` (chỉ dẫn reverse proxy như Nginx/Caddy không buffer stream)
  - Mỗi part chứa:
    ```http
    --hsmibotframe
    Content-Type: image/jpeg
    Content-Length: <bytes>

    <jpeg-binary-data>
    ```
- **Error Codes (JSON `ApiError`)**:
  - `401 UNAUTHORIZED`: JWT thiếu hoặc hết hạn.
  - `403 HOUSE_ACCESS_DENIED` / `HOUSE_POLICY_DENIED` / `ADMIN_HOUSE_ACCESS_DENIED`: Không có quyền xem camera.
  - `404 ROBOT_NOT_FOUND`: Robot không tồn tại.
  - `404 CAMERA_NOT_CONFIGURED`: Robot chưa được cấu hình camera upstream trên Backend.
  - `503 CAMERA_DISABLED`: Tính năng camera đang tắt trên Backend.
  - `503 CAMERA_UNAVAILABLE`: Robot offline hoặc không gửi khung hình trong thời gian timeout.
  - `503 CAMERA_BUSY`: Đã đạt giới hạn số người xem đồng thời (`max-viewers`).

### 2.2. Trạng thái Camera (Status API)

- **Endpoint**: `GET /api/robots/{robotId}/camera/status`
- **Header**: `Authorization: Bearer <JWT>`
- **Response thành công (200 OK)**:
  ```json
  {
    "data": {
      "robotId": 5,
      "status": "AVAILABLE",
      "cameraConnected": true,
      "streamAvailable": true,
      "lastFrameAgeMs": 42
    }
  }
  ```
- **Trạng thái (`status`)**:
  - `AVAILABLE`: Upstream đang kết nối và đang stream dữ liệu.
  - `STREAM_UNAVAILABLE`: Robot trả lời `GET /health` nhưng hiện chưa relay frame nào (chưa có viewer).
  - `CAMERA_DISCONNECTED`: Robot **không** trả lời `GET /health` trong `health-timeout`.

  Status không bao giờ suy ra tình trạng camera chỉ từ cấu hình: mỗi lần gọi, nếu chưa có frame
  đang relay thì Backend thực hiện một probe `GET /health` có giới hạn thời gian
  (`connect-timeout` + `health-timeout`, mặc định 5s + 2s), không bao giờ chặn vô hạn.
  Robot chưa cấu hình camera trả `404 CAMERA_NOT_CONFIGURED`, camera tắt trên Backend trả
  `503 CAMERA_DISABLED` — không phải `200` với trạng thái sai.

---

## 3. Robot Upstream Contract (Tích hợp Raspberry Pi 5)

| Thuộc tính | Giá trị yêu cầu |
|---|---|
| Giao thức | HTTP 1.1 |
| Phương thức Stream | `GET` |
| Endpoint Stream | `/stream` |
| Cổng mặc định | `8081` |
| Endpoint Health | `/health` |
| Authentication Header | `X-Robot-Camera-Key: <shared-secret>` (bắt buộc ở cả `/stream` và `/health`) |
| Thiếu/sai secret | `401` không body chứa secret |
| Path khác | `404` |
| Định dạng Stream | MJPEG (`multipart/x-mixed-replace; boundary=...`) |
| Định dạng Part | `image/jpeg` kèm header `Content-Length` |
| Địa chỉ mạng | Tailscale IPv4 (`100.64.0.0/10`) |

---

## 4. Cấu hình Backend (`application.properties` / Environment Variables)

Tên biến môi trường dưới đây là tên **thực tế** được bind trong
`src/main/resources/application.properties`.

| Environment variable | Spring property | Mặc định | Ghi chú |
|---|---|---|---|
| `ROBOT_CAMERA_ENABLED` | `app.robot.camera.enabled` | `true` | `false` → mọi API camera trả `503 CAMERA_DISABLED` |
| `ROBOT_CAMERA_STREAM_URL` | `app.robot.camera.stream-url` | *(rỗng)* | URL MJPEG chính xác, vd `http://<pi-tailscale-ipv4>:8081/stream`. Rỗng + không base-url = tắt live view |
| `ROBOT_CAMERA_BASE_URL` | `app.robot.camera.base-url` | *(rỗng)* | Thay thế: chỉ origin, ghép với các path bên dưới |
| `ROBOT_CAMERA_STREAM_PATH` | `app.robot.camera.stream-path` | `/stream` | Phải khớp Robot |
| `ROBOT_CAMERA_HEALTH_PATH` | `app.robot.camera.health-path` | `/health` | Phải khớp Robot |
| `ROBOT_CAMERA_ROBOT_DATABASE_ID` | `app.robot.camera.robot-database-id` | `${MQTT_ROBOT_DATABASE_ID}` | Giới hạn cấu hình đơn-robot cho đúng một robot id |
| `ROBOT_CAMERA_SHARED_SECRET` | `app.robot.camera.shared-secret` | *(rỗng)* | Gửi qua `X-Robot-Camera-Key`; **cùng giá trị** với `HSMIBOT_STREAM_KEY` trên Pi; ≥ 16 ký tự |
| `ROBOT_CAMERA_REQUIRE_SHARED_SECRET` | `app.robot.camera.require-shared-secret` | `false` | `true` → secret rỗng làm fail startup thay vì gọi Robot không xác thực |
| `ROBOT_CAMERA_MAX_VIEWERS` | `app.robot.camera.max-viewers` | `4` | Số viewer đồng thời trên **một** upstream dùng chung |
| `ROBOT_CAMERA_MAX_SESSION` | `app.robot.camera.max-session` | `10m` | Hết phiên, client mở lại và được kiểm tra quyền lại |
| `ROBOT_CAMERA_CONNECT_TIMEOUT` | `app.robot.camera.connect-timeout` | `5s` | |
| `ROBOT_CAMERA_READ_TIMEOUT` | `app.robot.camera.read-timeout` | `30s` | |
| `ROBOT_CAMERA_FRAME_TIMEOUT` | `app.robot.camera.frame-timeout` | `5s` | Camera im lặng → kết thúc stream thay vì treo |
| `ROBOT_CAMERA_HEALTH_TIMEOUT` | `app.robot.camera.health-timeout` | `2s` | Giới hạn probe `/health` của status API |
| `ROBOT_CAMERA_MAX_FRAME_BYTES` | `app.robot.camera.max-frame-bytes` | `2097152` | Frame lớn hơn bị coi là stream lỗi |

`robot-base-urls` (`app.robot.camera.robot-base-urls[<robotId>]`) cho phép override theo từng robot;
không có biến môi trường tương ứng, chỉ đặt trong properties/YAML nếu cần nhiều robot.

Khi chỉ đặt `ROBOT_CAMERA_STREAM_URL`, endpoint health được suy ra từ **chính origin đó** cộng
`health-path`, nên một URL là đủ cho cả hai endpoint.

## 5. Quản lý tài nguyên & Vòng đời kết nối

1. **Khởi tạo kết nối**:
   - Khi có request đầu tiên đến `GET /api/robots/{robotId}/camera/stream`, Backend kiểm tra phân quyền.
   - Nếu hợp lệ, kiểm tra xem đã có kết nối upstream cho robot này chưa. Nếu chưa, tạo thread reader daemon kết nối tới Robot.
   - Đăng ký viewer vào danh sách `viewersByRobot.get(robotId)`.
2. **Truyền nhận dữ liệu (Fan-out)**:
   - Reader thread đọc từng frame JPEG từ `MjpegReader`.
   - Gọi `broadcast(frame)` phân phối đến toàn bộ viewer của robot đó.
   - Mỗi viewer giữ `latest` frame. Nếu viewer đọc chậm, frame mới sẽ ghi đè lên `latest`, loại bỏ độ trễ tích luỹ.
3. **Giải phóng kết nối**:
   - Khi trình duyệt đóng kết nối hoặc kết thúc phiên (sau `maxSession` mặc định 10 phút), viewer bị hủy và kích hoạt `release(viewer)`.
   - Khi số lượng viewer của robot trở về `0`, kết nối upstream tới Robot tự động đóng (`disconnect()`), thread reader kết thúc, thu hồi toàn bộ tài nguyên.

---

## 6. Cấu hình runtime riêng tư cần có khi triển khai

Không có secret thật nào nằm trong repository. Các giá trị dưới đây được đặt trên host, ngoài Git.

| Thành phần | Nơi đặt | Giá trị |
|---|---|---|
| Robot stream host | `/etc/hsmibot-full/effects.env` trên Pi (mode `0600`) | `HSMIBOT_STREAM_HOST=<Tailscale IPv4 của Pi, dải 100.64.0.0/10>` |
| Robot stream port | cùng file | `HSMIBOT_STREAM_PORT=8081` |
| Robot shared secret | cùng file, trỏ tới file riêng tư | `HSMIBOT_STREAM_KEY_FILE=/run/secrets/hsmibot-robot-camera-key` (hoặc `HSMIBOT_STREAM_KEY`), ≥ 16 ký tự |
| Backend robot stream URL | `/opt/hsmibot/.env` trên VPS | `ROBOT_CAMERA_STREAM_URL=http://<Pi Tailscale IPv4>:8081/stream` |
| Backend shared secret | cùng file | `ROBOT_CAMERA_SHARED_SECRET=<cùng giá trị với Pi>` |
| Backend robot id | cùng file | `ROBOT_CAMERA_ROBOT_DATABASE_ID=<robot id trong DB>` (mặc định lấy `MQTT_ROBOT_DATABASE_ID`) |

Mẫu tham chiếu: `../HSMIBot/ops/mqtt/media-upload.env.example` (Robot) và
`src/main/resources/application.properties` (Backend).

### Điều kiện mạng và proxy

- **VPS → Pi qua Tailscale**: container Backend phải tới được `100.64.0.0/10`. Cấu hình Docker
  networking cho container `hsmibot-be` **chưa được kiểm chứng**; nếu bridge network mặc định không
  thấy tailnet thì cần host networking hoặc route tương đương. Phải xác nhận trước khi live test.
- **Private ACL**: cổng 8081 trên Pi chỉ mở cho tailnet, không bao giờ mở ra Internet. ACL Tailscale
  chỉ cho VPS tới `<pi>:8081`. Shared secret là lớp phòng vệ thứ hai, không phải lớp duy nhất.
- **HTTPS reverse proxy**: `web/nginx.conf` của FE Web có location riêng
  `~ ^/api/robots/[0-9]+/camera/stream$` với `proxy_buffering off`, `gzip off`,
  `chunked_transfer_encoding on` và `proxy_read_timeout 3600s`. Backend cũng gửi
  `X-Accel-Buffering: no`. Nếu còn một proxy/CDN khác ở phía trước, nó cũng phải không buffer.

Không commit secret thật, không sửa cấu hình VPS/Pi từ repository.

---

## 7. Hướng dẫn chạy kiểm thử

Chạy toàn bộ test suite camera (bao gồm baseline và extended test):

```powershell
.\mvnw.cmd "-Dtest=MjpegReaderTest,RobotCameraStreamIntegrationTest,RobotCameraExtendedTest" test
```

Kiểm tra build package:

```powershell
.\mvnw.cmd -DskipTests package
```

Phía Robot (trong container ROS hoặc môi trường có `numpy`/`opencv`):

```bash
cd ros2_ws/src/robot_agent && PYTHONPATH=. python3 -m pytest \
  test/test_execute_action_stream.py test/test_capture_camera.py -q
```

Phía FE Web:

```bash
cd web && npm run lint && npm test
```
