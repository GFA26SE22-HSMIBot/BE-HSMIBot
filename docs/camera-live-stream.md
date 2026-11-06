# Camera trực tiếp: Robot → Backend VPS → Web

Cập nhật 2026-11-06. Tài liệu kiến trúc và hướng dẫn tích hợp Camera Live Stream.

```
ROBOT CAMERA (Aurora930 / Raspberry Pi 5)
     │
     ▼
MJPEG HTTP SERVER (8081)
     │  /camera/stream (X-Robot-Camera-Key: <secret>)
     │  /camera/health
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
   - Mã hoá JPEG và cung cấp endpoint MJPEG HTTP tại cổng 8081 (`/camera/stream`).
   - Cung cấp endpoint kiểm tra sức khoẻ (`/camera/health`).
   - Xác thực các request từ Backend qua header: `X-Robot-Camera-Key: <shared-secret>`.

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
  - `STREAM_UNAVAILABLE`: Robot đã cấu hình camera nhưng hiện tại chưa có viewer nào mở kết nối hoặc đang nhàn rỗi.
  - `CAMERA_DISCONNECTED`: Camera bị tắt hoặc robot không phản hồi.

---

## 3. Robot Upstream Contract (Tích hợp Raspberry Pi 5)

| Thuộc tính | Giá trị yêu cầu |
|---|---|
| Giao thức | HTTP 1.1 |
| Phương thức Stream | `GET` |
| Endpoint Stream | `/camera/stream` |
| Cổng mặc định | `8081` |
| Endpoint Health | `/camera/health` |
| Authentication Header | `X-Robot-Camera-Key: <shared-secret>` |
| Định dạng Stream | MJPEG (`multipart/x-mixed-replace; boundary=...`) |
| Định dạng Part | `image/jpeg` kèm header `Content-Length` |
| Địa chỉ mạng | Tailscale IPv4 (`100.64.0.0/10`) |

---

## 4. Cấu hình Backend (`application.properties` / Environment Variables)

```properties
# Bật/tắt camera live view
app.robot.camera.enabled=true

# Cấu hình URL upstream theo Origin + Path
app.robot.camera.base-url=${ROBOT_CAMERA_BASE_URL:}
app.robot.camera.stream-path=/camera/stream
app.robot.camera.health-path=/camera/health

# Cấu hình legacy URL đơn lẻ (tương thích ngược)
app.robot.camera.stream-url=${ROBOT_CAMERA_STREAM_URL:}
app.robot.camera.robot-database-id=${ROBOT_CAMERA_ROBOT_DATABASE_ID:${MQTT_ROBOT_DATABASE_ID:}}

# Shared Secret xác thực với Robot upstream (bảo mật, không commit secret)
app.robot.camera.shared-secret=${ROBOT_CAMERA_SHARED_SECRET:}
app.robot.camera.require-shared-secret=false

# Giới hạn tài nguyên và thời gian chờ
app.robot.camera.max-viewers=${ROBOT_CAMERA_MAX_VIEWERS:3}
app.robot.camera.connect-timeout=5s
app.robot.camera.read-timeout=30s
app.robot.camera.frame-timeout=5s
app.robot.camera.health-timeout=2s
app.robot.camera.max-session=${ROBOT_CAMERA_MAX_SESSION:10m}
app.robot.camera.max-frame-bytes=2097152
```

---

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

## 6. Hướng dẫn chạy kiểm thử

Chạy toàn bộ test suite camera (bao gồm baseline và extended test):

```powershell
.\mvnw.cmd "-Dtest=MjpegReaderTest,RobotCameraStreamIntegrationTest,RobotCameraExtendedTest" test
```

Kiểm tra build package:

```powershell
.\mvnw.cmd -DskipTests package
```
