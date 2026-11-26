> V60 change: CAPTURE_MEDIA is retired from configurable workflows and new Mission creation.
> Use the [independent capture API](independent-capture-v1.txt). Historical MQTT examples below
> describe compatibility for already-persisted snapshots only. ANALYZE_VISION and PATROL_ZONE
> evidence is unchanged. Pi polling/SSD retention support requires a Robot update.

# HSMIBot — Hợp đồng tích hợp & cấu hình FE ↔ BE ↔ Robot

> Tài liệu tích hợp chung cho team Frontend, Backend và Robot. Mục tiêu: đủ cụ thể để triển khai tính năng, không phải thiết kế production-grade.
>
> **Ngày audit:** 2026-11-02 (cập nhật từ bản 2026-11-01). **Nguồn sự thật:** source code trên `main` tại các commit bên dưới. Khi code thay đổi, cập nhật tài liệu này cùng PR.
>
> **Không có thao tác live nào được thực hiện** khi viết tài liệu này (không deploy, không gửi MQTT, không chạy Robot/Nav2, không migrate DB). Mọi kết luận "IMPLEMENTED" nghĩa là **có code**, không có nghĩa đã nghiệm thu trên phần cứng.
>
> **Quy trình làm việc chung:** tạo branch từ `main` mới nhất → test → PR vào `main`. Merge PR vào `main` của FE-Web (`deploy-frontend.yml`) **tự deploy lên VPS**; BE (`.github/workflows/deploy-vps.yml`) chỉ tự deploy khi biến repository `BE_VPS_DEPLOY_ENABLED=true` (mặc định tắt, runbook `deploy/README.md`).

## Baseline đã audit

| Repository | Branch @ commit | Ghi chú |
|---|---|---|
| `BE-HSMIBot` | `main` @ `fccaaa7` + PR #46 (`feat/patrol-zone-endpoints`) + PR #45 (`feat/gazebo`, xếp trên #46) | Gồm PR #40 (gửi các Robot step trong một message `WORKFLOW`, bỏ lease navigation 50 ms, resolve `endpointKey` từ DB), STOMP realtime, auto-deploy, PR #42 (chặn `onDetect` khi tắt face analysis), PR #44 (lỗi tạo lô sau `CHECK_IF` không còn làm mất `STEP_RESULT`). PR #46: `PATROL_ZONE` tuần tra theo Endpoint của Zone (E7). PR #45: quan hệ Zone–Endpoint có thứ tự (V51–V53 + API, D1/E7). |
| `HSMIBot` (Robot) | `main` @ `dcb5556` + branch `feat/patrol-zone-endpoints` | Gồm `81385f8` (FULL Gateway nhận `WORKFLOW`, chạy tuần tự), navigation chỉ kiểm tra ô FREE trên map chính thức, Gazebo simulation. Branch patrol: FULL Gateway chạy `PATROL_ZONE` (E7). |
| `FE-Web-HSMIBot` | `main` @ `b781799` | Editor chỉ cho chọn action thực thi được, sửa click khi xoay view, chặn chỉnh sửa khi `originYaw ≠ 0`, dịch nhãn Sync, STOMP client. |
| `FE-Mobile-HSMIBot` | `main` @ `9b01339` | Với Map: chỉ đọc Map/Zone/Endpoint; không có Sync/Workflow editor/realtime. |

## Quy ước trạng thái

| Nhãn | Ý nghĩa |
|---|---|
| **IMPLEMENTED** | Có code trong source baseline, có test offline. Chưa chắc đã chạy live. |
| **PARTIAL** | Có code nhưng thiếu một phần hoặc có điểm không khớp giữa các repo. |
| **PROPOSED** | Đề xuất bổ sung; **chưa có code**. Không được coi là contract hiện tại. |
| **UNVERIFIED** | Chưa đủ bằng chứng (thường là trạng thái live: broker, Pi, DB production). |

---

## Mục lục

- [0. Tóm tắt phát hiện quan trọng](#0-tóm-tắt-phát-hiện-quan-trọng)
- [A. Tổng quan kiến trúc](#a-tổng-quan-kiến-trúc)
- [B. Map và hệ tọa độ](#b-map-và-hệ-tọa-độ)
- [C. Zone Management](#c-zone-management)
- [D. Endpoint / Waypoint / Destination](#d-endpoint--waypoint--destination)
- [E. Workflow Definition & Execution](#e-workflow-definition--execution)
- [F. World Model của Robot](#f-world-model-của-robot)
- [G. Sync Now](#g-sync-now)
- [H. REST API Contract](#h-rest-api-contract)
- [I. MQTT Contract](#i-mqtt-contract)
- [J. FE Responsibility Checklist](#j-fe-responsibility-checklist)
- [K. BE Responsibility Checklist](#k-be-responsibility-checklist)
- [L. Robot Responsibility Checklist](#l-robot-responsibility-checklist)
- [M. End-to-End Examples](#m-end-to-end-examples)
- [N. MVP Implementation Priorities](#n-mvp-implementation-priorities)
- [O. Tài liệu tham chiếu](#o-tài-liệu-tham-chiếu)
- [Phụ lục: Mã lỗi thường gặp](#phụ-lục-mã-lỗi-thường-gặp)

---

## 0. Tóm tắt phát hiện quan trọng

1. **BE gửi các Robot step theo lô, Robot báo kết quả từng step.** Ở Robot step đầu tiên, BE tạo `GatewayCommand` cho mọi Robot step còn lại **tới `CHECK_IF` kế tiếp** và gửi chung một message MQTT `WORKFLOW` (expiry 1 s, gửi lại mỗi `MQTT_RETRY_SECONDS` = 5 s tới khi có `COMMAND_ACK`). Robot xếp hàng, chạy **lần lượt** và gửi `STEP_RESULT` **cho từng step**. Sau `CHECK_IF`, BE gửi lô `WORKFLOW` tiếp theo (nhánh đúng + phần còn lại của luồng). Mẫu "tuần tra gặp người → chạy nhánh → tuần tra tiếp": E5. Chi tiết: E6, I3.
2. **Mission có `MOVE_TO_POINT` không còn cần Sync Now.** BE resolve `endpointKey` từ **DB** (Endpoint `ACTIVE` trên Map `READY` của House) lúc start. Robot chỉ kiểm tra goal là **ô FREE trên map chính thức** (`target_permitted`), không còn đối chiếu World Model. BE **không còn** trả `ROBOT_CONFIGURATION_NOT_APPLIED` / `MAP_MISMATCH` khi start. Sync vẫn chặn start khi đang `SYNCING` (`CONFIG_SYNC_IN_PROGRESS`).
3. **Sync Now vẫn có code ở cả ba repo** (BE V48 + API, Robot worker trong FULL Gateway, Web panel trong SLAM Studio): MQTT chỉ mang **notification nhỏ**, Robot tải snapshot và ACK qua **HTTPS** bằng `X-Robot-Gateway-Key`. Hiện Sync chỉ cập nhật World Model (metadata), **không** là điều kiện navigation. Chưa nghiệm thu live (V48, ACL broker, cấu hình Pi: **UNVERIFIED**).
4. **Navigation Ready** cần: START Pose hợp lệ trên Pi, AMCL ACTIVE, localization đã xác minh trong phiên Gateway hiện tại (`/full/verify_localization`), và BE bật `MQTT_NAVIGATION_ENABLED`. **Không còn** cửa sổ authority 24 h ở cả hai phía: `MQTT_NAVIGATION_AUTHORITY_UNTIL` trên BE và `authority-full-review.json` trên Pi không còn được đọc cho profile FULL (profile WAIT-only/C8 vẫn giữ review file của nó).
5. **Zone trên Robot chỉ là metadata ngữ nghĩa.** `KEEP_OUT`/`SPEED`/`NO_STOP` **không** được áp vào Nav2 costmap và **không** được dùng khi admission. Zone không chặn chuyển động vật lý.
6. **`PATROL_ZONE` tuần tra theo Endpoint của Zone (code ở branch `feat/patrol-zone-endpoints` của BE + Robot, chưa nghiệm thu live).** BE lấy các Endpoint `ACTIVE` đã **gán cho Zone** (quan hệ `endpoint.zone_id` + `zone_sequence_no`, cấu hình qua `PUT /api/maps/{mapId}/zones/{zoneId}/endpoints`) theo đúng thứ tự, rồi gửi danh sách pose trong một `COMMAND`; hình dạng Zone không ảnh hưởng. Robot không nhận polygon: chạy lần lượt từ Endpoint đầu tới cuối rồi về Endpoint đầu; tại mỗi Endpoint đọc cảm biến một lần và kiểm tra người, có người thì chụp một ảnh BEST_SHOT, upload rồi tuần tra tiếp. Kiểu ZIGZAG/WALL_FOLLOWING (`pathPattern`, `coverageRequired`) đã bỏ. Chi tiết: E7. **FE editor chưa cập nhật** (J16). `DOCK` vẫn chưa thực thi được (FE ẩn; start → `409 WORKFLOW_ACTION_NOT_EXECUTABLE`).
7. **BE và FE chưa kiểm tra occupancy FREE cho Endpoint; Robot thì có** (khi Sync và khi admission navigation). Endpoint trên ô OCCUPIED/UNKNOWN: Sync thất bại `WAYPOINT_INVALID`, còn `MOVE_TO_POINT` tới đó bị Robot từ chối khi admission (`FULL_ADMISSION_FAILED` nội bộ; BE nhận `STEP_RESULT.error = "ROS_PUBLICATION_UNCERTAIN"`, xem D3 bước 6).
8. **Khoảng trống BE ↔ Robot (cần xử lý):** (a) Robot từ chối `WORKFLOW` > 32 command hoặc > 32 KB, BE **chưa** giới hạn; (b) một step lỗi làm Robot hủy các step còn lại trong lô (`PREVIOUS_STEP_FAILED`), nên Task `required = false` không giúp chạy tiếp Robot step cùng lô. *(Đã sửa: lỗi khi tạo lô sau `CHECK_IF` không còn làm mất `STEP_RESULT` — xem E6.)*
9. **Contract NAVIGATE đã thống nhất:** `/api/step-types`, validator và Workflow handler dùng `endpointKey` và `maxSpeed` (0,01–0,20 m/s). Khi Backend gửi MQTT tới Robot, lớp transport mới chuyển thành `endpoint_id` và `max_speed`.
10. **Realtime cho FE qua STOMP** (`/ws`, `/topic/houses/{houseId}/{robot|missions|alerts}`) — xem H4. REST vẫn là nguồn sự thật; STOMP chỉ để cập nhật UI.
11. **MQTT chỉ còn v2.** BE runtime và Robot gateway đều dùng `schemaVersion: 2`, topic `hsmibot/v2/robots/hsmibot/*`. BE `MQTT_TOPIC_PREFIX` là **đầy đủ** `hsmibot/v2/robots/hsmibot`, còn Robot `topic_prefix` là `hsmibot/v2` và code tự nối `/robots/hsmibot/`.

---

## A. Tổng quan kiến trúc

### A1. Thành phần

```mermaid
flowchart TB
  FE["Frontend Web / Mobile"] -- "REST + JWT" --> BE["Spring Boot Backend"]
  BE --> DB[("PostgreSQL")]
  BE -- "MQTT 5 over TLS (v2)" --> BR["Mosquitto Broker (VPS, Tailscale)"]
  BR --> GW["FULL MQTT Gateway (Pi 5, Docker)"]
  GW -- "HTTPS + X-Robot-Gateway-Key (config sync, media upload)" --> BE
  GW --> RA["ROS 2 Humble: Robot Agent / FULL navigation owner"]
  RA --> NAV["Nav2 + AMCL (map_classroom_3_20261023)"]
  RA --> SEN["Sensors / Camera / Vision / Audio"]
  GW -- "TELEMETRY (principal riêng, QoS 0)" --> BR
```

### A2. Hai luồng tách biệt

**Sync Configuration khác Execute Workflow.** Sync chỉ cập nhật World Model local của Robot; không gửi goal, không chạy Mission, và không còn là điều kiện để navigate. Execute gửi các Robot step qua MQTT (`WORKFLOW` chứa các `COMMAND`); không mang Zone/Map.

```mermaid
sequenceDiagram
  autonumber
  participant FE as Frontend
  participant BE as Backend
  participant MQ as Broker
  participant GW as Robot Gateway
  Note over FE,GW: Configuration flow (IMPLEMENTED, chưa nghiệm thu live)
  FE->>BE: PUT/POST Zone, Endpoint (SAVE)
  BE->>BE: validate, lưu, desiredVersion++
  FE->>BE: POST .../configuration/sync (Sync Now)
  BE->>BE: đóng băng snapshot + SHA-256, PENDING_SYNC
  BE->>MQ: CONFIG_SYNC_REQUEST (notification nhỏ)
  MQ->>GW: notification
  GW->>BE: HTTPS pending, claim, snapshot
  GW->>GW: validate, áp dụng WorldModelStore, commit SQLite
  GW->>BE: HTTPS ack APPLIED / SYNC_FAILED / MAP_MISMATCH / DEFERRED
  FE->>BE: GET .../configuration/status (polling)
```

```mermaid
sequenceDiagram
  autonumber
  participant FE as Frontend
  participant BE as Backend
  participant MQ as Broker
  participant GW as Robot Gateway
  participant ROS as ROS 2 / Nav2
  Note over FE,ROS: Execution flow (IMPLEMENTED, chưa nghiệm thu live)
  FE->>BE: POST /api/houses/{houseId}/missions (workflowId)
  FE->>BE: POST /api/missions/{id}/start
  BE->>BE: validate mọi Step, resolve endpointKey từ DB, tạo GatewayCommand cho các Robot step tới CHECK_IF kế
  BE->>MQ: WORKFLOW gồm các COMMAND (expiry 1 s, gửi lại tới khi có ACK)
  MQ->>GW: WORKFLOW
  GW->>BE: COMMAND_ACK RECEIVED cho từng command (qua MQ)
  loop Từng step, đúng thứ tự
    GW->>ROS: NavigateToPose / effect
    ROS-->>GW: kết quả
    GW->>BE: STEP_RESULT SUCCEEDED/FAILED (qua MQ)
    BE->>BE: commit Step, chạy Backend steps tới Robot step kế
    BE->>GW: RESULT_ACK ACCEPTED (sau commit)
  end
  BE->>MQ: (sau CHECK_IF) WORKFLOW lô kế tiếp
  BE-->>FE: STOMP /topic/houses/{houseId}/missions (mission.step.*)
  FE->>BE: GET /api/missions/{id}/execution
```

### A3. Bảng trách nhiệm

| Chủ đề | Frontend | Backend | Robot |
|---|---|---|---|
| Map | Hiển thị PNG, chuyển đổi pixel ↔ mét | Import một lần, lưu file gốc bất biến, metadata | Load đúng file chính thức vào Nav2, kiểm tra hash |
| Zone / Endpoint | Vẽ/nhập, validate sơ bộ, gọi API | Validate hình học, lưu, tăng version | Validate lại khi Sync, giữ trong World Model |
| Sync Now | Nút, trạng thái, polling | Snapshot bất biến, request bền vững, nhận ACK | Claim, tải, validate, áp dụng ở idle, ACK |
| Workflow | Editor Task/Step, staticConfig | Lưu definition/version, validate, executor | Không lưu Workflow definition; nhận lô `WORKFLOW`, chạy từng COMMAND theo thứ tự |
| Execution | Tạo/start/cancel Mission, hiển thị tiến độ | State machine, outbox `WORKFLOW`, ACK, CANCEL | Admission, Nav2 goal/effect, STEP_RESULT từng step |
| Quyền điều khiển | Ẩn nút theo role | OWNER/MEMBER, navigation authority window | Localization gate, ô FREE trên map chính thức, motor lease/watchdog |
| Telemetry | Hiển thị online/pose/battery/plan (REST hoặc STOMP) | Nhận, lưu, tính online (5 s), đẩy STOMP | Publish TELEMETRY (QoS 0) |

**FE không bao giờ gửi ROS 2 goal trực tiếp.** Mọi chuyển động đi qua Mission → BE → MQTT COMMAND.

### A4. Thuật ngữ

| Thuật ngữ | Định nghĩa trong dự án |
|---|---|
| **Map** | Một bản đồ occupancy (PGM + YAML) thuộc một House. Hiện **một Map/House** (`MAP_ALREADY_EXISTS` nếu import lần hai). |
| **Map ID** | `mapId` — khóa database (Long). Không phải revision. |
| **Map identity (file)** | `robotMapKey` (giá trị `map_id` trong YAML endpoints/zones khi import) + SHA-256 của `map.yaml` và `map.pgm` gốc. |
| **Configuration version** | `map.configuration_version` (`desiredVersion`) — tăng khi dữ liệu Map/Zone/Endpoint đổi. Không phải version file bản đồ. |
| **Applied version** | `robot.applied_configuration_version` — version Robot đã ACK APPLIED. |
| **Zone** | Polygon trong frame `map`, loại `KEEP_OUT`/`SPEED`/`NO_STOP`. |
| **Endpoint** | Pose đặt tên (`x`, `y`, `yaw`) loại `WAYPOINT`/`CHARGER`/`PARK`. Workflow tham chiếu bằng `endpointKey`. |
| **REST API endpoint** | URL HTTP. Không liên quan đến "Endpoint" của bản đồ. |
| **START Pose** | Pose khởi tạo AMCL, file local `start-pose.json` trên Pi. **Không** đến từ BE. |
| **Workflow Definition** | Bản thiết kế (Workflow → Task → Step) thuộc House, có version. |
| **Mission** | Một lần chạy Workflow; có snapshot bất biến, `MissionTask`, `MissionStep`. |
| **GatewayCommand** | Bản ghi outbox cho một Robot step; `commandId` trên MQTT. |
| **WORKFLOW (MQTT)** | Một message chứa các `COMMAND` của Mission theo thứ tự, tới `CHECK_IF` kế tiếp. Không phải Workflow Definition. |

---

## B. Map và hệ tọa độ

### B1. Map chính thức (đã xác minh từ file)

Nguồn: `HSMIBot/ros2_ws/src/slam/maps/map_classroom_3_20261023.yaml`, `.pgm`, `HSMIBot/ros2_ws/src/navigation/config/active-map.json`.

| Thuộc tính | Giá trị | Ghi chú |
|---|---|---|
| YAML | `map_classroom_3_20261023.yaml` | `OFFICIAL_MAP` trong `robot_agent/start_pose.py` |
| Image | `map_classroom_3_20261023.pgm` | PGM P5, 8-bit, maxval 255 |
| `mode` | `trinary` | Robot chỉ hỗ trợ trinary |
| `resolution` | `0.05` m/pixel | |
| `origin` | `[-1.27, -1.32, 0]` | `[x, y, yaw]` của **góc dưới-trái** ảnh trong frame `map` |
| Kích thước | `109 × 76` pixel = `5.45 m × 3.80 m` | |
| Phạm vi `x` | `[-1.27, 4.18)` m | cận trên mở |
| Phạm vi `y` | `[-1.32, 2.48)` m | cận trên mở |
| `negate` / `occupied_thresh` / `free_thresh` | `0` / `0.65` / `0.25` | |
| SHA-256 YAML | `c9b9daef…a5a22` | khớp `active-map.json` và fixture snapshot |
| SHA-256 PGM | `bf8663fc…f9eb8` | |

Thống kê raster (tính theo đúng công thức của Robot): giá trị pixel `0` × 1152 ô, `205` × 2058 ô, `254` × 5074 ô.

### B2. Hệ quy chiếu

| Frame | Nguồn | Vai trò |
|---|---|---|
| `map` | AMCL + map_server | **Frame duy nhất** của mọi tọa độ Zone/Endpoint/Pose/Telemetry trong contract. `frameId`/`frame_id` luôn `"map"`. |
| `odom` | odometry (rf2o/IMU) | Local costmap, controller. FE/BE không dùng. |
| `base_footprint` | URDF | `robot_base_frame` của Nav2 và `base_frame` của telemetry (`nav2_params.yaml`, `telemetry.py`). |
| `base_link` | URDF | Con của `base_footprint` (joint cố định). Không xuất hiện trong contract. |

- Đơn vị: **mét** cho `x`, `y`; **radian** cho `yaw`. Không có `z` trong contract (2D). AMCL initial pose dùng `z = 0.0` nội bộ.
- `yaw = 0` hướng theo trục `+x` của frame `map`; dương ngược chiều kim đồng hồ. Robot/BE chuẩn hóa về `[-π, π]` bằng `atan2(sin, cos)`. MQTT schema yêu cầu `yaw ∈ [-π, π]`.
- Ví dụ định dạng (chỉ minh họa, **không phải** START Pose hoặc Endpoint thật):

```json
{ "x": 1.25, "y": -0.80, "yaw": 1.57, "frame_id": "map" }
```

> Lưu ý: trên map chính thức, điểm `(1.25, -0.80)` rơi vào ô `col=50,row=65` có giá trị pixel `0` → **OCCUPIED**. Nếu dùng làm Endpoint enabled, Robot sẽ từ chối khi Sync. Đây là lý do không được copy tọa độ ví dụ thành dữ liệu thật.

### B3. Công thức chuyển đổi (IMPLEMENTED ở Robot `validate_map_point`, BE `MapGeometry.bounds`)

Ký hiệu: `W, H` = width/height pixel; `r` = resolution; `(ox, oy, θ)` = origin. Tọa độ ảnh `(u, v)` liên tục, gốc ở **góc trên-trái**, `u` sang phải, `v` **xuống dưới**, `u ∈ [0, W)`, `v ∈ [0, H)`.

**Pixel → map (FE khi người dùng click):**

```
mx = u · r                    # mét theo trục X cục bộ của ảnh
my = (H − v) · r              # lật trục Y: ảnh hướng xuống, ROS hướng lên
x  = ox + cosθ · mx − sinθ · my
y  = oy + sinθ · mx + cosθ · my
```

**Map → pixel (FE khi hiển thị Zone/Endpoint/Robot pose):**

```
dx = x − ox ;  dy = y − oy
mx =  cosθ · dx + sinθ · dy
my = −sinθ · dx + cosθ · dy
u  = mx / r
v  = H − my / r
```

**Map → ô raster (dùng để kiểm tra FREE/OCCUPIED):**

```
col = floor(mx / r)
row = H − 1 − floor(my / r)
hợp lệ khi 0 ≤ mx < W·r và 0 ≤ my < H·r   (cận trên MỞ — Robot)
```

**Điều kiện áp dụng:**

- Chỉ đúng khi ảnh hiển thị là PNG do BE sinh từ PGM gốc (`GET /api/maps/{mapId}/image`), giữ nguyên thứ tự hàng (hàng 0 = trên cùng) — đã xác minh trong `MapImportParser` (`setSample(i % width, i / width, …)`).
- Chỉ dùng metadata từ `MapView` của BE (`resolution`, `originX`, `originY`, `originYaw`, `width`, `height`), không hard-code.
- Nếu `originYaw ≠ 0` phải dùng đầy đủ phép quay. FE chưa tính phép quay (`SlamCanvas.tsx` `metricToPct`/`pointerToMetric`), nhưng đã **hiện cảnh báo và chặn thao tác** khi `|originYaw| > 1e-4` (`hasNonZeroYaw`) → chấp nhận được với map chính thức (θ = 0).

**Ví dụ số (map chính thức, θ = 0, ảnh hiển thị rộng 600 px như `SlamCanvas` → cao `round(76/109·600) = 418` px):**

| Bước | Giá trị |
|---|---|
| Click tại vị trí hiển thị (sau khi bỏ pan/zoom) | `(330, 200)` px |
| Đổi sang pixel ảnh gốc | `u = 330·109/600 = 59.95`, `v = 200·76/418 = 36.364` |
| Mét cục bộ | `mx = 59.95·0.05 = 2.9975`, `my = (76 − 36.364)·0.05 = 1.9818` |
| Tọa độ `map` | `x = −1.27 + 2.9975 = 1.7275`, `y = −1.32 + 1.9818 = 0.6618` |
| Ô raster | `col = 59`, `row = 75 − 39 = 36`, pixel `254` → **FREE** |

Đây là ví dụ tính toán, **không phải** Endpoint thật.

### B4. Pan / Zoom / Rotation trên FE

- Hiện trạng (`SlamCanvas.tsx`): canvas áp CSS `translate(pan) scale(zoom) rotate(mapRotation)`; `mapRotation` đổi theo bước 90° (`SlamStudioPage.tsx`).
- `pointerToMetric` dùng `svg.getScreenCTM().inverse()` → **đúng** với mọi pan/zoom/rotate. Từ `b781799`, cả kéo marker/polygon và `handleCanvasClick` (target/ruler) đều dùng hàm này → **IMPLEMENTED**.
- Quy tắc: **mọi tọa độ gửi BE phải là mét trong frame `map`**, không bao giờ là pixel hay phần trăm. FE có thể làm tròn hiển thị nhưng nên gửi tối thiểu 3 chữ số thập phân (5 mm); BE chấp nhận tới 18 chữ số thập phân (`@Digits(integer=20, fraction=18)`).

### B5. Gắn tọa độ với đúng Map

- Zone/Endpoint thuộc `mapId` (FK), đường dẫn API là `/api/maps/{mapId}/…`. FE luôn lấy `mapId` từ `GET /api/houses/{houseId}/map`.
- BE kiểm tra `frameId` phải bằng `map.frameId` (`"map"`), và điểm nằm trong biên Map (`COORDINATE_OUT_OF_BOUNDS`).
- Khi Sync, snapshot chứa `mapKey`, `resolution`, `origin`, `width`, `height`, `yamlSha256`, `imageSha256`. Robot so khớp với file local (`MAP_MISMATCH` nếu lệch). **Tên hiển thị `mapName` không phải identity.**
- **Không có "Map revision"** cho file bản đồ trong BE. Đổi file bản đồ = Map mới (xem D6).

### B6. FREE / OCCUPIED / UNKNOWN / OUTSIDE

Công thức Robot (`start_pose.py`, ghi chú "Nav2 Humble map_io.cpp"): `occupancy = 1 − pixel/maxval` (khi `negate = 0`).

| Phân loại | Điều kiện | Map chính thức |
|---|---|---|
| OUTSIDE | ngoài `[0, W·r) × [0, H·r)` | BE: `COORDINATE_OUT_OF_BOUNDS`; Robot: `WAYPOINT_INVALID`/`ZONE_INVALID` |
| OCCUPIED | `occupancy > 0.65` | pixel `0` |
| FREE | `occupancy < 0.25` | pixel `254` **và pixel `205`** (`1 − 205/255 ≈ 0.196 < 0.25`) |
| UNKNOWN | còn lại | **0 ô** trên map này |

> **Cảnh báo:** `205` thường là giá trị map_saver dùng cho vùng chưa quét. Với `free_thresh = 0.25`, Nav2/Robot coi các ô này là **FREE**. "FREE" ở đây **không** có nghĩa "đã quan sát và an toàn". Team cần kiểm tra trực quan khi đặt Endpoint (UNVERIFIED: các ô 205 thực tế là vùng gì).

| Kiểm tra | FE | BE | Robot |
|---|---|---|---|
| Endpoint trong biên | clamp khi kéo marker (cận trên **đóng**) | có (cận trên đóng, tolerance `1e-9`) | có (cận trên **mở**) |
| Endpoint enabled trên FREE | **chưa có** | **chưa có** | **có** → Sync `WAYPOINT_INVALID`; navigation bị từ chối (D3 bước 6) |
| Đỉnh Zone trong biên | — | có | có (không yêu cầu FREE) |
| Zone tự cắt / trùng đỉnh | — | có (JTS `isValid`) | có |

### B7. Occupancy map khác geofence vận hành

- Occupancy map mô tả vật cản LiDAR thấy được tại thời điểm quét. LiDAR có thể "nhìn" qua cửa/khoảng mở → vùng FREE có thể nằm ngoài khu vực được phép.
- **Không dùng flood-fill** từ occupancy để tự xác định ranh giới nhà/khu vực vận hành.
- **Hiện không có Operating/Allowed geofence** trong BE, snapshot, hay Robot (**không có code**). `KEEP_OUT` chỉ là metadata (xem C).
- MVP: an toàn dựa trên (1) Endpoint do OWNER đặt và Robot kiểm tra FREE, (2) Nav2 costmap tránh vật cản, (3) giới hạn tốc độ `max_speed ≤ 0.2 m/s`, (4) operator giám sát. Đề xuất bổ sung ở N (P1).

---

## C. Zone Management

### C1. Loại Zone thực tế

| Loại khảo sát | Có trong source? | Ghi chú |
|---|---|---|
| `KEEP_OUT` (Restricted/No-Go) | **IMPLEMENTED** (lưu/validate/sync) | Robot **không** enforce trong Nav2 |
| `SPEED` | **IMPLEMENTED** (lưu/validate/sync) | Không có cột speed limit trong API; Robot không enforce |
| `NO_STOP` | **IMPLEMENTED** (lưu/validate/sync) | Robot không enforce |
| Operating/Allowed Zone | **Không có** | Không được dùng `KEEP_OUT` ngược nghĩa để giả lập |
| Patrol Zone | **Không có loại riêng** | `PATROL_ZONE` tham chiếu `zoneKey` bất kỳ; Zone chỉ dùng để chọn Endpoint tuần tra (E7), polygon không gửi xuống Robot |
| Monitoring Zone / Room-Area | **Không có** | Entity có cột legacy `priority`, `restricted`, `speed_limit`, `description` nhưng API không đọc/ghi |

Nguồn: `mapping/entity/ZoneType.java`, `MappingDtos.ZoneCreate`, `robot_agent/configuration.py` (`item['type'] not in ('KEEP_OUT','SPEED','NO_STOP')`).

### C2. Quy tắc polygon

| Quy tắc | Giá trị | Nơi kiểm tra |
|---|---|---|
| Số đỉnh | 3–256 | FE (một phần), BE `@Size`, BE `MapGeometry.polygon`, Robot `polygon()` |
| Tọa độ | mét, frame `map` | BE `frame()` |
| Khép kín | **Không lặp lại đỉnh đầu ở cuối.** BE tự đóng polygon | BE: đỉnh trùng → `INVALID_POLYGON` |
| Tự cắt | **Không cho phép** | BE (JTS `isValid`), Robot (kiểm tra cạnh giao nhau) |
| Diện tích | > 0 | BE, Robot |
| Lỗ (hole) | Không hỗ trợ | — |
| Thứ tự đỉnh | CW hoặc CCW đều được | — |
| Convex | Bắt buộc khi `wallFollowingEnabled = true` (`ZONE_NOT_CONVEX`) | BE, Robot |
| Chồng lấn | **Cấm chung diện tích** (kể cả lồng nhau/trùng), cho phép chạm cạnh — áp dụng giữa **mọi** loại Zone trong cùng Map | BE `disjointInteriors` (DE-9IM). Robot không kiểm tra |
| Map | Thuộc đúng `mapId` | BE path |

FE hiện tại (`SlamCanvas.tsx`): công cụ kéo/resize/xoay draft chỉ hoạt động với polygon **4 đỉnh** (`draftZonePolygon.length !== 4`), tức là hình chữ nhật xoay được → **PARTIAL** (BE/Robot cho 3–256 đỉnh).

### C3. Schema thực tế (IMPLEMENTED)

Request tạo Zone — `POST /api/maps/{mapId}/zones` (`ZoneCreateRequest`):

| Field | Type | Required | Đơn vị | Validation |
|---|---|---|---|---|
| `zoneKey` | string | ✔ | — | 1–255, trim, **phân biệt hoa thường**, duy nhất trong Map, không đổi khi PUT |
| `name` | string | ✔ | — | 1–255 |
| `zoneType` | enum | ✔ | — | `KEEP_OUT` \| `SPEED` \| `NO_STOP` |
| `frameId` | string | ✔ | — | phải bằng `"map"` (FE mặc định `'map'`) |
| `wallFollowingEnabled` | boolean | ✔ | — | `true` ⇒ convex (FE mặc định `false`) |
| `polygon` | `MapPoint[]` | ✔ | mét | 3–256 đỉnh, mỗi đỉnh `{x, y}` BigDecimal ≤ 18 số lẻ |

```json
{
  "zoneKey": "ZONE_DEMO_A",
  "name": "Khu vực minh họa A",
  "zoneType": "KEEP_OUT",
  "frameId": "map",
  "wallFollowingEnabled": false,
  "polygon": [
    { "x": 0.50, "y": 0.20 },
    { "x": 1.20, "y": 0.20 },
    { "x": 1.20, "y": 0.90 },
    { "x": 0.50, "y": 0.90 }
  ]
}
```

Response `201` (`ApiResponse<ZoneView>`):

```json
{
  "data": {
    "zoneId": 12,
    "zoneKey": "ZONE_DEMO_A",
    "name": "Khu vực minh họa A",
    "zoneType": "KEEP_OUT",
    "frameId": "map",
    "wallFollowingEnabled": false,
    "polygon": [ { "x": 0.5, "y": 0.2 }, { "x": 1.2, "y": 0.2 }, { "x": 1.2, "y": 0.9 }, { "x": 0.5, "y": 0.9 } ]
  }
}
```

- `PUT /api/maps/{mapId}/zones/{zoneId}` (`ZoneUpdateRequest`): `name`, `zoneType` (null = giữ nguyên), `frameId`, `wallFollowingEnabled`, `polygon`. **Không đổi `zoneKey`.**
- `DELETE` bị chặn nếu Robot/MissionEvent tham chiếu (`RESOURCE_IN_USE`).
- Không có trường `mapId` trong body (lấy từ path). `ZoneView` **không** trả `status`; Zone chỉ chuyển `INACTIVE` khi deactivate Map.

Ví dụ trong yêu cầu ban đầu (`zoneId`, `mapId`, `type: "PATROL"`) **không** khớp contract hiện tại; dùng schema trên.

### C4. Robot sử dụng Zone thế nào

| Câu hỏi | Trả lời (theo code) |
|---|---|
| Robot nhận Zone qua đâu? | Chỉ qua **Sync Now snapshot** (`configuration.zones`), không qua COMMAND. |
| Robot lưu gì? | Zone `enabled` → `ZoneModel(id, mapId, name, type, boundary)` trong `WorldModelStore`. |
| Dùng vào việc gì? | Hiện **không có consumer**: từ Robot `main`, admission navigation chỉ dùng `target_permitted` (ô FREE trên map chính thức), không tra Zone. `AppliedConfiguration` không còn `ZoneManager`/`permits`. |
| Ảnh hưởng Navigation safety? | **Không**. Không có Nav2 keepout/speed filter (`nav2_params.yaml` chỉ `static_layer`, `obstacle_layer`, `inflation_layer`). |
| Zone không hợp lệ? | Robot từ chối **toàn bộ snapshot** (`ZONE_INVALID` → ACK `SYNC_FAILED`), giữ cấu hình cũ (LKG). |
| Patrol cần polygon hay waypoint? | **Chỉ waypoint**: `PATROL_ZONE` gửi pose các Endpoint của Zone do BE resolve (E7); Robot không có planner coverage. Planner ZIGZAG/WALL_FOLLOWING cũ trong `robot_agent/steps/navigate.py` không thuộc FULL Gateway. |

### C5. Zone nào ảnh hưởng gì

| Zone | Ý nghĩa nghiệp vụ | Enforcement hiện tại | Đề xuất MVP |
|---|---|---|---|
| `KEEP_OUT` | Robot không nên vào | Không | P1 **PROPOSED**: BE từ chối Endpoint enabled nằm trong `KEEP_OUT`; Robot từ chối target trong `KEEP_OUT` khi admission |
| `SPEED` | Giảm tốc | Không (tốc độ toàn cục ≤ 0.2 m/s) | P2 |
| `NO_STOP` | Không dừng/đặt điểm | Không | P1 **PROPOSED**: BE từ chối Endpoint trong `NO_STOP` (cùng cơ chế point-in-polygon) |

---

## D. Endpoint / Waypoint / Destination

### D1. Phân biệt thuật ngữ

| Thuật ngữ | Là gì | Lưu ở đâu | Ai tạo |
|---|---|---|---|
| REST API endpoint | URL HTTP | — | — |
| **Endpoint (Map)** | Pose đặt tên, entity `endpoint` | PostgreSQL, snapshot Robot | OWNER qua FE hoặc import YAML |
| `WAYPOINT` | `endpointType` cho điểm đi qua/đến | như trên | như trên |
| `CHARGER` | `endpointType` điểm sạc | như trên | Chỉ metadata; **không có docking** |
| `PARK` | `endpointType` điểm đỗ/chờ | như trên | Chỉ metadata |
| Navigation Destination | Pose `{x, y, yaw}` trong COMMAND `MOVE_TO_POINT` | MQTT payload, đóng băng trong GatewayCommand | BE resolve từ `endpointKey` trong DB |
| **START Pose** | Pose khởi tạo AMCL | `/home/ubuntu/ros2_ws/src/navigation/config/start-pose.json` trên Pi (gitignored) | Operator đo vật lý; **không qua BE/FE** |
| Endpoint Group | Danh sách Endpoint có thứ tự | PostgreSQL | **Không** sync, **không** dùng trong Workflow |
| Endpoint của Zone (tuần tra) | Endpoint mà `PATROL_ZONE` đi qua, có thứ tự | `endpoint.zone_id` + `endpoint.zone_sequence_no` (V52/V53): mỗi Endpoint thuộc tối đa một Zone cùng Map; **không** kiểm tra Endpoint có nằm trong polygon | OWNER qua `PUT /api/maps/{mapId}/zones/{zoneId}/endpoints` |

### D2. Field FE cần thu thập (IMPLEMENTED — `EndpointCreateRequest`)

| Field | Type | Required | Đơn vị | Validation BE |
|---|---|---|---|---|
| `endpointKey` | string | ✔ | — | 1–255, duy nhất trong Map, phân biệt hoa thường, **không đổi khi PUT**. Workflow tham chiếu key này |
| `name` | string | ✔ | — | 1–255 |
| `endpointType` | enum | ✔ | — | `WAYPOINT` \| `CHARGER` \| `PARK` |
| `frameId` | string | ✔ | — | `"map"` |
| `x` | number | ✔ | mét | trong biên Map |
| `y` | number | ✔ | mét | trong biên Map |
| `yaw` | number | ✔ | radian | hữu hạn; BE không giới hạn khoảng, MQTT/Robot chuẩn hóa về `[-π, π]` |
| `description`, `tolerance` | — | — | — | Cột legacy trong entity, **API không hỗ trợ** |

`pointId` / `mapId` trong body (như ví dụ ban đầu) **không** thuộc contract: ID là `endpointId` do BE sinh; `mapId` nằm trong path.

```json
{
  "endpointKey": "EP_DEMO_A",
  "name": "Điểm minh họa A",
  "endpointType": "WAYPOINT",
  "frameId": "map",
  "x": 1.7275,
  "y": 0.6618,
  "yaw": 0.0
}
```

Response `201`:

```json
{ "data": { "endpointId": 101, "endpointKey": "EP_DEMO_A", "name": "Điểm minh họa A", "endpointType": "WAYPOINT", "frameId": "map", "x": 1.7275, "y": 0.6618, "yaw": 0.0, "zoneId": null, "zoneSequenceNo": null } }
```

### D3. Luồng sử dụng Endpoint

1. **FE**: người dùng click/kéo marker trên map → chuyển đổi theo B3 → nhập `endpointKey`, `name`, `type`, `yaw` (rad) → `POST /api/maps/{mapId}/endpoints`. FE nên cảnh báo nếu ô không FREE (**PROPOSED** cho FE).
2. **BE**: kiểm tra OWNER, frame, biên, key trùng → lưu `endpoint` (`status = ACTIVE`) → `desiredVersion++` nếu fingerprint đổi.
3. **Workflow**: Step `NAVIGATE/MOVE_TO_POINT` với `staticConfig.endpointKey = "EP_DEMO_A"`. Khi **activate** Workflow, BE kiểm tra key tồn tại `ACTIVE` trên Map READY của House (`WORKFLOW_ENDPOINT_NOT_FOUND`).
4. **Sync (tùy chọn)**: OWNER bấm Sync Now → Robot nhận Endpoint trong snapshot, kiểm tra FREE, lưu World Model. **Không bắt buộc** trước khi chạy Mission.
5. **Execute**: Mission start → `MoveToPointHandler` tra `endpointKey` trong **DB** (Endpoint `ACTIVE` trên Map `READY` của House; thiếu Map → `ROBOT_MAP_UNAVAILABLE`, thiếu key → `WORKFLOW_ENDPOINT_NOT_FOUND`) → `{x, y, yaw}` → COMMAND `MOVE_TO_POINT` trong `WORKFLOW`. Robot nhận **tọa độ trực tiếp trong command**, không tự tra key.
6. **Robot admission** (`full_ros.py` → `navigation_permitted` → `target_permitted`): `frame_id = "map"`, `x/y/yaw` hữu hạn, điểm là **ô FREE** trên map chính thức (map được kiểm tra lại hash mỗi lần), không đang `SYNCING`. Sai → `FullRos` ném `FULL_ADMISSION_FAILED`, nhưng `engine.py` báo mọi lỗi dispatch lên BE là `STEP_RESULT.error = "ROS_PUBLICATION_UNCERTAIN"` (theo code, chưa E2E). Nếu Robot chưa sẵn sàng (localization/graph/fault), step **chờ** không dispatch, tới khi không đủ thời gian thì báo `INSUFFICIENT_EXECUTION_DEADLINE`. Robot **không** còn yêu cầu điểm phải có trong World Model đã sync.
7. **Nav2**: `NavigateToPose` với `header.frame_id = "map"`, `orientation.z = sin(yaw/2)`, `orientation.w = cos(yaw/2)` (`adapters/nav2_navigation.py`).

### D4. Khi sửa/xóa Endpoint

- Sửa/xóa → `desiredVersion++` (panel Sync hiện lệch version), nhưng **không** chặn Mission: Mission mới dùng ngay giá trị trong DB.
- Target được đóng băng khi tạo `GatewayCommand` (lúc start cho lô đầu, hoặc sau `CHECK_IF` cho lô sau). CRUD sau thời điểm đó không đổi target của command đã tạo; Robot step nằm sau `CHECK_IF` dùng giá trị DB tại lúc tạo lô của nó.
- Gán/bỏ/sắp xếp lại Endpoint của Zone, hoặc sửa tọa độ chúng, đổi lộ trình `PATROL_ZONE` của các lô tạo sau đó (cũng đóng băng khi tạo `GatewayCommand`). Xóa Endpoint chỉ để lại khoảng trống trong thứ tự (vẫn đúng thứ tự); xóa Zone gỡ liên kết của các Endpoint, Endpoint vẫn còn trên Map.
- Gán Endpoint cho Zone (`ZoneEndpointsRequest`): `PUT /api/maps/{mapId}/zones/{zoneId}/endpoints` với `{"endpointIds":[201,203,202]}` — **thay toàn bộ** danh sách theo thứ tự tuần tra (đầu → cuối), `[]` = bỏ hết, tối đa 16, không trùng (`400 INVALID_REQUEST`), Endpoint phải cùng Map (`404 ENDPOINT_NOT_FOUND`) và chưa thuộc Zone khác (`409 ENDPOINT_ZONE_CONFLICT` — bỏ khỏi Zone kia trước). Trả `EndpointView[]` theo thứ tự; `GET` cùng đường dẫn để đọc (OWNER/MEMBER). Không đổi `configuration_version` (Robot không cần quan hệ này: `PATROL_ZONE` mang sẵn tọa độ).
- Xóa Endpoint đang nằm trong Group → `409 RESOURCE_IN_USE`. Workflow tham chiếu key đã xóa → activation/start fail (`WORKFLOW_ENDPOINT_NOT_FOUND`).

### D5. START Pose

- **IMPLEMENTED** (Robot): `start-pose.json` schema `{schema_version:"1.0", map_name, endpoint_key, x, y, yaw}`, kiểm tra map chính thức + hash + ô FREE (`start_pose.py`). Seed AMCL lúc bringup với `start_pose:=auto|true`.
- Snapshot Sync **không chứa** START ("không chứa PGM, credential hoặc START Pose" — `ConfigurationSnapshot`). Sync không ghi file START.
- MVP: giữ START là cấu hình vật lý local của Pi (đo thực tế). Không thêm API FE cho START.

### D6. Đổi Map

- BE chỉ có **một Map/House**; import lần hai → `409 MAP_ALREADY_EXISTS`. Không có "replace map".
- Muốn đổi Map: deactivate (`PATCH /api/maps/{mapId}/status`) → xóa (`DELETE /api/maps/{mapId}`, chỉ khi không còn Zone/Endpoint/Group/Robot/history) → import Map mới → tạo lại Zone/Endpoint. Point cũ **không** tự chuyển sang Map mới.
- Robot: phải cập nhật thủ công file map + `active-map.json` (hash) trên Pi; nếu không Robot trả `MAP_MISMATCH`. `OFFICIAL_MAP` hiện hard-code `map_classroom_3_20261023.yaml` (`start_pose.py`) → đổi map cần sửa code Robot. **Ngoài phạm vi MVP.**

---

## E. Workflow Definition & Execution

### E1. Khái niệm

| Khái niệm | Thực thể | Ghi chú |
|---|---|---|
| Workflow Definition | `workflow` + `workflow_task` + `task_step` | Thuộc House; version bất biến sau activate; `DRAFT → ACTIVE → INACTIVE → ARCHIVED` |
| Workflow Run | **Mission** | Không còn `WorkflowRun` (đã retire, xem `docs/mission-only-runtime.md`) |
| Step Run | `MissionStep` (+ `MissionTask`) | `PENDING → QUEUED → DISPATCHED → COMPLETED/FAILED/SKIPPED/CANCELLED`; `RUNNING` khi chờ BE phân tích khuôn mặt (`onDetect`); `RECONCILING` khi hết hạn chưa có kết quả |
| MQTT Command | `GatewayCommand` | Một command cho mỗi Robot step; `commandId`. Gửi theo lô trong message `WORKFLOW` |
| Command ACK | `COMMAND_ACK status=RECEIVED` | Robot gửi cho **từng** command trong lô. Chỉ biên nhận, không hoàn tất step; BE ngừng gửi lại lô |
| StepResult | `STEP_RESULT SUCCEEDED/FAILED` | Robot gửi **sau mỗi step**. Cập nhật state machine trong một transaction |
| Result ACK | `RESULT_ACK status=ACCEPTED` | BE gửi **sau commit** |
| Cancellation | `POST /api/missions/{id}/cancel` | Đã gửi → `CANCEL_REQUESTED`, `CANCEL` cho mọi command đã gửi chưa xong; kết thúc theo bằng chứng Robot |
| Timeout | `expiresAt` trên từng command (cộng dồn ngân sách các step trước trong lô) | Chưa gửi → `CANCELED`; đã gửi → `RECONCILING` |
| Retry | Gửi lại **cùng message `WORKFLOW`/cùng `commandId`** mỗi `MQTT_RETRY_SECONDS` (5 s) tới khi có `COMMAND_ACK` | `retryCount` của Step **không được thực thi** |

### E2. Bảng Step Type (theo handler thực — `mission/execution/*Handler.java`)

| Step Type / Action | Owner | Status | Ghi chú |
|---|---|---|---|
| `NAVIGATE / MOVE_TO_POINT` | ROBOT | **IMPLEMENTED** | Cần navigation authority + Endpoint `ACTIVE` trên Map `READY` (DB); không cần Sync |
| `NAVIGATE / PATROL_ZONE` | ROBOT | **IMPLEMENTED** (branch, chưa live) | Cần navigation authority + Zone `ACTIVE` được gán 1..16 Endpoint `ACTIVE` (E7) |
| `NAVIGATE / DOCK` | ROBOT | **PROPOSED** (không có handler) | Như trên |
| `CONDITION / WAIT` | ROBOT | **IMPLEMENTED** | Chỉ `duration_seconds = 1` |
| `CONDITION / CHECK_IF` | BACKEND | **IMPLEMENTED** | So sánh output trước với literal, rẽ nhánh tiến |
| `SENSE_AND_DETECT / READ_ENVIRONMENT` | ROBOT | **IMPLEMENTED** | Giá trị thô ADC/DHT22 |
| `SENSE_AND_DETECT / ANALYZE_VISION` | ROBOT | **IMPLEMENTED** | `FACE_RECOGNITION` thử nghiệm |
| `EXECUTE_ACTION / PLAY_AUDIO` | ROBOT | **IMPLEMENTED** | Chỉ `TTS` |
| `EXECUTE_ACTION / CAPTURE_MEDIA` | ROBOT | **IMPLEMENTED** | Upload HTTPS trước khi báo SUCCEEDED |
| `NOTIFY / LOG_EVENT` | BACKEND | **IMPLEMENTED** | Ghi MissionEvent, **không** xuống Robot |
| `NOTIFY / PUSH_ALERT` | BACKEND | **IMPLEMENTED** | MissionEvent + Alert in-app, **không** xuống Robot |
| `COMMUNICATE / RECEIVE_COMMAND` | — | **PROPOSED** | Chỉ có trong catalog |

### E3. Chi tiết từng Step (staticConfig camelCase như FE ghi)

Mọi Step: `schemaVersion` (nếu có) phải bằng `1`; `inputContract`/`outputMapping` phải rỗng `{}` khi thực thi; field lạ bị từ chối.

| Step | Input `staticConfig` | Required / Validation | FE | BE | Robot | Output (`STEP_RESULT.output`) |
|---|---|---|---|---|---|---|
| MOVE_TO_POINT | `{"schemaVersion":1,"endpointKey":"EP_DEMO_A","maxSpeed":0.15}` | `endpointKey` ✔ (Endpoint ACTIVE); `maxSpeed` > 0, ≤ 0.20 (mặc định 0.1); `timeoutSeconds` **1..600 (mặc định 600)** | Dropdown Endpoint, slider tốc độ | Resolve key → pose từ DB; gửi **một lần** trong `WORKFLOW` (không lease) | Admission (ô FREE, localization) + `NavigateToPose`, tự dừng ở `timeout_seconds` (hạn Nav2, tính từ lúc goal được chấp nhận — E6.1) | `{"action":"MOVE_TO_POINT"}` |
| WAIT | `{"schemaVersion":1,"durationSeconds":1}` hoặc `duration_seconds` | integer = 1; `timeoutSeconds` 1..86400 | Cố định 1 s | `WORKFLOW` | Chờ 1 s | `{"duration_seconds":1}` |
| READ_ENVIRONMENT | `{"schemaVersion":1,"sensors":["SMOKE","TEMPERATURE"],"durationSeconds":5,"sampleIntervalMs":500}` | `sensors` ✔ tập con duy nhất của `SMOKE, TEMPERATURE, HUMIDITY, AIR_QUALITY`; `durationSeconds` 1..60; `sampleIntervalMs` 100..10000 | Multi-select | Map sang snake_case | Lấy mẫu Arduino | `{action, sensors, sample_count, smoke, temperature, humidity, air_quality_raw}` |
| ANALYZE_VISION | `{"schemaVersion":1,"mode":"PERSON_DETECTION","minConfidence":0.6,"maxAgeSeconds":3}` | `mode` ✔ `PERSON_DETECTION/FACE_DETECTION/FACE_RECOGNITION/MOTION`; `minConfidence` 0..1 chỉ cho 2 mode detection; `maxAgeSeconds` 1..10; timeout 1..30 (mặc định 10); `onDetect` chỉ cho PERSON_DETECTION | Chọn mode | Tính timeout/expiry; `onDetect`: đặt trước Media evidence, step giữ `RUNNING` tới khi BE phân tích khuôn mặt xong (cần `FACE_ANALYSIS_ENABLED=true`) | Đọc Vision Worker | `{action, mode, detected, count, max_confidence, recognition_status, person_id, unknown_person}` |
| PLAY_AUDIO | `{"schemaVersion":1,"mode":"TTS","content":"..."}` | `mode` = `TTS`; `content` 1..200 ký tự | Chỉ TTS (FE đã ẩn SIREN) | `WORKFLOW` | WonderEcho/eSpeak | `{action, mode, backend}` |
| PATROL_ZONE | `{"schemaVersion":1,"zoneKey":"ZONE_A","maxSpeed":0.15,"sensors":["SMOKE","TEMPERATURE"]}` | `zoneKey` ✔ (Zone ACTIVE có 1..16 Endpoint); `maxSpeed` > 0, ≤ 0.20 (mặc định 0.1); `sensors` tùy chọn như READ_ENVIRONMENT (mặc định cả 4); `timeoutSeconds` 1..120 **mỗi chặng** (mặc định 120); `pathPattern`/`coverageRequired` bị từ chối | Dropdown Zone, slider tốc độ, multi-select sensor (**chưa làm** — J16) | Resolve Endpoint → `waypoints`; đặt trước Event `PATROL_ZONE_EVIDENCE` + 1 Media `PENDING`/Endpoint | Nav2 từng chặng; mỗi Endpoint: READ_ENVIRONMENT 1 mẫu + PERSON_DETECTION, có người → 1 ảnh BEST_SHOT upload | `{action, person_detected, stops:[{smoke, temperature, humidity, air_quality_raw, person_count, media_id}]}` |
| CAPTURE_MEDIA | `{"schemaVersion":1,"mode":"SNAPSHOT"}` hoặc `{"mode":"VIDEO","durationSeconds":5}` | `SNAPSHOT`/`VIDEO`; VIDEO 1..15 s | Chọn mode | Đặt trước Media `PENDING` + `media_id` khi tạo lô `WORKFLOW`; kiểm tra upload AVAILABLE; step không chạy → Media `FAILED` | Chụp/quay, upload `POST /api/gateway/robots/{robotId}/media/{mediaId}/upload` | `{action, mode, media_id, mime_type, size_bytes, duration_seconds, upload_status:"AVAILABLE"}` |
| LOG_EVENT | `{"schemaVersion":1,"eventType":"PATROL_DONE","severity":"INFO","description":"..."}` | `eventType` `[A-Z0-9_]`; `severity` `INFO/LOW/MEDIUM/HIGH/WARNING/CRITICAL`; `description` ✔; `title` tùy chọn | Form | Ghi MissionEvent (idempotent) | — | output Backend |
| PUSH_ALERT | `{"schemaVersion":1,"alertType":"PERSON_DETECTED","severity":"HIGH","message":"..."}` | `alertType` `[A-Z0-9_]`; `message` ≤ 1000; `recipientScope` chỉ `HOUSE_MEMBERS` | Form | MissionEvent + Alert IN_APP | — | `{action:"PUSH_ALERT", alert_id, mission_event_id, recipients}` |
| CHECK_IF | `{"schemaVersion":1,"leftOperand":"detected","operator":"EQ","rightOperand":true,"onTrue":"CONTINUE","onFalse":"END"}` | `operator` `EQ/NE/GT/GTE/LT/LTE/IN/NOT_IN`; target `CONTINUE/END/FAIL/<tên Step sau>/step:<id>`; chỉ nhảy tiến | Form | Đánh giá trong transaction | — | output Backend |

**Lưu ý FE:** `GET /api/step-types` là nguồn contract cho Workflow editor. `MOVE_TO_POINT` dùng `endpointKey` và `maxSpeed` (0,01–0,20 m/s); `DOCK` dùng `dockEndpointKey`. Chỉ payload MQTT tới Robot dùng tên transport `endpoint_id`/`max_speed`.

### E4. Workflow tham chiếu Zone/Endpoint như thế nào

- Tham chiếu bằng **business key** (`endpointKey`, `zoneKey`), không bằng ID database.
- Activation và start Mission đều kiểm tra key trong **DB Backend** (Endpoint `ACTIVE` trên Map `READY` của House). **Không workflow nào cần Sync Now** để chạy; mọi Mission có Robot step bị chặn tạm khi Robot đang `SYNCING` (`CONFIG_SYNC_IN_PROGRESS`).
- Robot vẫn tự kiểm tra goal là ô FREE trên map chính thức (D3 bước 6).

### E5. Ví dụ nghiệp vụ: Patrol → Move → Capture → Analyze → Notify

Ví dụ này dùng chuỗi `MOVE_TO_POINT` để tự chọn điểm và thứ tự; muốn tuần tra mọi Endpoint của một Zone thì dùng một step `PATROL_ZONE` (E7). Các Step tạo bằng `POST /api/houses/{houseId}/workflows/{workflowId}/tasks/{taskId}/steps` (`WorkflowStepRequest`):

```json
[
  { "name": "Đến điểm A", "stepType": "NAVIGATE", "action": "MOVE_TO_POINT", "timeoutSeconds": 60,
    "retryCount": 0, "retryDelaySeconds": 0, "status": "ENABLED",
    "staticConfig": { "schemaVersion": 1, "endpointKey": "EP_DEMO_A", "maxSpeed": 0.15 },
    "inputContract": {}, "outputMapping": {} },
  { "name": "Đến điểm B", "stepType": "NAVIGATE", "action": "MOVE_TO_POINT", "timeoutSeconds": 60,
    "retryCount": 0, "retryDelaySeconds": 0, "status": "ENABLED",
    "staticConfig": { "schemaVersion": 1, "endpointKey": "EP_DEMO_B", "maxSpeed": 0.15 },
    "inputContract": {}, "outputMapping": {} },
  { "name": "Chụp ảnh", "stepType": "EXECUTE_ACTION", "action": "CAPTURE_MEDIA", "status": "ENABLED",
    "retryCount": 0, "retryDelaySeconds": 0,
    "staticConfig": { "schemaVersion": 1, "mode": "SNAPSHOT" }, "inputContract": {}, "outputMapping": {} },
  { "name": "Phát hiện người", "stepType": "SENSE_AND_DETECT", "action": "ANALYZE_VISION", "timeoutSeconds": 10,
    "retryCount": 0, "retryDelaySeconds": 0, "status": "ENABLED",
    "staticConfig": { "schemaVersion": 1, "mode": "PERSON_DETECTION", "minConfidence": 0.6, "maxAgeSeconds": 3 },
    "inputContract": {}, "outputMapping": {} },
  { "name": "Có người?", "stepType": "CONDITION", "action": "CHECK_IF", "status": "ENABLED",
    "retryCount": 0, "retryDelaySeconds": 0,
    "staticConfig": { "schemaVersion": 1, "leftOperand": "detected", "operator": "EQ", "rightOperand": true,
                      "onTrue": "CONTINUE", "onFalse": "END" },
    "inputContract": {}, "outputMapping": {} },
  { "name": "Cảnh báo", "stepType": "NOTIFY", "action": "PUSH_ALERT", "status": "ENABLED",
    "retryCount": 0, "retryDelaySeconds": 0,
    "staticConfig": { "schemaVersion": 1, "alertType": "PERSON_DETECTED", "severity": "HIGH",
                      "message": "Phát hiện người tại khu vực tuần tra." },
    "inputContract": {}, "outputMapping": {} }
]
```

Chạy trên Robot: Step 1–4, gửi chung **một** message `WORKFLOW` lúc start (lô dừng trước `CHECK_IF`). Robot báo `STEP_RESULT` sau từng step. Chạy trên Backend: Step 5–6 (inline, không MQTT), sau khi có kết quả Step 4. `EP_DEMO_A/B` là key minh họa.

**Mẫu nhánh rồi quay lại luồng chính (tuần tra gặp người).** `CHECK_IF` chỉ nhảy tới, nên đặt các step của nhánh **ngay sau** `CHECK_IF`, dùng `onTrue: "CONTINUE"` và `onFalse: "<tên step đầu tiên sau nhánh>"`:

| # | Step | Chạy ở | Ghi chú |
|---|---|---|---|
| 1 | `MOVE_TO_POINT` "Đến điểm A" | Robot | Lô 1 |
| 2 | `ANALYZE_VISION` "Có người?" (`PERSON_DETECTION` + `onDetect`) | Robot | Lô 1; Robot chụp và upload evidence, BE nhận diện khuôn mặt |
| 3 | `CHECK_IF` "Người lạ?" `recognition_status EQ "UNKNOWN"`, `onTrue: "CONTINUE"`, `onFalse: "Đến điểm B"` | Backend | Lô 1 kết thúc trước step này |
| 4 | `PLAY_AUDIO` "Cảnh báo bằng loa" | Robot | Nhánh — lô 2 |
| 5 | `PUSH_ALERT` "Báo người lạ" | Backend | Nhánh — chạy khi có kết quả step 4 |
| 6 | `MOVE_TO_POINT` "Đến điểm B" | Robot | Luồng chính — cùng lô 2 với step 4 (hoặc là lô 2 khi nhánh bị bỏ qua) |

Robot chạy lô 1 rồi chờ. BE đánh giá `CHECK_IF` sau khi phân tích khuôn mặt xong: người lạ → lô 2 = [4, 6]; người quen/không có người → step 4–5 `SKIPPED`, lô 2 = [6]. Mỗi `CHECK_IF` là một điểm Robot dừng chờ BE (độ trễ MQTT + phân tích khuôn mặt). Được kiểm chứng offline bởi `MissionPersonEvidenceIntegrationTest` (`aStrangerRunsTheBranchThenThePatrolGoesOn`, `aKnownPersonSkipsTheBranchAndThePatrolGoesOn`).

### E6. Failure handling

- Step FAILED → Mission FAILED, các Step còn lại `SKIPPED`, **trừ khi** Task `required = false` (Task FAILED, tiếp Task sau). **Lưu ý:** Robot hủy mọi step còn lại của cùng lô `WORKFLOW` sau một step lỗi (`PREVIOUS_STEP_FAILED`), nên `required = false` chỉ cứu được Backend step hoặc Robot step thuộc lô sau `CHECK_IF`.
- Khi Mission kết thúc mà Robot còn giữ step trong lô (ví dụ step trước lỗi), BE gửi `CANCEL` cho các step đó và ACK kết quả muộn **không** đổi kết quả Mission. Media đã đặt trước cho step không chạy/không thành công chuyển `FAILED`.
- Không có COMMAND_ACK/STEP_RESULT trước `expiresAt` → `RECONCILING`, Robot vẫn bị giữ; không tự gửi lệnh mới. STEP_RESULT muộn khớp vẫn settle step nhưng không chạy tiếp.
- Navigation: không còn lease 50 ms. `MOVE_TO_POINT` được gửi một lần; Robot tự dừng ở `timeout_seconds` (`NAVIGATION_EXECUTION_TIMEOUT`; step khác `EXECUTION_TIMEOUT`). `MOVE_TO_POINT` **không** bị `expiresAt` giới hạn nên không bao giờ nhận `INSUFFICIENT_EXECUTION_DEADLINE`; các step có ngân sách (`WAIT`, effect, `PATROL_ZONE`) thì có. Chi tiết ba mốc thời gian: E6.1.
- Robot chỉ chạy một Mission tại một thời điểm: `WORKFLOW` của Mission khác bị từ chối (`FULL_EXECUTION_BUSY_OR_FAULTED`) cho tới khi Mission hiện tại xong.
- Cancel: BE publish `CANCEL` cho **mọi** command đã gửi chưa xong (mỗi 500 ms, tối đa 10 s) → step đang chạy dừng, step đang xếp hàng không bắt đầu; Robot trả `FAILED` + `error = "CANCELED_BY_BACKEND"` → Mission `CANCELLED`.
- Robot step không còn chuẩn bị được khi tạo lô (ví dụ Endpoint bị deactivate sau khi start, hoặc BE restart với `FACE_ANALYSIS_ENABLED=false`): lô dừng tại step đó, các step trước vẫn được gửi và chạy. Khi tới lượt, step đó `FAILED` với thông điệp của handler rồi xử lý như mọi step lỗi (Mission `FAILED`, hoặc tiếp Task sau nếu `required = false`). `STEP_RESULT` dẫn tới việc tạo lô **luôn** được commit và có `RESULT_ACK`.
- `onDetect` với `FACE_ANALYSIS_ENABLED=false`: BE từ chối ngay lúc start (`409 FACE_ANALYSIS_DISABLED`, Mission giữ `QUEUED`, không gửi lệnh).
- `PATROL_ZONE`: một chặng Nav2 lỗi → step `FAILED` (`NAV2_EXECUTION_FAILED`, latch như `MOVE_TO_POINT`); Robot mất readiness giữa chặng hoặc chặng sau không còn được admit (ô không FREE, localization) → `PATROL_NAVIGATION_NOT_READY`; hết tổng ngân sách → `NAVIGATION_EXECUTION_TIMEOUT`. Đọc cảm biến/kiểm tra người lỗi hoặc quá hạn ở một Endpoint **không** làm hỏng tuần tra: giá trị đó là `null`. Ảnh đã upload được giữ kể cả khi step lỗi; Media đặt trước chưa dùng → `FAILED`.
- Pause/Resume: **không hỗ trợ** (API tồn tại nhưng trả `409 MISSION_PAUSE_UNSUPPORTED`).

#### E6.1. Ba mốc thời gian của `MOVE_TO_POINT`

Ba giá trị độc lập, **không** cộng vào nhau:

| Mốc | Giá trị | Ai đo | Ý nghĩa |
| --- | --- | --- | --- |
| **Execution timeout** | `timeout_seconds` — **1..600 s, mặc định 600** | Robot (Nav2 adapter) | Hạn chạy của **một** Nav2 Goal, tính **từ lúc Nav2 chấp nhận goal**. Không gồm thời gian chờ `COMMAND_ACK`, không gồm thời gian dò action server. |
| **COMMAND_ACK deadline** | **60 s** cố định | Backend (`expiresAt` của command) | Chỉ là cửa sổ giao message. Hết 60 s mà không có `COMMAND_ACK` → Mission `RECONCILING`, Robot **vẫn bị giữ**, BE **không** gửi lệnh mới và **không** hủy step. |
| **Transport expiry** | 1 s trên message `WORKFLOW` (MQTT message expiry), gửi lại mỗi 5 s tới khi có ACK | Broker | Chỉ là độ sống của một bản publish, không liên quan tới hai mốc trên. |

- Sau `COMMAND_ACK`, Backend **chỉ** chờ `STEP_RESULT` terminal. `expiresAt` trôi qua **không** làm BE hủy, gửi lại hay kết luận thay Robot; `STEP_RESULT` muộn vẫn settle step.
- Không có Mission overall deadline cố định.
- Gateway **không** đặt đồng hồ riêng cho `MOVE_TO_POINT` (`execution_bounded = false`): chỉ kết quả của Nav2 kết thúc step. Motor lease vẫn được gia hạn 1 s một nhịp trong suốt hành trình — lease **không** phải giới hạn thời gian đi.
- `PATROL_ZONE` giữ bound riêng **1..120 s mỗi chặng** vì ngân sách step nhân với số chặng và số điểm dừng (E7).

#### E6.2. Kết quả Cancel và Timeout

| Tình huống | `STEP_RESULT` | Mission |
| --- | --- | --- |
| Nav2 `SUCCEEDED` trước hạn | `SUCCEEDED`, `output = {"action":"MOVE_TO_POINT"}` | tiếp step sau |
| Hết `timeout_seconds` | `FAILED`, `error = "NAVIGATION_EXECUTION_TIMEOUT"` | `FAILED` |
| Nav2 lỗi khác (ABORTED, bị từ chối, server không có) | `FAILED`, `error = "NAV2_EXECUTION_FAILED"` | `FAILED` |
| User Cancel, Nav2 xác nhận | `FAILED`, `error = "CANCELED_BY_BACKEND"` | `CANCELLED` (chỉ khi Mission đang `CANCEL_REQUESTED`) |

- **Timeout khác Cancel.** Hết hạn thì Robot **tự yêu cầu** Nav2 cancel goal, nhưng kết quả báo về là một **failure** (`NAVIGATION_EXECUTION_TIMEOUT`), không bao giờ là `CANCELED_BY_BACKEND`. Chỉ CANCEL do Backend gửi mới dẫn tới Mission `CANCELLED`.
- **Không giả báo terminal.** Khi cancel chưa được Nav2 xác nhận (`cancel_accepted = false`, hoặc trạng thái cuối không về kịp), Robot **không** báo đã dừng thành công: kết quả vẫn là failure, goal được đánh dấu `goal_may_still_be_active` và owner bị latch.
- **Thu hồi motion trước.** Cả CANCEL và mọi failure đều zero motor lease **trước** khi yêu cầu Nav2 cancel; motor watchdog và RRC lease có timeout độc lập nên không bao giờ chờ Nav2 để dừng được motor.
- **Race**: Nav2 `SUCCEEDED` về trước khi timeout kịp cancel thì kết quả thành công được giữ. Một step cuối thành công vẫn thắng cuộc đua với cancel.

#### E6.3. Điều kiện chặn một Navigation goal mới

Chỉ **một** navigation execution tồn tại tại một thời điểm. Một goal mới bị chặn khi:

| Điều kiện | Cơ chế |
| --- | --- |
| Đã có Nav2 goal handle đang giữ | Adapter từ chối ngay (`active_goal = true`), **không** gửi goal thứ hai |
| Navigation execution trước đã latch fault | `FullRos.ready() = false`; `WORKFLOW` của Mission mới bị từ chối `FULL_EXECUTION_BUSY_OR_FAULTED` |
| Goal trước bị cancel mà Nav2 chưa xác nhận | Owner ở trạng thái `confirming`/`faulted`, không nhận goal mới |
| Trùng `commandId` (gửi lại, MQTT reconnect) | Journal nhận ra command cũ: ACK được phát lại, **không** chạy lại; `commandId` trùng nhưng input khác → `Rejected` |
| Chưa tới lượt trong lô | Chỉ step `RECEIVED` cũ nhất được chạy; step sau chờ terminal result của step trước |
| Mission khác đang chạy | `FULL_EXECUTION_BUSY_OR_FAULTED` |
| Teleop đang `ACTIVE`, localization chưa verified, ô goal không FREE, đang `SYNCING` | `FULL_ADMISSION_FAILED` (goal bị defer hoặc step `FAILED`) |

Trạng thái không xác định luôn **fail-closed**: Gateway restart khi còn row `RECEIVED`/`IN_FLIGHT` thì latch fault ngay lúc khởi tạo, và safety fencing **không** tự clear khi chưa xác minh được Nav2 đã thật sự rảnh.

### E7. PATROL_ZONE — tuần tra theo Endpoint của Zone

**Nguồn Endpoint.** `ZoneEndpointResolver` (BE) lấy các Endpoint `ACTIVE` đã gán cho Zone (D4), theo `zone_sequence_no`. Polygon Zone **không** được dùng: Endpoint nằm ngoài polygon nhưng đã gán vẫn được tuần tra, Endpoint nằm trong polygon nhưng chưa gán thì không. Zone chưa gán Endpoint nào → `PATROL_ZONE_NO_ENDPOINTS`; > 16 → `PATROL_ZONE_TOO_MANY_ENDPOINTS` (giới hạn để `COMMAND`/`STEP_RESULT` ≤ 4096 byte). Activation báo sớm các lỗi này; start Mission kiểm tra lại.

**Lộ trình.** Endpoint 1 → … → Endpoint N → quay về Endpoint 1 là xong một vòng (N = 1: chỉ đi tới Endpoint đó, không có chặng về). Mỗi chặng là một goal Nav2 `leg_timeout_seconds`, được admit lại ngay trước khi chạy (ô FREE, localization). Motor lease chỉ được gia hạn khi đang chạy chặng; đứng ở Endpoint thì lease = 0.

**Tại mỗi Endpoint** (trừ lần quay về): (1) READ_ENVIRONMENT **một mẫu** với `sensors` (≤ 5 s); (2) PERSON_DETECTION chờ người tối đa 3 s (`min_confidence` 0.6, `max_age_seconds` 2); có người → chụp BEST_SHOT 3 s và upload **một** JPEG vào Media đặt trước cho Endpoint đó (≤ 40 s), rồi đi tiếp. Không có nhận diện khuôn mặt cho ảnh tuần tra (Media `mediaSource = ROBOT_EVENT`, chưa phân loại nên tự xóa 7 ngày sau upload nếu không pin; Event `PATROL_ZONE_EVIDENCE`; xem ảnh qua `GET /api/media/event/{eventId}` / `download-url`). Trong lúc tuần tra Robot không chạy step khác và Sync Now không áp dụng được.

**Ngân sách.** Robot step timeout = (N + 1 nếu N ≥ 2) × `leg_timeout_seconds` + N × 53 s; BE `expiresAt` cộng thêm 15 s. Ví dụ 4 Endpoint, `timeoutSeconds` 60: 5 × 60 + 4 × 53 = 512 s.

**Output** — mỗi phần tử `stops` ứng với một Endpoint theo đúng thứ tự `waypoints`; `media_id` chỉ có ở Endpoint có người và phải là Media đặt trước của chính Endpoint đó, đã `AVAILABLE`; `person_detected` = có ít nhất một Endpoint có người. BE từ chối kết quả sai các quy tắc này (`MQTT_PAYLOAD_INVALID`, Mission không đổi).

```json
{"action":"PATROL_ZONE","person_detected":true,"stops":[
  {"smoke":120,"temperature":30.5,"humidity":null,"air_quality_raw":null,"person_count":0,"media_id":null},
  {"smoke":130,"temperature":30.75,"humidity":null,"air_quality_raw":null,"person_count":1,"media_id":3102},
  {"smoke":null,"temperature":null,"humidity":null,"air_quality_raw":null,"person_count":null,"media_id":null}]}
```

Endpoint thứ ba ở ví dụ: cả hai lần đọc lỗi nên toàn `null`. Sau `PATROL_ZONE` có thể đặt `CHECK_IF` `person_detected EQ true` → `PUSH_ALERT` (kiểm chứng offline: `MissionPatrolZoneIntegrationTest`).

### E8. Direct Goal, Initial Pose và trạng thái localization (BE IMPLEMENTED 2026-11-10, offline)

Hợp đồng đầy đủ (REST, MQTT `OPERATION`/`OPERATION_ACK`, telemetry `localization`): [navigation-ops-v1.md](navigation-ops-v1.md).

- **Direct Goal** (`/api/houses/{houseId}/robots/{robotId}/navigation/goals`): Mission một bước `NAVIGATE/MOVE_TO_POINT` do BE tạo và start trong cùng transaction, nguồn là Workflow hệ thống ẩn `SYSTEM_DIRECT_GOAL` (một/House, `triggerType = DIRECT_GOAL`). Mọi quy tắc E6.1–E6.3 giữ nguyên: một `WORKFLOW`, `COMMAND_ACK` 60 s, `timeout_seconds` 1..600 (mặc định 600), CANCEL, `NAVIGATION_EXECUTION_TIMEOUT` ≠ `CANCELED_BY_BACKEND`. Không đổi MQTT hay Robot.
- Kiểm tra BE trước khi tạo: Map READY đúng `mapId`, `originYaw = 0`, `x`,`y` trong raster (B3), ngoài Zone `KEEP_OUT` ACTIVE (biên tính là bên trong), không có Mission QUEUED/đang chạy, không có Teleop window. Robot vẫn kiểm tra ô FREE.
- **Initial Pose / Confirm** (`/localization/initial-pose`, `/localization/confirm`, OWNER): topic mới `{prefix}/operations` (QoS 1, expiry 10 s) và `{prefix}/operation-acks`. Subscription `operation-acks` bị từ chối chỉ log cảnh báo, không chặn navigation. Publish `/initialpose` không làm localization READY.
- `GET /api/robots/{id}/status` có thêm `localization` (null khi telemetry không có khóa; object field null + `live=false` khi Robot gửi `localization: null`).
- Robot (Gateway `operations`, telemetry `localization`) là PR riêng; schema `mqtt-v2.schema.json` do Robot sở hữu, sẽ đồng bộ sau.

### E9. Mapping Studio — mode, SLAM preview, lưu/áp dụng map (BE IMPLEMENTED 2026-11-10, offline)

Hợp đồng đầy đủ: [mapping-studio-v1.md](mapping-studio-v1.md). Không có migration; mọi trạng thái mới chỉ nằm trong bộ nhớ.

- **Telemetry `mode`** (tùy chọn, `null` hợp lệ): `mode` NAVIGATION|MAPPING, `state` ACTIVE|SWITCHING|FAILED, `activeMap`/`previousMap` stem hoặc null, `maps` ≤ 32 stem không trùng, `lastRequestId` UUID chữ thường hoặc null, `lastResult` `[A-Z0-9_]{1,80}` hoặc null, `ageMs` 0..60000. Sai một field → bỏ cả mẫu. `GET /api/robots/{id}/status`, `/api/houses/{h}/robots/status` và các event `robot.*` có thêm `mode` (+ `live`); đổi `mode` phát `robot.status.changed`.
- **Chặn theo mode:** Mission start, Direct Goal, Initial Pose và Confirm trả 409 `ROBOT_MODE_MAPPING` khi telemetry **còn mới** báo `mode = MAPPING` hoặc `state = SWITCHING`. Robot cũ (không có khóa), `mode: null` hoặc telemetry cũ → coi như NAVIGATION. Hàng đợi Mission giữ QUEUED (không bị FAILED) trong lúc Mapping.
- **REST (OWNER cho POST, thành viên ACTIVE cho GET)** dưới `/api/houses/{h}/robots/{r}`: `mapping/start` (409 `ROBOT_BUSY` khi có Mission QUEUED/đang chạy, `TELEOP_ACTIVE`, `ROBOT_MODE_MAPPING`), `mapping/stop` (thêm 409 `ROBOT_MODE_NAVIGATION`), `mapping/save {name}` (không kiểm Teleop), `maps/apply {name}` (409 `MAP_NOT_FOUND` khi danh mục telemetry < 32 tên không chứa name), `maps/rollback` (409 `NO_PREVIOUS_MAP` khi telemetry không có previousMap). `name` = `^[a-z][a-z0-9_]{2,47}$`, sai → 400 `MAP_NAME_INVALID`. Tất cả trả 202 `LocalizationRequestView` và dùng chung registry với `GET .../localization/requests/{requestId}`; kết quả cuối báo qua telemetry `mode.lastResult`.
- `GET mapping/status` → `{robotId, mode, preview{sequence,resolution,originX,originY,width,height,receivedAt,ageMs}|null, houseMap{mapId,robotMapKey,status}|null, mapMismatch}`; `GET mapping/preview` → PNG `no-store` (404 `MAPPING_PREVIEW_NOT_FOUND`); `GET mapping/saved-maps` → 3 bundle mới nhất `{name,width,height,resolution,originX,originY,receivedAt}`.
- **Gateway ingest** (`X-Robot-Gateway-Key`, Robot MQTT đã cấu hình, `Content-Type: image/x-portable-graymap`, PGM P5 8-bit ≤ 4 MiB, 1..2048 px khớp query): `POST /api/gateway/robots/{r}/mapping/preview` và `/mapping/saved-maps/{name}` → 204; 400 `MAPPING_PREVIEW_INVALID`, 401, 403 `GATEWAY_ROBOT_MISMATCH`, 409 `MAPPING_PREVIEW_STALE` (sequence ≤ bản đã lưu; gửi lại đúng bundle cũ → 204).
- **Promote** `POST mapping/saved-maps/{name}/promote` (OWNER): không có Mission QUEUED/đang chạy trong House → xóa Map cũ bằng đúng quy tắc `DELETE /api/maps/{id}` (409 `MAP_IN_USE` giữ nguyên khi còn Zone/Endpoint/Group, Robot gán `current_map_id` hoặc lịch sử) → import bundle qua importer hiện có (map YAML sinh tự động, endpoints/zones rỗng, `robotMapKey = mapName = name`) trong **một transaction**; Robot chưa có Map được gán Map mới. Thực tế: phải xóa Zone/Endpoint/Group và bỏ gán Robot (PATCH status INACTIVE + `detachInactiveRobots=true`) trước.
- Sau Apply Map: START bị cất đi; phải promote/import để Map của House khớp (`mapMismatch=false`), rồi Initial Pose + "Save as START" → `START_SAVED` → Confirm.
- *Đã thay bởi E10 (Multi-Map):* promote/register không còn xóa Map; `maps/apply`/`maps/rollback` theo Robot ủy quyền cho kích hoạt Map của House.

### E10. Multi-Map per House — Active Map, kích hoạt có xác nhận (BE IMPLEMENTED 2026-11-10, offline)

Hợp đồng: [multi-map-v1.md](multi-map-v1.md) (mục 5 là ghi chú Backend và JSON). Migration V63 (chưa áp dụng DB thật).

- House có nhiều Map và một **Active Map** (`house.active_map_id`, `previous_active_map_id`); Robot chỉ thuộc House. Zone/Endpoint/Group theo Map, cùng key (`EP_0001`) được phép trên hai Map. Workflow có `mapId` (NAVIGATE tra key trên Map đó).
- REST: `GET /api/houses/{h}/maps`, `GET .../maps/active` (404 `ACTIVE_MAP_NOT_SET`), `GET .../maps/activation`, OWNER `POST .../maps/{mapId}/activate` và `POST .../maps/rollback` (202 khi gửi `APPLY_MAP {name, imageSha256}`, 200 khi House chưa có Robot). Import thêm Map (409 `MAP_KEY_EXISTS`); `DELETE /api/maps/{id}` từ chối Active Map (409 `MAP_ACTIVE`).
- Cổng kích hoạt (409): `ROBOT_BUSY` (QUEUED/đang chạy/RECONCILING, kể cả Direct Goal), `TELEOP_ACTIVE`, `ROBOT_MODE_MAPPING`, `MAP_NOT_READY`, `MAP_HASH_UNKNOWN`, `MAP_ALREADY_ACTIVE`, `ACTIVATION_PENDING`; 503 `ROBOT_OPERATION_UNAVAILABLE`. Active Map chỉ đổi khi telemetry `mode` báo cùng `lastRequestId`, `MAP_APPLIED`, đúng `activeMap` và `activeMapSha256`; lỗi/180 giây không xác nhận → giữ Map cũ.
- Runtime: Mission start, Direct Goal, Initial Pose → 409 `ACTIVE_MAP_NOT_SET`, `ROBOT_MAP_MISMATCH` (telemetry còn mới báo map/hash khác), Mission có Workflow gắn Map khác → 409 `WORKFLOW_MAP_NOT_ACTIVE` trước khi gửi WORKFLOW; `mapId` của Direct Goal/Initial Pose phải là Active Map (`MAP_MISMATCH`).
- Telemetry `mode.activeMapSha256` (64 hex chữ thường hoặc null) là khóa tùy chọn; Robot cũ không gửi vẫn hợp lệ nhưng không thể xác nhận kích hoạt.

---

## F. World Model của Robot

### F1. World Model lưu gì (IMPLEMENTED — `robot_agent/configuration.py`, `world_model/*`)

| Dữ liệu | Có? | Nguồn |
|---|---|---|
| Map metadata (`MapModel(mapId, mapName, configVersion)`) | ✔ | snapshot |
| Zone enabled (polygon, type) | ✔ | snapshot |
| Endpoint enabled (x, y, yaw chuẩn hóa, type) | ✔ | snapshot |
| Endpoint Group | ✗ (luôn rỗng) | — |
| Route / Rules / AI settings / Workflow | ✗ | — |
| File bản đồ PGM/YAML | ✗ (không truyền); Robot đọc file local và so hash | Pi |
| START Pose | ✗ (file riêng) | Pi |

### F2. Lưu trữ & vòng đời

| Câu hỏi | Trả lời |
|---|---|
| Lưu ở đâu? | SQLite `$JOURNAL_DIR/configuration/state.sqlite3` (container `/var/lib/hsmibot-mqtt`), thư mục 700, file 600, UID 10001. Bảng `snapshots(slot active/previous)`, `receipts` (ACK outbox). |
| Persistent qua restart? | Có. Restart validate lại snapshot `active` với file map hiện tại; lỗi → `startup_error = MAP_MISMATCH`, navigation bị chặn, không gửi ACK APPLIED giả. |
| Đọc khi nào? | Khởi động Gateway + mỗi lần Sync thành công. **Không** tự lấy version mới nhất từ BE; chỉ xử lý request Sync Now thủ công. |
| Cập nhật lúc đang chạy? | Chỉ ở **idle boundary**: BE trả `DEFERRED` nếu Mission `RUNNING/PAUSED/CANCEL_REQUESTED/RECONCILING`; Robot cũng tự kiểm tra idle local. |
| Thành phần reload? | Chỉ con trỏ `RuntimeConfiguration.active` (WorldModelStore + ZoneManager). Không restart ROS node. |
| Nav2 map có đổi khi Sync? | **Không.** Sync không thay file map, không gọi map_server, không ghi START. |
| Sync OK nhưng Nav2 chưa sẵn sàng? | ACK vẫn `APPLIED` (cấu hình đã dùng được). Navigation readiness là trạng thái riêng: `navigation.graphReady/armed/faulted` trong telemetry và localization gate. |
| Xác minh an toàn? | Hash snapshot, schema, identity, hash file map, resolution/origin/size/frame, FREE cho endpoint enabled, polygon, convex. Lỗi → giữ LKG, ACK `SYNC_FAILED`/`MAP_MISMATCH`. |

### F3. Ba trạng thái cấu hình

| Trạng thái | Ở đâu | Đọc bằng |
|---|---|---|
| **Backend configuration** (đã lưu) | PostgreSQL `map/zone/endpoint`, `map.configuration_version` | `desiredVersion` trong status |
| **Robot local configuration** (đã nhận) | SQLite `snapshots.active` trên Pi | Log `config_version` của FULL Gateway |
| **Applied configuration** (đang dùng) | `RuntimeConfiguration.active` trong process Gateway; BE ghi `robot.applied_configuration_version` khi nhận ACK APPLIED | `appliedVersion` trong status |

Ba giá trị **có thể khác nhau**: sau SAVE (`desired > applied`), sau khi Robot mất store (`applied = null`), hoặc khi ACK chưa tới BE (Robot đã áp dụng nhưng BE còn `SYNCING`).

### F4. Ngăn Navigation khi chưa sẵn sàng (IMPLEMENTED — Robot)

Goal chỉ được dispatch khi **tất cả** đúng: graph FULL sẵn sàng, không có goal/effect khác, không fault, `navigation_permitted` (không `SYNCING`, target là ô FREE trên map chính thức — **không** cần store đã sync), localization ready (START hợp lệ + AMCL ACTIVE + pose/scan/TF fresh + operator xác nhận trong phiên qua `/full/verify_localization`). Navigation đang chạy bị dừng nếu con trỏ World Model đổi (một Sync được áp dụng giữa chừng). Một navigation lỗi chỉ dừng Mission của nó; Mission sau tự xóa fault khi Nav2 đã idle.

---

## G. Sync Now

### G0. Hiện trạng

| Thành phần | Status | Source |
|---|---|---|
| BE schema V48 | **IMPLEMENTED** (chưa xác nhận đã chạy trên DB VPS → **UNVERIFIED**) | `V48__manual_robot_configuration_sync.sql` |
| BE user API status/sync | **IMPLEMENTED** | `configsync/api/ConfigurationSyncController.java` |
| BE gateway API pending/claim/snapshot/ack | **IMPLEMENTED** | `configsync/api/ConfigurationSyncGatewayController.java` |
| BE MQTT notification | **IMPLEMENTED** (`MQTT_ENABLED=true`) | `configsync/service/ConfigurationSyncNotifier.java` |
| Robot worker | **IMPLEMENTED** trong FULL Gateway | `robot_mqtt_gateway/config_sync.py` |
| Robot parser/World Model | **IMPLEMENTED** | `robot_agent/configuration.py` |
| Robot topic config-sync đúng v2 | **IMPLEMENTED từ `d6e2ec6`** (trước đó subscribe sai `hsmibot/v2/config-sync/requests`) | `full_transport.py` |
| Web panel | **IMPLEMENTED** (SLAM Studio, map Backend thật) | `ConfigurationSyncPanel.tsx`, `configurationTracker.ts` |
| Mobile | Không có | — |
| Broker ACL, Pi env, gateway key | Template có; live **UNVERIFIED** | `deploy/mqtt/acl.example`, Robot `ops/bringup/config-sync.env.example` |

### G1. Sync Now đồng bộ dữ liệu gì

| Nhóm | Cần Sync? | BE lưu | Robot lưu | Định dạng truyền | Validate | Áp dụng | Restart? | Status |
|---|---|---|---|---|---|---|---|---|
| Map metadata | ✔ (để xác minh identity) | `map` | snapshot | JSON (HTTPS) | hash + metadata so với file local | idle | Không | IMPLEMENTED |
| Map files PGM/YAML | ✗ | `MAP_STORAGE_ROOT` | file local Pi | **không truyền** | SHA-256 | — | Đổi map cần provision thủ công + restart bringup | Thủ công |
| Zone polygons | ✔ | `zone.boundary_data` | snapshot → ZoneModel | JSON | polygon, convex, biên | idle | Không | IMPLEMENTED (metadata) |
| Operating geofence | — | — | — | — | — | — | — | Không có |
| Restricted zones | ✔ (dưới dạng `KEEP_OUT`) | `zone` | snapshot | JSON | như Zone | idle | Không | Không enforce |
| Endpoints/Waypoints | ✔ | `endpoint` | snapshot → EndpointModel | JSON | FREE, biên, yaw | idle | Không | IMPLEMENTED |
| START Pose | ✗ | — | `start-pose.json` | — | `start_pose.py` | bringup | Có (bringup) | Local |
| Nav2 params | ✗ | — | `nav2_params.yaml` | — | — | bringup | Có | Local |
| Workflow definitions | ✗ | `workflow*` | — | — | — | — | — | Không cần: Robot chỉ thực thi COMMAND |
| AI/Recognition settings | ✗ | Face embedding ở BE | — | — | — | — | — | Ngoài snapshot |
| Endpoint Groups | ✗ | `endpoint_group` | — | — | — | — | — | Không có contract Robot |
| Runtime settings | ✗ | — | env/config Pi | — | — | — | — | Không có |

Giao thức thực tế: **full snapshot** (Map metadata + toàn bộ Zone + toàn bộ Endpoint của Map, gồm cả `enabled=false`), tải qua HTTPS; MQTT chỉ là "chuông báo".

### G2. Backend lưu gì (IMPLEMENTED — V48)

| Field yêu cầu | Cột thực tế |
|---|---|
| Robot ID | `robot_configuration_sync.robot_id` |
| Map ID | `robot_configuration_sync.map_id` |
| Configuration revision (desired) | `map.configuration_version` |
| Revision của request | `robot_configuration_sync.config_version` |
| Nội dung snapshot | `robot_configuration_sync.snapshot_json` (text, ≤ 2 MiB) |
| Checksum | `snapshot_sha256` (bytes snapshot), `configuration_hash` (dữ liệu, không gồm request/time/version) |
| requestedAt | `created_at`, `created_by_account_id` |
| completedAt | `completed_at` |
| Sync status | `status` ∈ `PENDING_SYNC, DEFERRED, SYNCING, APPLIED, SYNC_FAILED, MAP_MISMATCH` |
| Applied revision | `robot.applied_configuration_version`, `applied_configuration_hash`, `applied_configuration_request_id`, `configuration_synced_at` |
| Error | `error_code` (≤ 64, `[A-Z0-9_]`), `ack_fingerprint`, `last_notified_at` |
| Ràng buộc | Unique index: tối đa **một request pending** mỗi Robot |

Không có cột error message tự do; FE hiển thị `lastSyncError` là **mã lỗi**.

### G3. JSON payloads (fixture thật — `docs/contracts/config-sync-v1/*`, byte-identical ở 3 repo)

IDs/tọa độ trong fixture là dữ liệu tổng hợp.

**1. FE Sync request** — `POST /api/houses/{houseId}/robots/{robotId}/configuration/sync`, **không có body** → `202`:

```json
{"data":{"robotId":9,"mapId":3,"mapName":"Offline contract fixture","desiredVersion":8,"appliedVersion":7,"status":"ROBOT_OFFLINE","requestId":"00000000-0000-4000-8000-000000000081","pendingRequestId":"00000000-0000-4000-8000-000000000081","requestStatus":"PENDING_SYNC","lastSyncAt":null,"lastSyncError":null,"robotOnline":false}}
```

**2. MQTT notification** — topic `hsmibot/v2/robots/hsmibot/config-sync/requests`, QoS 1, non-retained, expiry 30 s:

```json
{"configVersion":8,"requestId":"00000000-0000-4000-8000-000000000081","robotId":9,"schemaVersion":1,"snapshotSha256":"fc046ae423a0a37ede5dbbdaec2e70cef96ae94338efcc82721dcc9d5dec4b01","type":"CONFIG_SYNC_REQUEST"}
```

**3. Gateway pending/claim** — `GET …/pending`, `POST …/requests/{requestId}/claim` → `ConfigurationPendingResponse`:

```json
{"data":{"schemaVersion":1,"robotId":9,"requestId":"00000000-0000-4000-8000-000000000081","configVersion":8,"snapshotSha256":"fc046ae4…4b01","status":"SYNCING"}}
```

`data: null` khi không có request. Claim trả `DEFERRED` nếu Mission đang bận.

**4. Configuration snapshot** — `GET …/requests/{requestId}/snapshot` (raw JSON, SHA-256 của chính bytes này = `snapshotSha256`):

```json
{
  "configVersion": 8,
  "configuration": {
    "endpoints": [
      {"enabled": true, "frameId": "map", "id": 21, "key": "FIXTURE_WAYPOINT", "mapId": 3,
       "name": "Synthetic waypoint", "type": "WAYPOINT", "x": -1.145, "y": 2.3550000000000004, "yaw": 0}
    ],
    "map": {
      "frameId": "map", "height": 76, "imageSha256": "bf8663fc…f9eb8", "mapId": 3,
      "mapKey": "map_classroom_3_20261023", "mapName": "Offline contract fixture",
      "origin": [-1.27, -1.32, 0], "resolution": 0.05, "status": "READY", "width": 109,
      "yamlSha256": "c9b9daef…a5a22"
    },
    "zones": [
      {"enabled": true, "frameId": "map", "id": 11, "key": "FIXTURE_ZONE", "mapId": 3, "name": "Synthetic zone",
       "polygon": [{"x": -1.15, "y": 2.35}, {"x": -1.14, "y": 2.35}, {"x": -1.14, "y": 2.36}, {"x": -1.15, "y": 2.36}],
       "type": "SPEED", "wallFollowingEnabled": false}
    ]
  },
  "configurationHash": "4d5edfb1…144a",
  "generatedAt": "2026-10-30T00:00:00Z",
  "mapId": 3, "mapName": "Offline contract fixture",
  "requestId": "00000000-0000-4000-8000-000000000081",
  "robotId": 9, "schemaVersion": 1
}
```

(Bản trên được định dạng, rút gọn hash và làm tròn tọa độ polygon để dễ đọc — **không** dùng để tính SHA-256. File thật `snapshot.json` là một dòng, key sắp xếp alphabet, số BigDecimal `stripTrailingZeros`, ví dụ `2.3500000000000005`.)

**5. Robot ACK** — `POST …/requests/{requestId}/ack`:

Thành công:

```json
{"appliedVersion":8,"configVersion":8,"errorCode":null,"requestId":"00000000-0000-4000-8000-000000000081","robotId":9,"snapshotSha256":"fc046ae4…4b01","status":"APPLIED"}
```

Thất bại (giữ LKG version 7):

```json
{"appliedVersion":7,"configVersion":8,"errorCode":"WAYPOINT_INVALID","requestId":"00000000-0000-4000-8000-000000000081","robotId":9,"snapshotSha256":"fc046ae4…4b01","status":"SYNC_FAILED"}
```

Receipt BE: `{"data":{"requestId":"…","status":"APPLIED","appliedVersion":8}}`.

**6. Status query** — `GET /api/houses/{houseId}/robots/{robotId}/configuration/status` (fixture `status.json` ở trên). `status` tổng hợp:

| `status` | Khi nào |
|---|---|
| `APPLIED` | Có ACK APPLIED cùng Map và `appliedVersion == desiredVersion` |
| `PENDING_SYNC` | Có thay đổi chưa sync, hoặc request đang chờ và Robot online |
| `ROBOT_OFFLINE` | Request `PENDING_SYNC` và không có telemetry trong 5 s |
| `DEFERRED` | Robot bận Mission, request vẫn pending |
| `SYNCING` | Robot đã claim, đang áp dụng (fence Mission mới) |
| `SYNC_FAILED` / `MAP_MISMATCH` | Request gần nhất thất bại |

Mã lỗi Robot có thể gửi: `CONFIG_INVALID`, `SCHEMA_UNSUPPORTED`, `MAP_MISMATCH`, `WAYPOINT_INVALID`, `ZONE_INVALID`, `VERSION_CONFLICT`, `LOCAL_STORAGE_ERROR`, `APPLY_FAILED`.

### G4. An toàn đồng bộ

| Câu hỏi | Hành vi hiện tại |
|---|---|
| Gửi khi Robot offline? | Được tạo request; giữ `PENDING_SYNC` (FE thấy `ROBOT_OFFLINE`). Robot tự `GET pending` khi khởi động/reconnect. BE nhắc lại notification ≥ 5 s/lần chỉ cho request pending. |
| Robot không nhận? | Request ở pending **vô thời hạn** (không timeout tự hủy). OWNER bấm lại chỉ trả về request cũ. |
| Validation fail? | Robot giữ cấu hình cũ (LKG), ACK `SYNC_FAILED`/`MAP_MISMATCH` + `errorCode`. Sửa dữ liệu rồi Sync Now mới (UUID mới). |
| Mất MQTT giữa chừng? | MQTT chỉ là hint; claim/snapshot/ACK đi HTTPS. ACK lưu trong SQLite outbox, retry tới khi BE nhận. |
| Revision mới < revision đã áp dụng? | Robot từ chối `VERSION_CONFLICT`; cùng version khác hash cũng từ chối. BE từ chối ACK có `appliedVersion` lạ (`CONFIG_APPLIED_VERSION_MISMATCH`). |
| Map ID không khớp? | BE claim/ACK: `409 MAP_MISMATCH` nếu Robot đã gán Map khác; Robot: `MAP_MISMATCH` nếu hash/metadata lệch file local. |
| Robot đang Navigation? | BE claim → `DEFERRED`; Robot tự kiểm tra idle → `DEFERRED`. **Không cấu hình nào được áp dụng giữa Mission.** Target của Mission nằm trong payload `GatewayCommand`, không phụ thuộc snapshot Sync. |
| Rollback? | Robot giữ slot `previous` trong SQLite, nhưng **không có API rollback**. MVP: sửa dữ liệu và Sync lại. |
| Sync thành công = sẵn sàng Navigation? | **Không**, và Sync cũng **không bắt buộc** cho Navigation (xem 0.2, 0.4, F4). |
| Map đang `SYNCING` có bị đổi? | BE chặn deactivate Map khi có request `SYNCING` (`MAP_ACTIVE_USAGE`). |

### G5. UI FE cho Sync Now (IMPLEMENTED — `ConfigurationSyncPanel.tsx`)

| Yêu cầu | Hiện trạng |
|---|---|
| Nút Sync Now | ✔ chỉ OWNER; disable khi đang gửi hoặc có `pendingRequestId` |
| Trạng thái chưa đồng bộ/đang/thành công/thất bại | ✔ badge tiếng Việt kèm mã enum |
| Thời điểm Sync gần nhất | ✔ `lastSyncAt` |
| Revision Backend / Robot | ✔ `Backend: desiredVersion · Robot: appliedVersion` |
| Error message | ✔ `lastSyncError` dịch sang tiếng Việt (`ERROR_TRANSLATIONS`) kèm mã |
| Polling | ✔ 2 s, dừng khi terminal/unmount/2 phút |
| Robot offline | ✔ thông báo |
| Mount | Chỉ khi map là map Backend thật (không phải sample) |

---

## H. REST API Contract

### H1. Quy ước chung (IMPLEMENTED)

- Base path `/api`. Auth: `Authorization: Bearer <JWT>` cho user API; `X-Robot-Gateway-Key` cho `/api/gateway/**` (JWT người dùng **không** thay thế được).
- Success envelope: `{"data": …}` (`common/api/ApiResponse.java`). **Ngoại lệ:** danh sách Mission/Mission events/Alert trả `Page` trực tiếp; `GET /api/media/{id}/download-url` trả `{url, expiresAt}` trực tiếp.
- Error envelope: `{"code": "…", "message": "…", "fieldErrors": {…}}` (`ApiError`). Validation DTO → `400 VALIDATION_FAILED` với `fieldErrors`.
- Optimistic lock → `409 REVISION_CONFLICT`; ràng buộc DB → `409 DATA_CONFLICT`.
- Quyền: OWNER quản lý Map/Zone/Endpoint/Workflow/Sync; MEMBER ACTIVE chỉ đọc (và tạo/điều khiển Mission của mình). ADMIN không có quyền House.

### H2. Bảng API liên quan

| Method | Path | Purpose | Request DTO | Response DTO | Status |
|---|---|---|---|---|---|
| POST | `/api/houses/{houseId}/map/import` | Import Map (multipart: `mapName`, `pgmFile`, `mapYamlFile`, `endpointsYamlFile`, `zonesYamlFile`) | multipart | `MapView` 201 | IMPLEMENTED |
| GET | `/api/houses/{houseId}/map` | Lấy Map của House | — | `MapView` | IMPLEMENTED |
| GET | `/api/maps/{mapId}` | Lấy Map | — | `MapView` | IMPLEMENTED |
| PUT | `/api/maps/{mapId}` | Đổi tên | `MapNameRequest` | `MapView` | IMPLEMENTED |
| GET | `/api/maps/{mapId}/image` | PNG (Bearer, không public) | — | `image/png` | IMPLEMENTED |
| GET | `/api/maps/{mapId}/export` | ZIP endpoints/zones YAML (không phải sync) | — | ZIP | IMPLEMENTED |
| GET | `/api/maps/{mapId}/dependencies` | Phụ thuộc trước deactivate/delete | — | `MapDependencies` | IMPLEMENTED |
| PATCH | `/api/maps/{mapId}/status` | Deactivate | `MapStatusRequest` | `MapView` | IMPLEMENTED |
| DELETE | `/api/maps/{mapId}` | Xóa Map trống | — | `Deleted` | IMPLEMENTED |
| GET/POST | `/api/maps/{mapId}/zones` | List/tạo Zone | `ZoneCreateRequest` | `ZoneView[]` / `ZoneView` 201 | IMPLEMENTED |
| GET/PUT/DELETE | `/api/maps/{mapId}/zones/{zoneId}` | Đọc/sửa/xóa Zone (xóa gỡ liên kết Endpoint) | `ZoneUpdateRequest` | `ZoneView` / `Deleted` | IMPLEMENTED |
| GET/PUT | `/api/maps/{mapId}/zones/{zoneId}/endpoints` | Đọc / thay danh sách Endpoint tuần tra của Zone theo thứ tự (D4) | `ZoneEndpointsRequest` | `EndpointView[]` | IMPLEMENTED (PR #45) |
| GET/POST | `/api/maps/{mapId}/endpoints` | List/tạo Endpoint | `EndpointCreateRequest` | `EndpointView[]` / `EndpointView` 201 | IMPLEMENTED |
| GET/PUT/DELETE | `/api/maps/{mapId}/endpoints/{endpointId}` | Đọc/sửa/xóa Endpoint | `EndpointUpdateRequest` | `EndpointView` / `Deleted` | IMPLEMENTED |
| GET/POST/PUT/DELETE | `/api/maps/{mapId}/endpoint-groups[/{groupId}[/members]]` | Group | `EndpointGroupRequest`, `GroupMembersRequest` | `EndpointGroupView` | IMPLEMENTED (không sync) |
| GET | `/api/houses/{houseId}/robots/{robotId}/configuration/status` | Trạng thái Sync | — | `ConfigurationStatusResponse` | IMPLEMENTED |
| POST | `/api/houses/{houseId}/robots/{robotId}/configuration/sync` | Sync Now | — | `ConfigurationStatusResponse` 202 | IMPLEMENTED |
| GET | `/api/gateway/robots/{robotId}/configuration-sync/pending` | Robot khôi phục request | — | `ConfigurationPendingResponse` | IMPLEMENTED |
| POST | `…/configuration-sync/requests/{requestId}/claim` | Robot claim idle | `{}` tùy chọn | `ConfigurationPendingResponse` | IMPLEMENTED |
| GET | `…/configuration-sync/requests/{requestId}/snapshot` | Tải snapshot | — | raw JSON | IMPLEMENTED |
| POST | `…/configuration-sync/requests/{requestId}/ack` | ACK kết quả | `Ack` | `ConfigurationAckResponse` | IMPLEMENTED |
| POST | `/api/houses/{houseId}/robots` | Đăng ký Robot (gán Map READY) | `RobotCreateRequest` | `RobotView` 201 | IMPLEMENTED |
| GET | `/api/houses/{houseId}/robots` | List Robot | — | `RobotView[]` | IMPLEMENTED |
| GET | `/api/robots/{robotId}/status` | Online/pose/pin/navigation/plan | — | `RobotStatus` | IMPLEMENTED |
| GET | `/api/houses/{houseId}/robots/status` | Status mọi Robot | — | `RobotStatus[]` | IMPLEMENTED |
| GET | `/api/robots/{robotId}/camera/stream` | MJPEG relay, `multipart/x-mixed-replace; boundary=hsmibotframe`, mỗi part `image/jpeg` + `Content-Length`; Bearer JWT + House `LIVE_VIEW`; độc lập Workflow/Mission/MQTT | — | stream | IMPLEMENTED |
| GET | `/api/robots/{robotId}/camera/status` | Trạng thái camera: `AVAILABLE` (đang relay frame) / `STREAM_UNAVAILABLE` (Robot trả lời `GET /health`, chưa có viewer) / `CAMERA_DISCONNECTED` (không trả lời `/health`); dùng probe `/health` có giới hạn thời gian, không suy ra từ cấu hình | — | `CameraStatusDto` | IMPLEMENTED |
| upstream | Robot `GET /stream`, `GET /health` tại cổng `8081` | Header bắt buộc `X-Robot-Camera-Key: <shared-secret>` (≥16 ký tự, so sánh constant-time); chỉ qua Tailscale `100.64.0.0/10`; BE không bao giờ để FE thấy URL/secret này | — | MJPEG `boundary=frame` / `ok` | IMPLEMENTED |
| GET | `/api/robots/{robotId}/capabilities` | — | — | — | **Không tồn tại ở BE**; FE `main` không còn gọi |
| CRUD | `/api/houses/{houseId}/workflows[/{workflowId}]` | Workflow definition | `WorkflowRequest` | `WorkflowView` | IMPLEMENTED |
| POST | `…/workflows/{workflowId}/versions`, `/validate`, `/activate`, `/deactivate`, `/archive` | Lifecycle | — | `WorkflowView` / `ValidationView` | IMPLEMENTED |
| CRUD | `…/workflows/{workflowId}/tasks[/{taskId}]`, `/tasks/order` | Task | `WorkflowTaskRequest`, `WorkflowOrderRequest` | `TaskView` | IMPLEMENTED |
| CRUD | `…/tasks/{taskId}/steps[/{stepId}]`, `/steps/order` | Step | `WorkflowStepRequest` | `StepView` | IMPLEMENTED |
| GET | `/api/step-types`, `/api/step-types/{stepType}` | Catalog | — | `StepTypeView` | PARTIAL (field NAVIGATE sai) |
| GET | `/api/workflow-capabilities` | Capability + `executable` | — | `Capabilities` | IMPLEMENTED |
| POST | `/api/houses/{houseId}/missions` | Tạo Mission (`Idempotency-Key` header) | `MissionDtos.Create` | `MissionDtos.View` 201 | IMPLEMENTED |
| GET | `/api/houses/{houseId}/missions` | List | — | Page trực tiếp | IMPLEMENTED |
| GET | `/api/missions/{missionId}` | Chi tiết | — | `View` | IMPLEMENTED |
| POST | `/api/missions/{missionId}/start` | Start | — | `View` | IMPLEMENTED |
| POST | `/api/missions/{missionId}/cancel` | Cancel | `?reason=` | `View` | IMPLEMENTED |
| POST | `/api/missions/{missionId}/pause`, `/resume` | — | — | `409 MISSION_PAUSE_UNSUPPORTED` | Không hỗ trợ |
| GET | `/api/missions/{missionId}/execution` | Task/Step/output/error | — | `Detail` | IMPLEMENTED |
| GET | `/api/houses/{houseId}/mission-events` | Sự kiện | — | Page trực tiếp | IMPLEMENTED |
| GET | `/api/media/{id}/download-url`, `/api/media/event/{eventId}` | Media | — | `{url,expiresAt}` / list | IMPLEMENTED |
| POST | `/api/gateway/robots/{robotId}/media/{mediaId}/upload` | Robot upload media | multipart | `{data:…}` | IMPLEMENTED |
| WS | `/ws` | STOMP realtime (H4) | — | `RealtimeEvent` | IMPLEMENTED |

### H3. Chi tiết API quan trọng

**`GET /api/houses/{houseId}/map`** — Bearer, MEMBER ACTIVE. `200`:

```json
{"data":{"mapId":3,"houseId":10,"mapName":"Lớp học","robotMapKey":"map_classroom_3_20261023","frameId":"map","status":"READY","resolution":0.05,"originX":-1.27,"originY":-1.32,"originYaw":0,"width":109,"height":76,"imageUrl":"/api/maps/3/image"}}
```

`404 MAP_NOT_FOUND` khi House chưa có Map. `imageUrl` cần Bearer (FE tải blob). (`mapId`, `houseId` minh họa; metadata khớp map chính thức.)

**`POST /api/maps/{mapId}/zones`** — OWNER. `201`; lỗi: `400 VALIDATION_FAILED`, `400 INVALID_POLYGON`, `400 ZONE_NOT_CONVEX`, `400 ZONE_OVERLAP`, `400 COORDINATE_OUT_OF_BOUNDS`, `400 INVALID_MAP_METADATA` (frame), `403 HOUSE_OWNER_REQUIRED`, `404 MAP_NOT_FOUND`, `409 DUPLICATE_KEY`. Source: `MappingController.java`, `MappingService.java`, `MapGeometry.java`.

**`POST /api/maps/{mapId}/endpoints`** — OWNER. `201`; lỗi: `400 VALIDATION_FAILED`, `400 COORDINATE_OUT_OF_BOUNDS`, `400 INVALID_MAP_METADATA`, `403`, `404`, `409 DUPLICATE_KEY`.

**`POST /api/houses/{houseId}/robots/{robotId}/configuration/sync`** — OWNER ACTIVE. `202`. Lỗi: `404 ROBOT_NOT_FOUND`, `409 ROBOT_MAP_UNAVAILABLE` (Robot chưa gán Map READY), `409 CONFIG_SYNC_UNAVAILABLE` (robotId ≠ `MQTT_ROBOT_DATABASE_ID`), `409 CONFIG_SNAPSHOT_TOO_LARGE`, `409 CONFIG_SYNC_CONFLICT`, `503 MAP_STORAGE_UNAVAILABLE`.

**`POST /api/houses/{houseId}/missions`** — ACTIVE member; header `Idempotency-Key`. Body:

| Field | Type | Required | Validation |
|---|---|---|---|
| `robotId` | long | ✔ | Robot thuộc House |
| `workflowId` | long | ✔ (runtime) | Workflow cùng House; không ACTIVE → `409 WORKFLOW_NOT_ACTIVE` |
| `name` | string | ✔ | ≤ 255 |
| `type` | string | ✔ | ≤ 64 (Workflow quyết định type hiệu lực) |
| `priority` | int | — | 0..100 |
| `triggerType` | string | — | mặc định `MANUAL`; MEMBER chỉ `MANUAL` |
| `targetX`, `targetY` | number | — | **bị từ chối** `400 MISSION_PARAMETERS_DENIED` (tọa độ lấy từ Workflow snapshot) |

```json
{"robotId":9,"workflowId":42,"name":"Tuần tra minh họa","type":"PATROL","priority":0,"triggerType":"MANUAL"}
```

**`POST /api/missions/{missionId}/start`** — lỗi chính: `409 MISSION_INVALID_TRANSITION`, `409 WORKFLOW_NOT_EXECUTABLE`, `409 WORKFLOW_ACTION_NOT_EXECUTABLE`, `409 WORKFLOW_STATIC_CONFIG_INVALID`, `503 ROBOT_EXECUTION_UNAVAILABLE`, `409 NAVIGATION_DISABLED`, `409 CONFIG_SYNC_IN_PROGRESS`, `409 ROBOT_MAP_UNAVAILABLE`, `409 WORKFLOW_ENDPOINT_NOT_FOUND`, `409 NAVIGATION_FRAME_UNSUPPORTED`, `409 NAVIGATION_TIMEOUT_UNSUPPORTED`, `409 NAVIGATION_TARGET_INVALID`. Mission vẫn `QUEUED` khi bị từ chối. `ROBOT_CONFIGURATION_NOT_APPLIED` và `MAP_MISMATCH` **không còn** được trả ở đây (chỉ còn `MAP_MISMATCH` trong luồng Sync).

**`GET /api/missions/{missionId}/execution`** — `Detail{missionId, status, snapshot, context, tasks[{id,name,sequenceNo,status}], steps[{id,taskId,sequenceNo,type,action,status,inputData,outputData,errorMessage,startedAt,completedAt}]}`. `inputData`/`outputData` là **chuỗi JSON**. Cần quyền HISTORY của House.

**`GET /api/robots/{robotId}/status`** — `RobotStatus{robotId, online, source: MQTT|DATABASE, lastSeenAt, sentAt, pose{frameId,x,y,yaw,ageMs}, batteryMillivolts, batteryVoltage, batteryLevel, navigation{armed,faulted,graphReady}, plan{frameId,ageMs,points[{x,y}]}, environment}`. `online` = có telemetry trong 5 s; **chỉ để hiển thị, không cấp quyền điều khiển.**

`environment` (BE IMPLEMENTED; Robot publisher và FE consumer **chưa**) = `null` khi BE chưa từng nhận trường `environment` cho robot đó và luôn `null` khi `source = DATABASE`; ngược lại `{receivedAt, sampleAgeMs, mq2RawAdc, mq135RawAdc, temperatureC, humidityPct}` với mỗi sensor là `{status: LIVE|STALE|UNAVAILABLE, value, unit: ADC_COUNT|CELSIUS|PERCENT, metric: SMOKE|AIR_QUALITY|TEMPERATURE|HUMIDITY, ageMs}`. `value = null` ⇔ `UNAVAILABLE`; **null không bao giờ là 0**, và `STALE` không bao giờ là NORMAL. Hợp đồng đầy đủ: [environment-telemetry-v1.md](environment-telemetry-v1.md).

### H4. Realtime STOMP (IMPLEMENTED — `realtime/*`, FE `realtimeClient.ts`, `useHouseRealtime.ts`)

- Endpoint: WebSocket thuần `/ws` (không SockJS), origin theo cấu hình allowed origins của auth. Heartbeat 10 s / 10 s.
- `CONNECT` phải có header `Authorization: Bearer <JWT>` (hoặc `access-token: <JWT>`); thiếu/sai → `UNAUTHORIZED`.
- `SUBSCRIBE` chỉ cho `/topic/houses/{houseId}/robot`, `/topic/houses/{houseId}/missions`, `/topic/houses/{houseId}/alerts`, và người dùng phải là thành viên House (`FORBIDDEN` nếu không).
- `SEND` qua WebSocket/STOMP: Mở riêng đích `/app/houses/{houseId}/teleop` cho lệnh lái Teleop thời gian thực. Payload Teleop là `{ linearX, angularZ, robotId?, sessionId, sequence }` — `sessionId` (1..64 ký tự) và `sequence` (tăng dần, ≥ 0) **bắt buộc** ở cả STOMP và REST. Backend xác thực quyền thành viên qua JWT CONNECT và forward tức thời ra MQTT `hsmibot/v2/robots/hsmibot/teleop`. Mọi đích SEND khác vẫn chặn bằng `CLIENT_SEND_DENIED`. FE Web dùng đường REST `POST /api/houses/{houseId}/teleop` để nhận được lỗi fail-closed; chỉ REST trả về mã lỗi.
- Teleop fail-closed: Backend **không** trả `2xx` nếu không publish được. `409 TELEOP_SESSION_BUSY` (Robot đang do phiên khác điều khiển), `409 TELEOP_SEQUENCE_REPLAY` (lệnh cũ/trùng), `409 ROBOT_BUSY` (đang có Mission), `503 TELEOP_UNAVAILABLE` (kênh MQTT chưa sẵn sàng), `400 VELOCITY_LIMIT_EXCEEDED`. Lệnh STOP (`linearX=0, angularZ=0`) luôn được nhận: không bị chặn bởi sequence, phiên khác hay Mission đang chạy, và giải phóng quyền điều khiển.
- `GET /api/houses/{houseId}/teleop/status?sessionId=...` trả ACK mới nhất Robot gửi về: `{sessionId, sequence, accepted, status, observedAt}`; `status = "PENDING"` khi chưa có ACK.
- Payload `RealtimeEvent{eventId, eventType, timestamp, houseId, missionId, robotId, data}`. Sự kiện Mission/Alert được gửi **sau commit**.

| Kênh | `eventType` | `data` |
|---|---|---|
| `missions` | `mission.status.changed` | `{status, errorMessage}` |
| `missions` | `mission.step.started`, `mission.step.completed`, `mission.step.failed` | `{stepId, action, status, errorMessage?}` |
| `robot` | `robot.telemetry.updated`, `robot.position.updated` (khi có pose), `robot.status.changed` (telemetry đầu tiên, `navigation` đổi, hoặc chuyển offline) | `{online, source, pose, batteryMillivolts, batteryLevel, navigation, plan, environment}` |
| `robot` | `robot.environment.updated` (có mẫu môi trường mới, hoặc sweep nền của BE thấy tuple LIVE/STALE/UNAVAILABLE đổi — **không cần telemetry mới**) | như trên; đọc `data.environment` |
| `alerts` | `alert.created` | `{alertId, type, severity, title, status}` |

STOMP chỉ để cập nhật UI nhanh; khi reconnect, FE vẫn phải đọc lại trạng thái qua REST (`/api/missions/{id}/execution`, `/api/houses/{houseId}/robots/status`).

---

## I. MQTT Contract

### I1. Kết nối & phiên bản

- MQTT 5 over TLS (`ssl://`), broker Mosquitto trên VPS qua Tailscale. BE: `MQTT_URI`, `MQTT_TOPIC_PREFIX=hsmibot/v2/robots/hsmibot` (mặc định). Robot: `topic_prefix = "hsmibot/v2"` + code nối `/robots/hsmibot/` (`protocol.py topics()`). **Hai cấu hình khác cú pháp nhưng sinh cùng topic.**
- Chỉ v2 còn hiệu lực: `schemaVersion: 2`, `robotId: "hsmibot"` (wire ID, khác Robot DB ID). `docs/mqtt-v1.schema.json`, `robot-gateway-mqtt-v1.md`, C7/C8 là **lịch sử**. Ba bản schema v2 phải byte-identical: BE `docs/mqtt-v2.schema.json`, Robot `robot_mqtt_gateway/schema/mqtt-v2.schema.json`, Robot `docs/contracts/mqtt-v2/mqtt-v2.schema.json`. Sửa schema thì sửa cả ba bản trong cùng đợt.

> **Đang lệch (2026-11-08).** BE đã thêm `TELEMETRY.environment` nên BE = SHA-256 `5e6a18f9…1585`, hai bản Robot vẫn `54aaee0b…b55b`. Phải đồng bộ hai bản Robot trước khi chạy E2E môi trường; xem [environment-telemetry-v1.md](environment-telemetry-v1.md) §9. Thay đổi là thêm **một key tùy chọn**, nên Robot hiện tại vẫn publish được telemetry hợp lệ.
- Config-sync notification có `schemaVersion: 1` (giao thức config sync riêng), khác Mission v2.
- Ba principal (`deploy/mqtt/acl.example`): `hsmibot-backend-active`, `hsmibot-robot`, `hsmibot-robot-telemetry`. Không đưa password vào tài liệu.

### I2. Topics

Prefix `P = hsmibot/v2/robots/hsmibot`.

| Topic | Publisher | Subscriber | QoS | Expiry | Payload | Purpose |
|---|---|---|---|---|---|---|
| `P/commands` | BE | Robot | 1 | **1 s** cho mọi lần gửi (Robot chỉ nhận expiry = 1); gửi lại mỗi 5 s tới khi có `COMMAND_ACK` | `WORKFLOW` (chứa các `COMMAND`) | Các Robot step của Mission |
| `P/command-acks` | Robot | BE | 1 | — | `COMMAND_ACK` | Biên nhận |
| `P/step-results` | Robot | BE | 1 | — | `STEP_RESULT` | Kết quả step |
| `P/result-acks` | BE | Robot | 1 | 86400 s | `RESULT_ACK` | BE đã commit kết quả |
| `P/cancels` | BE | Robot | 1 | 10 s | `CANCEL` | Hủy step |
| `P/teleop` | BE | Robot | 1 | 1 s | `TELEOP` | Lệnh lái di chuyển tức thời (vận tốc dài tiến/lùi và vận tốc góc xoay) |
| `P/teleop-acks` | Robot | BE | 1 | — | `TELEOP_ACK` | Robot đã nhận/từ chối một mẫu Teleop |
| `P/telemetry` | Robot (principal telemetry) | BE | 0 (BE subscribe QoS 0) | 5 s | `TELEMETRY` | Trạng thái hiển thị |
| `P/config-sync/requests` | BE | Robot (FULL) | 1 | 30 s | `CONFIG_SYNC_REQUEST` | Chuông báo Sync Now |

Tất cả non-retained; BE từ chối message retained hoặc QoS ≠ 1 trên topic execution. BE publish luôn QoS 1 (`PahoMqttWire.publish`).

### I3. Payloads v2 (từ `mqtt-v2.schema.json`)

Trường chung: `schemaVersion` (int = 2), `type`, `robotId` (`"hsmibot"`), `commandId`, `missionId`, `missionStepId` (int 1..2^63−1). `additionalProperties: false` ở mọi nhánh. Timestamp ISO-8601 UTC (`date-time`).

**WORKFLOW** — thứ BE thực sự publish lên `P/commands`. `commands` là 1..32 `COMMAND` **nguyên dạng**, đúng thứ tự thực thi; Robot giới hạn cả message ≤ 32 KB và mỗi `COMMAND` ≤ 4096 byte. Mọi command phải cùng `missionId` với envelope và `commandId` tăng dần, không trùng. Robot kiểm tra hết các command trước khi xếp hàng (một command sai → bỏ cả lô, `INVALID_WORKFLOW`).

```json
{"schemaVersion":2,"type":"WORKFLOW","robotId":"hsmibot","missionId":77,
 "commands":[
  {"schemaVersion":2,"type":"COMMAND","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,
   "stepType":"NAVIGATE","action":"MOVE_TO_POINT",
   "input":{"x":1.7275,"y":0.6618,"yaw":0.0,"timeout_seconds":60,"frame_id":"map","max_speed":0.15},
   "expiresAt":"2026-11-01T03:01:10Z"},
  {"schemaVersion":2,"type":"COMMAND","robotId":"hsmibot","commandId":502,"missionId":77,"missionStepId":902,
   "stepType":"EXECUTE_ACTION","action":"CAPTURE_MEDIA","input":{"mode":"SNAPSHOT","media_id":3101},
   "expiresAt":"2026-11-01T03:01:55Z"}
 ]}
```

`expiresAt` của mỗi command = thời điểm tạo lô + tổng ngân sách expiry của nó và các command trước. Ngân sách theo handler: MOVE_TO_POINT `timeout + 10`, PATROL_ZONE `(N + 1) × timeout + N × 53 + 15` (N Endpoint; N = 1 không có chặng về), CAPTURE_MEDIA `timeout + 15`, READ_ENVIRONMENT `duration + 20`, ANALYZE_VISION `timeout + 17` (+ thời gian `onDetect`), PLAY_AUDIO `35`, WAIT `timeout` (giây). Thời gian trong ví dụ là minh họa. Robot gửi `COMMAND_ACK` cho từng command, chạy lần lượt, gửi `STEP_RESULT` sau từng step.

**COMMAND — MOVE_TO_POINT** (một phần tử của `commands`)

```json
{"schemaVersion":2,"type":"COMMAND","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,
 "stepType":"NAVIGATE","action":"MOVE_TO_POINT",
 "input":{"x":1.7275,"y":0.6618,"yaw":0.0,"timeout_seconds":60,"frame_id":"map","max_speed":0.15},
 "expiresAt":"2026-11-01T03:00:10Z"}
```

| `input` field | Type | Required | Đơn vị / ràng buộc |
|---|---|---|---|
| `x`, `y` | number | ✔ | mét, −1000..1000 |
| `yaw` | number | ✔ | radian, −π..π |
| `timeout_seconds` | integer | ✔ | 1..120 |
| `frame_id` | string | — | `"map"` |
| `max_speed` | number | — | (0, 0.2] m/s |

**COMMAND — PATROL_ZONE** (`input`, mọi field bắt buộc)

```json
{"waypoints":[{"x":1.0,"y":2.0,"yaw":0.5,"media_id":3101},{"x":2.0,"y":2.0,"yaw":0.0,"media_id":3102}],
 "leg_timeout_seconds":60,"max_speed":0.1,"frame_id":"map","sensors":["SMOKE","TEMPERATURE"],
 "person":{"timeout_seconds":3,"min_confidence":0.6,"max_age_seconds":2,"capture_seconds":3}}
```

`waypoints` 1..16, pose như MOVE_TO_POINT, `media_id` khác nhau; `leg_timeout_seconds` 1..120; `max_speed` (0, 0.2]; `person` theo giới hạn ANALYZE_VISION/`on_detect` (`capture_seconds` 1..10). Output: E7.

Input các action khác (snake_case trên wire): WAIT `{duration_seconds:1}`; READ_ENVIRONMENT `{sensors[], sample_interval_ms, duration_seconds?}`; ANALYZE_VISION `{mode, timeout_seconds, min_confidence?, max_age_seconds?, on_detect?{capture_mode:"BEST_SHOT", duration_seconds, max_images, media_ids[]}}`; PLAY_AUDIO `{mode:"TTS", content}`; CAPTURE_MEDIA `{mode:"SNAPSHOT", media_id}` hoặc `{mode:"VIDEO", media_id, duration_seconds}`.

**COMMAND_ACK / STEP_RESULT / RESULT_ACK / CANCEL**

```json
{"schemaVersion":2,"type":"COMMAND_ACK","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,"status":"RECEIVED"}
```

```json
{"schemaVersion":2,"type":"STEP_RESULT","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,"status":"SUCCEEDED","output":{"action":"MOVE_TO_POINT"},"error":null}
```

```json
{"schemaVersion":2,"type":"STEP_RESULT","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,"status":"FAILED","output":null,"error":"CANCELED_BY_BACKEND"}
```

```json
{"schemaVersion":2,"type":"RESULT_ACK","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901,"status":"ACCEPTED"}
```

```json
{"schemaVersion":2,"type":"CANCEL","robotId":"hsmibot","commandId":501,"missionId":77,"missionStepId":901}
```

`error` khi FAILED: chuỗi 1..256 ký tự, không rỗng. Kết quả trùng lặp đúng được ACK lại, không ghi đè; kết quả xung đột bị từ chối (hash command/result).

**TELEMETRY**

```json
{"schemaVersion":2,"type":"TELEMETRY","robotId":"hsmibot","bootId":"0123456789abcdef0123456789abcdef","sequence":1042,
 "sentAt":"2026-11-01T03:00:00.950Z",
 "pose":{"frameId":"map","x":1.70,"y":0.60,"yaw":0.0,"ageMs":120},
 "batteryMillivolts":7900,
 "navigation":{"armed":false,"faulted":false,"graphReady":true},
 "plan":{"frameId":"map","ageMs":300,"points":[[1.70,0.60],[1.72,0.66]]},
 "teleop":{"maxLinearSpeed":0.20,"maxAngularSpeed":0.50}}
```

`pose`, `batteryMillivolts`, `navigation` bắt buộc có key nhưng có thể `null`; `plan`, `environment`,
`localization`, `mode` và `teleop` tùy chọn (`plan`: 2..32 điểm `[x,y]`). Pose lấy từ `/amcl_pose`, plan từ `/plan`.

`teleop` (IMPLEMENTED) — trần vận tốc Gateway **thực sự** chấp nhận, để FE đặt biên slider đúng thay vì đoán:
`{"maxLinearSpeed":0.20,"maxAngularSpeed":0.50}`. Cả hai là number `0 ≤ v ≤ 0.5`, **không** nullable, và object
phải có đúng hai key. `maxLinearSpeed = 0` = Robot từ chối Teleop (FE disable D-Pad kèm lý do). **Không có key**
= Robot cũ; FE giữ mặc định 0,20 chứ không dùng trần cơ khí 0,50. Chỉ để hiển thị — Gateway vẫn là nơi enforce.
Xem §I3 "Trần vận tốc báo ngược về FE".

`environment` (BE validation IMPLEMENTED; Robot publisher **chưa**) — một dòng Arduino, đủ cả 5 key khi object có mặt: `{"ageMs":420,"mq2RawAdc":213,"mq135RawAdc":198,"temperatureC":27.4,"humidityPct":61.0}`. `ageMs` int 0..60000 không null; bốn sensor nullable với bound `mq2RawAdc`/`mq135RawAdc` int 0..65535 (bound của output `READ_ENVIRONMENT` v2; phần cứng Mega thực tế 10 bit 0..1023 theo `app.house.sensors.metrics.*`), `temperatureC` −50..150, `humidityPct` 0..100. **Không có key** = Robot không có nguồn môi trường; `null` = có nguồn nhưng không có mẫu dùng được; cả hai đều không làm hỏng robot status. Mọi tổ hợp có/không `plan` và `environment` đều hợp lệ. Hợp đồng đầy đủ: [environment-telemetry-v1.md](environment-telemetry-v1.md).

**TELEOP / TELEOP_ACK**

```json
{"schemaVersion":2,"type":"TELEOP","robotId":"hsmibot","sessionId":"web-7a8f9c20","sequence":12,
 "sentAt":"2026-11-06T04:21:07.482Z","expiresAt":"2026-11-06T04:21:07.832Z",
 "linear":{"x":0.15,"y":0.0,"z":0.0},"angular":{"x":0.0,"y":0.0,"z":0.0}}
```

```json
{"schemaVersion":2,"type":"TELEOP_ACK","robotId":"hsmibot","sessionId":"web-7a8f9c20","sequence":12,
 "accepted":true,"status":"ACTIVE","acceptedAt":"2026-11-06T04:21:07.500Z"}
```

Khóa phải khớp **chính xác** tập trên (Gateway từ chối `INVALID_TELEOP` nếu thừa/thiếu). `linear.y`, `linear.z`,
`angular.x`, `angular.y` phải bằng 0. `expiresAt − sentAt` ≤ 0,5 s (Backend đặt 350 ms). Pi và Backend so đồng hồ tường.
Gateway ghi một dòng `TELEOP_TIME` với `sentAt`, `expiresAt`, giờ Pi, `skewSeconds` (`giờ Pi − sentAt`) và kết quả từng so sánh.
Cùng một lần từ chối trả một mã: cửa sổ dài hơn 500 ms là `INVALID_TELEOP_VALIDITY_WINDOW`; `sentAt` muộn hơn giờ Pi là
`TELEOP_CLOCK_SKEW`; giờ Pi đã tới `expiresAt` là `EXPIRED_TELEOP`.

`status` của ACK: `ACTIVE`, `STOPPED`, hoặc một mã từ chối (`TELEOP_SESSION_BUSY`,
`TELEOP_SEQUENCE_REPLAY`, `TELEOP_NOT_READY`, `NAVIGATION_ACTIVE`, `EXECUTION_AUTHORITY_OR_CLOCK_LOST`,
`INVALID_TELEOP*`, `INVALID_TELEOP_VALIDITY_WINDOW`, `TELEOP_CLOCK_SKEW`, `EXPIRED_TELEOP`, `QOS_OR_RETAIN_REJECTED`).

Đường đi velocity: Gateway publish `geometry_msgs/Twist` lên `/full/cmd_vel_nav` — **cùng** đường an toàn
với Nav2: `velocity_smoother` → `collision_monitor` → `/full/cmd_vel_safe` → `minimal_motor_bridge`
(`NavigationGate`) → `/full/set_motor` → RRC. Cùng một motor lease, cùng watchdog, cùng STOP.

**Loại trừ theo ACTIVE motion ownership, không theo readiness.** Cả TELEOP và NAVIGATE đều sẵn sàng sau
một lần `./scripts/robot-up`; chỉ bên **đang giữ quyền chuyển động** mới chặn bên kia:

| Điều kiện | Chặn bên kia? |
|---|---|
| Nav2 READY/IDLE (graph, lifecycle, AMCL đã verify), không có goal | **Không** chặn TELEOP |
| TELEOP đã khởi tạo nhưng không có mẫu nào trong cửa sổ 350 ms | **Không** chặn NAVIGATE |
| Mission `QUEUED` (chưa gửi gì cho Robot) | **Không** chặn TELEOP |
| Mission `RUNNING` / `CANCEL_REQUESTED` / `RECONCILING` | Chặn TELEOP (`409 ROBOT_BUSY`) |
| `FullRos.active` / `local` / `patrol` ≠ None, hoặc `execution.idle()` false | Chặn TELEOP (`NAVIGATION_ACTIVE`) |
| Đồ hình FULL hoặc motor chưa sẵn sàng, hoặc vận tốc vượt trần cấu hình | Chặn TELEOP (`TELEOP_NOT_READY`) |
| `teleop_session` ≠ None (trong cửa sổ 350 ms) | Chặn NAVIGATE — Gateway **hoãn** dispatch, không fail Mission |

Khi TELEOP đang ACTIVE, `FullEngine.dispatchable()` trả false qua `ros.idle()` nên step NAVIGATE **vẫn ở
trạng thái `RECEIVED` và được thử lại mỗi tick 50 ms**, không bị đánh FAILED. Sau khi quyền được giải phóng
(STOP, hết cửa sổ, completion, cancellation), bên còn lại dùng được ngay ở tick kế tiếp — **không** cần
restart ROS, Gateway hay Motor Bridge. Một Nav2 execution FAILED chỉ latch Nav2 (`FullRos.faulted` →
`ready()` false, Mission sau bị chặn tới `clear_fault()`); **TELEOP vẫn lái được** vì `teleop()` không đọc
latch đó.

TELEOP **không** phụ thuộc AMCL: `teleop()` chỉ gọi `graph_ready()` (motor chain, Collision Monitor,
velocity_smoother, RRC, không có publisher velocity lạ), **không** gọi `ready()`/`localization.ready()`.
Hệ quả phải biết: lái thủ công khi localization chưa verify thì **không có geofence theo bản đồ** —
an toàn lúc đó chỉ dựa vào Collision Monitor và `NavigationGate`. Geofence
(`configuration.navigation_permitted`) chỉ áp cho goal NAVIGATE.

STOP là STOP chung: một mẫu TELEOP bằng 0 luôn được nhận và nếu đang có Nav2 execution thì **cancel** nó
(`lease '{}'` zero motor trước, rồi `stop_cleanly`). Nó **không** cấp quyền TELEOP cho ai — trả `STOPPED`.
Vì vậy FE Web chỉ gửi lệnh 0 khi (a) người vận hành bấm DỪNG KHẨN CẤP / Space, hoặc (b) trang đang thực sự
giữ TELEOP; rời trang, mất focus hay rê chuột khỏi D-Pad **không** gửi STOP và do đó không huỷ Mission.

Deadman: một mẫu được admit cấp quyền di chuyển 350 ms. Gateway tự gia hạn motor lease ở 20 Hz trong cửa sổ
đó (lease deadline 250 ms, dưới `NavigationGate.LEASE_SECONDS` 0,3 s) nên nhiễu mạng không làm lease hết hạn
giữa chừng; hết cửa sổ thì publish lease rỗng + `Twist` 0 → motor về 0. Mất kết nối MQTT, STOP, hoặc Gateway
đóng cũng đưa output về 0.

Giới hạn vận tốc (`linear.x`):

| Lớp | Giá trị | Ghi chú |
|---|---|---|
| FE slider | 0,05 m/s → trần Robot báo về | Mặc định khởi tạo 0,15 m/s. Biên trên **không hardcode**: lấy từ `RobotStatus.teleop.maxLinearSpeed`; Robot không báo → giữ 0,20 (mặc định Gateway), không bao giờ lấy 0,50 |
| BE `TeleopRequest` + `TeleopService` | ±0,50 m/s | Trần cơ khí (hard ceiling) |
| Gateway `validate_teleop` | ±0,50 m/s | Trần cơ khí |
| Gateway `FullRos.teleop` | `full_protocol.max_linear_speed()` (`HSMIBOT_MAX_LINEAR_SPEED`, mặc định 0,20) | Từ chối mẫu vượt giới hạn cấu hình |
| `velocity_smoother` | ±0,50 m/s | Trần cơ khí, đối xứng |
| `NavigationGate` (motor bridge) | `HSMIBOT_MAX_LINEAR_SPEED`, mặc định 0,20 | Clamp mọi lệnh motor, kể cả Nav2 |
| Nav2 `FollowPath` (DWB) | 0,20 m/s; profile opt-in `speed_0_30` → 0,30 | Chỉ áp cho Mission |

`angular.z` giới hạn ±0,50 rad/s ở mọi lớp và **độc lập** với profile tuyến tính. `HSMIBOT_MAX_LINEAR_SPEED`
nhận giá trị trong `[0.05, 0.5]`; motor bridge từ chối khởi động nếu ngoài khoảng, Gateway và telemetry coi
giá trị ngoài khoảng là `0.0` (từ chối Teleop) thay vì âm thầm rơi về mặc định.

#### Trần vận tốc báo ngược về FE (opt-in 0,30 m/s)

Trần vận hành là **một nguồn duy nhất**: `HSMIBOT_MAX_LINEAR_SPEED` trong `/etc/hsmibot-full/bringup.env`.
`ops/bringup/hsmibot-containers.sh` truyền biến này vào **cả** container Gateway (nơi enforce) và container
telemetry (nơi báo cáo), nên FE không thể hiển thị mức mà Gateway sẽ từ chối.

- Robot: telemetry thêm khóa **tùy chọn** `teleop: {maxLinearSpeed, maxAngularSpeed}` (đọc qua
  `full_protocol.max_linear_speed()`, cùng hàm Gateway dùng để enforce). `maxLinearSpeed = 0` nghĩa là Robot
  **từ chối** Teleop.
- BE: `MqttContract.telemetry` nhận `teleop` trong `TELEMETRY_OPTIONAL` (0 ≤ cả hai trần ≤ 0,5; thiếu khóa
  vẫn hợp lệ cho Robot cũ) và phơi ra `RobotStatus.teleop` (`RobotTeleopLimits`).
- FE: `effectiveLinearMax()` đặt biên slider; `maxLinearSpeed = 0` disable D-Pad kèm lý do. Gateway vẫn là
  nơi enforce — vượt trần bị **từ chối** (ACK `TELEOP_NOT_READY`), không clamp im lặng.

**Thứ tự deploy**: Backend trước Robot. Backend cũ từ chối toàn bộ telemetry có khóa `teleop`
(`additionalProperties: false` trong `mqtt-v2.schema.json`).

Bật 0,30 m/s cần cả hai: `HSMIBOT_MAX_LINEAR_SPEED=0.30` **và** `HSMIBOT_SPEED_PROFILE=speed_0_30` cho Nav2.
Chỉ đặt `HSMIBOT_MAX_LINEAR_SPEED` sẽ nâng trần Teleop/motor nhưng không đổi DWB. Nâng trần vận hành **chỉ**
sau khi có số đo motor/encoder thực tế.

### I4. Tương thích & rủi ro

| Hạng mục | Kết luận |
|---|---|
| Topic names v2 | **Khớp** (test `test_full_topics.py` đối chiếu ACL contract) |
| Schema JSON v2 | **Khớp** (byte-identical) |
| Config-sync topic | **Khớp từ Robot `d6e2ec6`**; Pi chạy bản cũ hơn sẽ không nhận notification (vẫn khôi phục qua `GET pending` khi reconnect) |
| COMMAND expiry | **Đã khớp** (rủi ro bản 2026-11-01 đã hết): BE publish mọi `WORKFLOW` với expiry 1 s, Robot `delivery_permitted` chỉ nhận `MessageExpiryInterval == 1`. Chưa có E2E BE↔Robot thật. |
| Kích thước `WORKFLOW` | **Gap:** Robot giới hạn 32 command / 32 KB; BE không kiểm tra. Workflow có > 32 Robot step liền nhau (không có `CHECK_IF` ngăn) sẽ bị Robot từ chối, không có ACK → `RECONCILING`. |
| `PATROL_ZONE` | BE và Robot phải cùng chạy branch `feat/patrol-zone-endpoints`: Gateway cũ từ chối **cả lô** `WORKFLOW` chứa `PATROL_ZONE` (không ACK → `RECONCILING`). Chưa có E2E thật. |
| Pi chạy Gateway cũ | Gateway trước `81385f8` không hiểu `WORKFLOW`. Pi phải chạy Robot `main` ≥ `81385f8` cùng lúc với BE ≥ `d67e0de`. |
| v1 ↔ v2 | Không tương thích (schemaVersion, topic prefix, MissionStep identity). Không dùng journal/evidence v1. |

---

## J. FE Responsibility Checklist

| # | Hạng mục | API | Data model | Component hiện có | Status |
|---|---|---|---|---|---|
| J1 | Hiển thị Map đúng scale/hệ tọa độ | `GET /api/houses/{houseId}/map`, `GET /api/maps/{mapId}/image` | `MapView` | `SlamCanvas.tsx`, `SlamStudioPage.tsx`, `mappingApi.ts` | IMPLEMENTED cho map `originYaw = 0`; map xoay bị chặn chỉnh sửa (chưa hỗ trợ) |
| J2 | Vẽ/chỉnh Zone polygon | `POST/PUT/DELETE /api/maps/{mapId}/zones` | `ZoneCreateRequest` | `SlamCanvas.tsx`, `ConfigureRightSidebar.tsx`, `RealisticMappingSidebar.tsx` | PARTIAL — draft 4 đỉnh |
| J3 | Chọn Endpoint trên Map | `POST/PUT /api/maps/{mapId}/endpoints` | `EndpointCreateRequest` | `SlamCanvas.tsx` (marker kéo thả) | IMPLEMENTED |
| J4 | Nhập yaw (radian) | như J3 | `yaw` | `RealisticMappingSidebar.tsx` (input "Yaw (rad)") | IMPLEMENTED — nên có mũi tên hướng trực quan (P1) |
| J5 | Validate trước khi gửi | — | — | — | PARTIAL — chưa kiểm tra FREE, self-intersection, overlap; dựa BE |
| J6 | Quản lý danh sách Zone/Endpoint | GET list | `ZoneView`, `EndpointView` | SLAM Studio sidebars | IMPLEMENTED |
| J7 | Tạo Workflow dùng Endpoint | Workflow/Task/Step API | `StepWrite` | `WorkflowPanels.tsx` | IMPLEMENTED — chỉ hiện action `executable` từ `/api/workflow-capabilities`; audio chỉ TTS |
| J8 | Hiển thị trạng thái Unsynced | `GET …/configuration/status` | `ConfigurationStatus` | `ConfigurationSyncPanel.tsx` | IMPLEMENTED (nhãn tiếng Việt) |
| J9 | Nút Sync Now | `POST …/configuration/sync` | như trên | `ConfigurationSyncPanel.tsx`, `configurationTracker.ts` | IMPLEMENTED |
| J10 | Hiển thị kết quả Sync | status polling | `requestStatus`, `lastSyncError` | như trên | IMPLEMENTED (dịch mã lỗi) |
| J11 | Robot Online thực | `GET /api/houses/{houseId}/robots/status` (hoặc `/api/robots/{id}/status`) | `RobotStatus` | `useLiveRobotStatus.ts`, `robotApi.ts` | IMPLEMENTED |
| J12 | Workflow/StepResult | `GET /api/missions/{id}/execution` | `Detail` | `missionApi.ts`, `MissionCoordinationPage.tsx` | IMPLEMENTED (cần xác nhận UI hiển thị `errorMessage`) |
| J13 | Thông điệp lỗi start Mission theo contract mới | — | — | `missionApi.ts` | PARTIAL — còn thông điệp `ROBOT_CONFIGURATION_NOT_APPLIED` ("nhấn Sync Now") mà BE không còn trả; chưa có thông điệp cho `ROBOT_MAP_UNAVAILABLE` |
| J14 | Bỏ gọi `/api/robots/{id}/capabilities` | — | — | `workflowApi.ts` | IMPLEMENTED (đã bỏ) |
| J15 | Realtime Mission/Robot/Alert | STOMP `/ws` (H4) | `RealtimeEvent` | `realtimeClient.ts`, `useHouseRealtime.ts` | IMPLEMENTED |
| J16 | Editor `PATROL_ZONE` theo contract mới: Zone (`zoneKey`), `maxSpeed`, `sensors`, `timeoutSeconds` mỗi chặng; bỏ `pathPattern`/`coverageRequired`; hiển thị `stops` + ảnh theo `media_id` | Workflow/Step API, `/api/step-types` | `StepWrite`, output E7 | `WorkflowPanels.tsx` | **TODO** — editor hiện gửi `pathPattern`/`coverageRequired` → activation lỗi `Field pathPattern không được hỗ trợ.`; nay `PATROL_ZONE` có handler nên editor sẽ hiện action này |
| J17 | Chọn và sắp xếp Endpoint của Zone | `GET/PUT /api/maps/{mapId}/zones/{zoneId}/endpoints` | `ZoneEndpointsRequest`, `EndpointView.zoneId/zoneSequenceNo` | — | **TODO** — API đã có (PR #45), FE chưa làm; hiển thị `409 ENDPOINT_ZONE_CONFLICT` |

## K. BE Responsibility Checklist

| # | Hạng mục | Source hiện tại | Gap |
|---|---|---|---|
| K1 | Map/Zone/Endpoint storage | `mapping/*`, V8/V32 | — |
| K2 | Validation hình học | `MapGeometry.java` | **P0:** kiểm tra Endpoint enabled trên ô FREE (đọc PGM đã lưu, cùng công thức Robot) để lỗi xuất hiện lúc SAVE thay vì lúc Sync. Đồng bộ cận trên mở như Robot. |
| K3 | Workflow definition storage | `workflow/service/WorkflowService.java` | — |
| K4 | Workflow references | `validateStep` (key ACTIVE; `PATROL_ZONE`: Zone có 1..16 Endpoint + handler validate) | P1: activation cảnh báo/chặn `DOCK` vì không có handler |
| K5 | Coordinate consistency | `MapGeometry.bounds` (xoay theo `originYaw`) | — |
| K6 | Robot configuration snapshot | `ConfigurationDocuments`, `ConfigurationSyncService.request` | — |
| K7 | Sync Now API | `ConfigurationSyncController` | — |
| K8 | MQTT config-sync publisher | `ConfigurationSyncNotifier` | — |
| K9 | Sync response processing | `acknowledge()` | — |
| K10 | Applied revision tracking | `robot.applied_configuration_*` | — |
| K11 | Robot status/telemetry | `RobotTelemetryService` | — |
| K12 | Execution & StepResult | `MissionExecutionService` (`dispatchWorkflow`), `workflow/mqtt/*` (`MqttCommandService.prepare`, `MqttContract.workflow`) | **P0:** giới hạn lô `WORKFLOW` ≤ 32 command / 32 KB như Robot. (Lỗi `prepare()` khi tạo lô sau `CHECK_IF`: đã xử lý — fail step khi tới lượt, `STEP_RESULT` vẫn được ACK.) |
| K13 | Step catalog | `StepTypeCatalogService` | P1: sửa field `MOVE_TO_POINT`/`DOCK` (`endpointKey`, `maxSpeed` ≤ 0.2, `dockEndpointKey`); `PATROL_ZONE` đã đúng |
| K14 | Deploy | Merge PR → job `gate` tìm CI run thành công đã ghi artifact `tested-tree-<tree>` trùng tree của merge commit; trùng thì bỏ chạy lại CI, mọi trường hợp khác (chạy tay, base dịch chuyển, artifact hết hạn, API lỗi) đều chạy lại — `gate` **fail closed**, và repo private trên Free plan không bật được branch protection nên `gate` + `checks` là bảo đảm duy nhất rằng bản deploy đã qua test → cổng `BE_VPS_DEPLOY_ENABLED` (mặc định tắt) → `deploy/deploy_backend.py` (runbook `deploy/README.md`). CI gồm 4 job: `deploy-scripts`, `backend` (toàn suite H2), `backend-postgres` (**Tier 1**: 9 class Flyway migration, 34 test, PostgreSQL ephemeral `postgres:16-alpine`/`flyway_full_test`/`127.0.0.1:55440`, có `deploy/check-ci-database-env.py` chặn mọi URL không loopback và mọi biến database production trước khi chạy, và assert `skipped == 0` vì gate không được set sẽ cho job xanh mà không chạy gì), và `tested-tree` (`needs` cả ba, là job **duy nhất** upload artifact — tier required mới phải thêm vào `needs` này). Chưa chạy ở đâu: Tier 2 (3 class concurrency), Tier 3 (17 class), ext4/ENOSPC, `P03_LONG_LOCK_TIMEOUT`, `ROBOT_AGENT_SOURCE` — artifact không chứng nhận gì về chúng. Các bước: preflight chỉ đọc (admission: không Mission chạy/command chờ/schedule bật; yêu cầu Docker root và state dir mỗi nơi còn ≥ `minimum_free_bytes`, mặc định 2 GiB) → build image bằng `docker buildx build --progress plain --platform linux/amd64 --load`, tag bất biến `hsmibot-be:<sha>` (trước đây là `docker build`, builder phụ thuộc mặc định của host) → `pg_dump --schema=public` → Flyway migrate theo `deploy/migration-policy.json` → dừng container cũ, giữ lại để rollback, rồi tạo container mới → readiness `/actuator/health/readiness` (gồm DB) + MQTT `GRANTED`; pin DNS broker luôn đặt từ `deploy/mqtt-broker.conf`, `MQTT_URI` phải là `ssl://` tới đúng host/cổng đó. Lỗi sau cutover chỉ rollback khi migration tương thích và container cũ có pin DNS (container tạo tay thiếu pin, chỉ chấp nhận qua `bootstrap_old_image`: preflight kiểm HTTP, in `PREVIOUS_MQTT=UNVERIFIED`, container mới vẫn phải PASS MQTT, rollback tự động tắt); DB không bao giờ tự rollback. Không tạo lại `hsmibot-be` bằng tay. Sau `DEPLOY_SUCCESS` (và chỉ khi đó) tự xóa container `hsmibot-be.previous-*` cũ hơn bản previous cùng image không còn dùng, chỉ khi có đủ label/tên/trạng thái do deploy ghi; luôn giữ bản hiện tại + previous (rollback), không `-f`/prune/xóa volume; lỗi cleanup chỉ `BE_CLEANUP_WARNING`, không rollback; tắt bằng `cleanup_enabled: false` (runbook §8). Sau cleanup còn ba bước **advisory** độc lập, lỗi chỉ in `*_WARNING` và không làm mất `DEPLOY_SUCCESS`: giới hạn build cache bằng **hai** lệnh, mỗi lệnh mang đúng một giới hạn và không bao giờ `--all` — `docker buildx prune --force --filter until=<giờ>h` rồi `docker buildx prune --force --max-used-space=<bytes>` (mặc định 168 h / **8 GiB**, cấu hình `build_cache`; chỉ tác động BuildKit cache store, không chạm image/container/volume/backup). Phải tách hai lệnh: buildx chuyển `until=` thành `KeepDuration`, và BuildKit chỉ coi record **cũ hơn** cut-off đó là ứng viên xóa rồi dừng khi một lượt không giải phóng gì, nên một lệnh mang cả hai giới hạn **không bao giờ thi hành được trần** với cache được tái dùng mỗi lần deploy; trần đi một mình thì BuildKit thu hồi theo LRU và xóa layer dependency sau cùng. `--max-used-space` là **trần**, không phải tên mới của `--keep-storage` — tên mới của flag đó là `--reserved-space`, một **sàn**. Rồi liệt kê bản được giữ (`BE_RETAINED` Current + Previous), và báo cáo dung lượng (`BE_STORAGE_DOCKER` từ `docker system df` chỉ đọc, `BE_STORAGE_FS` cho `/`, Docker root, state dir). Mỗi lượt in log riêng (`BE_BUILD_CACHE_PASS pass=age|ceiling status=... exit=... reclaimed_bytes=...`), lỗi một lượt chỉ warning riêng và không che lượt còn lại (`BE_BUILD_CACHE=PASS|PARTIAL|FAIL`). FE áp cùng policy cache trong `deploy/retain-frontend-images.py` và thêm ngưỡng `FE_PREFLIGHT` trước `compose build`; BE và FE dùng chung một Docker daemon và cùng builder mặc định nên **chung một** cache store: trần là ngân sách của cả host, hai trần không cộng dồn, trần chạy sau là trần có hiệu lực, nên hai giá trị phải khớp. Hai repo giữ hai deployment lock rời nhau nên thêm lock host dùng chung `/var/lock/hsmibot-buildkit.lock` quanh đúng hai cửa sổ chạm BuildKit, và hai cửa sổ xử lý khác nhau vì giá của việc từ chối khác nhau: **build** chờ 900 s rồi **dừng deployment (exit 1)** nếu BUSY hoặc UNAVAILABLE — đó là bước cuối trước mọi thay đổi (chưa build, chưa backup, chưa migrate, chưa restart) nên từ chối không mất gì, và không được phép build khi không serialise được; **prune** chờ 60 s rồi **bỏ qua kèm warning** với cả BUSY lẫn UNAVAILABLE, vì nó chỉ chạy sau khi deployment đã SUCCESS và health PASS. UNAVAILABLE ở prune không thể làm cache phình vô hạn vì build trên host đó đã từ chối chạy. Lock được giải phóng cả khi build thành công lẫn thất bại; log `BUILDKIT_LOCK=HELD|RELEASED stage=build|cache`. BuildKit không prune record mà build đang giữ nên concurrency không ảnh hưởng tính đúng đắn, chỉ hiệu năng và tài nguyên; đánh đổi: `/var/lock` không ghi được thì deployment thất bại thay vì chạy không serialise. BuildKit xuất lại image mỗi lần build nên cùng một commit build lại cho image ID khác và tag `hsmibot-be:<sha>` có thể trỏ đi nơi khác trong khi container vẫn chạy image cũ (không còn tag); `already_current`, retention và rollback đều định danh theo **image ID / container ID**, không theo tag, và không bao giờ xóa theo `<none>`. Flyway lúc khởi động app vẫn tắt (`FLYWAY_ENABLED=false`) | **P0 (vận hành):** cài đặt VPS một lần (`/etc/hsmibot/deploy.json`, `.env` 0600, chạy `DEPLOY_PREFLIGHT_ONLY=1`) cần phê duyệt riêng; trước khi bật cổng, migration vẫn áp thủ công có backup. Mỗi migration mới cần entry policy (CI kiểm tra). Production đã ở V53 (người dùng xác nhận 2026-11-03); cấu hình `MQTT_ROBOT_DATABASE_ID`, `ROBOT_GATEWAY_SHARED_SECRET`, ACL có topic config-sync (UNVERIFIED) |
| K15 | KEEP_OUT/NO_STOP semantic | — | P1 **PROPOSED:** từ chối Endpoint enabled nằm trong `KEEP_OUT`/`NO_STOP` |
| K16 | Realtime cho FE | `realtime/*` (`HouseRealtimePublisher`, `StompAuthChannelInterceptor`) | — |
| K17 | Endpoint của Zone cho `PATROL_ZONE` | V52/V53, `Endpoint.zoneId/zoneSequenceNo`, `MappingService.setZoneEndpoints`, `ZoneEndpointResolver`, `PatrolZoneHandler` | Xong ở PR #45. **Vận hành:** V51–V53 phải được áp lên DB production **trước** khi deploy BE này (K14) |

## L. Robot Responsibility Checklist

| # | Hạng mục | File | Status |
|---|---|---|---|
| L1 | Nhận MQTT `WORKFLOW` v2, xếp hàng, chạy tuần tự | `full_transport.py`, `full_protocol.py` (`workflow_commands`), `full_engine.py` | IMPLEMENTED |
| L2 | Validate contract | `protocol.py`, `full_protocol.py`, `schema/mqtt-v2.schema.json` | IMPLEMENTED |
| L3 | Load Map đúng version | `navigation/config/active-map.json`, `launch/hsmibot_registered_map.launch.py` | IMPLEMENTED (hash pinned) |
| L4 | Áp dụng Zone/geofence | `configuration.py`, `world_model/zone_manager.py` | PARTIAL — chỉ metadata, không Nav2 filter |
| L5 | Kiểm tra target navigation | `configuration.py` (`target_permitted`: ô FREE trên map chính thức) | IMPLEMENTED — không dùng Endpoint đã sync |
| L6 | Validate START Pose | `robot_agent/start_pose.py` | IMPLEMENTED (offline); physical **UNVERIFIED** |
| L7 | Đồng bộ World Model | `config_sync.py` `SyncCoordinator` | IMPLEMENTED |
| L8 | Lưu cấu hình persistent | `config_sync.py` `RuntimeConfiguration` (SQLite) | IMPLEMENTED |
| L9 | Xác nhận revision | `receipt()`, `apply()` (VERSION_CONFLICT) | IMPLEMENTED |
| L10 | Trả kết quả Sync | `SyncCoordinator.flush()` (HTTPS ACK outbox) | IMPLEMENTED |
| L11 | Thực thi Workflow Step | `full_ros.py`, `effects_agent.py`, `adapters/nav2_navigation.py` | IMPLEMENTED: MOVE_TO_POINT, WAIT, READ_ENVIRONMENT, ANALYZE_VISION, PLAY_AUDIO, CAPTURE_MEDIA; `PATROL_ZONE` ở branch (`full_ros.py` `Patrol`, `full_protocol.py` `patrol_*`, test `test_patrol.py`) |
| L12 | Trả StepResult | `full_engine.py` | IMPLEMENTED |
| L13 | Telemetry | `telemetry.py` | IMPLEMENTED |
| L14 | Chặn Navigation khi chưa sẵn sàng | `full_ros.py`, `localization.py` | IMPLEMENTED |
| L15 | Provision Pi: `config-sync.env`, `gateway-key`, map files, `start-pose.json`; Gateway ≥ `81385f8` | `ops/bringup/config-sync.env.example`, `ops/bringup/README.md` | **UNVERIFIED** (live) |
| L16 | Mô phỏng Gazebo (không dùng motor thật) | `ops/sim/hsmibot-sim.sh`, `ros2_ws/src/simulations/hsmibot_gazebo/`, `HSMIBOT_EXECUTION_MODE=simulation` | IMPLEMENTED (mặc định `real`) |

---

## M. End-to-End Examples

IDs, key và tọa độ dưới đây là minh họa.

### Example 1 — Create Zone (IMPLEMENTED)

1. **User action:** OWNER mở SLAM Studio, vẽ hình chữ nhật, chọn loại `KEEP_OUT`, đặt key `ZONE_DEMO_A`, SAVE.
2. **REST:** `POST /api/maps/3/zones`.
3. **Request:** JSON ở C3.
4. **Backend:** khóa House → kiểm tra OWNER → frame → polygon (3–256, không tự cắt) → biên → không overlap → key duy nhất → lưu `status=ACTIVE` → fingerprint đổi → `map.configuration_version` 8 → 9.
5. **MQTT:** không có.
6. **Robot:** không thay đổi (vẫn dùng version cũ).
7. **Response:** `201 {"data": ZoneView}`.
8. **FE state:** Zone hiển thị trên canvas; panel Sync: `Backend: 9 · Robot: 8`, status `PENDING_SYNC`.

### Example 2 — Create Endpoint và dùng trong Workflow (IMPLEMENTED)

1. **User action:** OWNER kéo marker tới vị trí hiển thị `(330, 200)` px, nhập key `EP_DEMO_A`, yaw `0`.
2. **Chuyển đổi:** theo B3 → `x = 1.7275`, `y = 0.6618` (ô FREE).
3. **REST:** `POST /api/maps/3/endpoints` (JSON D2) → `201`.
4. **Backend:** frame, biên, key → lưu → version 9 → 10. *(Chưa kiểm tra FREE — K2.)*
5. **Workflow:** `POST …/tasks/{taskId}/steps` với `staticConfig.endpointKey = "EP_DEMO_A"` → `POST …/workflows/{id}/activate` → BE kiểm tra key ACTIVE.
6. **MQTT/Robot:** chưa có gì cho tới khi chạy Mission (Sync là tùy chọn).
7. **FE state:** Endpoint trong danh sách; Workflow ACTIVE và **chạy được ngay**; panel Sync `PENDING_SYNC`.

### Example 3 — Sync Now (IMPLEMENTED, chưa nghiệm thu live)

1. **User action:** OWNER bấm **Sync Now**.
2. **REST:** `POST /api/houses/10/robots/9/configuration/sync` (không body).
3. **Backend:** kiểm tra OWNER, Robot thuộc House, Map READY, `robotId == MQTT_ROBOT_DATABASE_ID`; nếu đã có pending → trả lại; nếu không → đóng băng snapshot (hash file map gốc), `PENDING_SYNC`, commit → `202`.
4. **MQTT:** BE publish `CONFIG_SYNC_REQUEST` (G3-2) lên `P/config-sync/requests`.
5. **Robot:** nhận hint → `GET pending` → `POST claim` (BE: Mission bận → `DEFERRED`; idle → `SYNCING`) → kiểm tra idle local → `GET snapshot` → kiểm tra SHA-256, schema, map hash/metadata, Endpoint FREE, polygon → dựng WorldModelStore + ZoneManager → commit SQLite (active, previous, receipt) → `POST ack APPLIED`.
6. **Backend:** kiểm tra ACK khớp request/version/hash, Map chưa đổi, không Mission bận → `robot.applied_configuration_version = 10`, `configuration_synced_at = now`, request `APPLIED`.
7. **Response cho FE:** polling `GET …/configuration/status` → `status: "APPLIED"`, `appliedVersion: 10`.
8. **FE state:** `Backend: 10 · Robot: 10`, `APPLIED`, `lastSyncAt` cập nhật. Nếu thất bại: `SYNC_FAILED` + `lastSyncError` (ví dụ `WAYPOINT_INVALID`), Robot vẫn dùng version 8.

### Example 4 — Execute Workflow (IMPLEMENTED, chưa nghiệm thu live)

1. **User action:** chọn Workflow ACTIVE → Run.
2. **REST:** `POST /api/houses/10/missions` (H3) → `201 QUEUED`; `POST /api/missions/77/start`.
3. **Backend:** validate mọi Step bằng handler → kiểm tra MQTT robot, navigation authority, không `SYNCING` → resolve mọi `endpointKey` từ DB → Mission `RUNNING` → tạo `GatewayCommand` cho Step 1–4 (dừng trước `CHECK_IF`; CAPTURE_MEDIA: tạo Media `PENDING` + `media_id`).
4. **MQTT:** một message `WORKFLOW` (I3) chứa 4 `COMMAND`, expiry 1 s, gửi lại mỗi 5 s tới khi có `COMMAND_ACK`.
5. **Robot:** kiểm tra cả lô → `COMMAND_ACK RECEIVED` cho từng command → Step 1: admission (localization ready, target là ô FREE) → Nav2 `NavigateToPose` → `STEP_RESULT SUCCEEDED {"action":"MOVE_TO_POINT"}` → Step 2, 3, 4 lần lượt, mỗi step một `STEP_RESULT`.
6. **Backend:** mỗi `STEP_RESULT` → commit Step `COMPLETED` → `RESULT_ACK ACCEPTED` → STOMP `mission.step.completed`. Sau Step 4: chạy CHECK_IF/PUSH_ALERT inline → Mission `COMPLETED` (STOMP `mission.status.changed`, `alert.created`).
7. **Response:** `GET /api/missions/77/execution` trả Task/Step với `status`, `outputData`, `errorMessage`.
8. **FE state:** timeline Step (STOMP hoặc polling), ảnh qua `GET /api/media/{id}/download-url`, Alert in-app. Nếu bị từ chối ở bước 3: Mission giữ `QUEUED`, FE hiển thị mã lỗi (ví dụ `WORKFLOW_ENDPOINT_NOT_FOUND`, `NAVIGATION_DISABLED`). Nếu Step 1 thất bại: Robot báo Step 2–4 `FAILED` (`PREVIOUS_STEP_FAILED`), Mission `FAILED`.

---

## N. MVP Implementation Priorities

### P0 — Bắt buộc để demo

| # | Công việc | Repo | Ghi chú |
|---|---|---|---|
| P0-1 | ~~Thống nhất expiry COMMAND giữa BE và Robot~~ — **xong** (BE `d67e0de` + Robot `81385f8`: `WORKFLOW` expiry 1 s) | BE + Robot | Còn thiếu E2E thật |
| P0-2 | Kiểm tra Endpoint enabled phải FREE ngay lúc SAVE (cùng công thức `validate_map_point`) | BE (+ FE hiển thị lỗi) | Giờ Robot kiểm tra FREE cả lúc navigation → Endpoint sai làm Mission fail (`ROS_PUBLICATION_UNCERTAIN`, D3 bước 6) |
| P0-3 | ~~Ẩn `PATROL_ZONE`, `DOCK`, `PLAY_AUDIO SIREN` trong editor~~ — **xong** (FE `b781799`) | FE | — |
| P0-4 | ~~Chặn chỉnh sửa khi `originYaw ≠ 0`; sửa `handleCanvasClick`~~ — **xong** (FE `b781799`) | FE | — |
| P0-5 | Triển khai thật: V48 trên DB VPS, ACL có `config-sync/requests`, `MQTT_ROBOT_DATABASE_ID` = `HSMIBOT_CONFIG_ROBOT_ID`, `gateway-key`, `HSMIBOT_BACKEND_URL` HTTPS, Pi chạy Robot ≥ `81385f8` (hiểu `WORKFLOW`) cùng lúc BE ≥ `d67e0de` | BE + Robot (vận hành) | Cần phê duyệt live riêng |
| P0-6 | Đo và cài `start-pose.json` thật; quy trình operator xác nhận localization | Robot (vận hành) | Không qua BE/FE |
| P0-7 | Cập nhật thông điệp lỗi start Mission: bỏ `ROBOT_CONFIGURATION_NOT_APPLIED` (BE không còn trả), thêm `ROBOT_MAP_UNAVAILABLE` | FE (`missionApi.ts`) | J13 |
| P0-8 | BE giới hạn lô `WORKFLOW` ≤ 32 command / 32 KB như Robot (hoặc tách lô) | BE | I4 |
| P0-9 | ~~Lỗi khi tạo lô sau `CHECK_IF` phải fail step/Mission rõ ràng thay vì bỏ `STEP_RESULT` không ACK~~ — **xong** (branch `fix/check-if-dispatch`) | BE | E6 |
| P0-10 | ~~Chặn `onDetect` khi `FACE_ANALYSIS_ENABLED=false`~~ — **xong** (PR #42) | BE | — |
| P0-11 | ~~Quan hệ Zone–Endpoint có thứ tự (bảng + API + UI)~~ — **xong ở BE & FE** (UI gán/sắp xếp thứ tự Endpoint cho Zone trên SLAM Studio hoàn thiện; PR #45) | BE + FE | K17, J17 |
| P0-12 | ~~Editor `PATROL_ZONE` theo contract mới và Cron Engine tự động dispatch~~ — **xong** (BE bật Cron Engine, tự khắc phục lỗi và tính lại kỳ chạy tiếp theo) | BE + FE | J16 |
| P0-13 | ~~Teleop Bridge (Web → BE REST/STOMP → MQTT `P/teleop` → Gateway → `/full/cmd_vel_nav` → smoother/collision monitor → Motor Bridge)~~ — **xong ở mức code/test offline** (WASD / D-Pad, stream 10 Hz, session + sequence, deadman 350 ms, trần vận hành 0,20 m/s & 0,50 rad/s). **Chưa nghiệm thu motor thực tế.** | FE + BE + Robot | I2, I3 |

### P1 — Nên hoàn thiện

| # | Công việc | Repo |
|---|---|---|
| P1-1 | ~~Dịch mã `status`/`lastSyncError` sang nhãn tiếng Việt~~ — **xong** (FE `b781799`) | FE |
| P1-2 | Sửa `/api/step-types` cho đúng handler | BE |
| P1-3 | Từ chối Endpoint enabled trong `KEEP_OUT`/`NO_STOP` (point-in-polygon) | BE (+ Robot admission tùy chọn) |
| P1-4 | Activation Workflow báo lỗi sớm cho action không có handler | BE |
| P1-5 | FE vẽ polygon nhiều đỉnh (≥ 3) và kiểm tra tự cắt/overlap phía client | FE |
| P1-6 | Hiển thị lớp FREE/OCCUPIED và mũi tên yaw trên canvas | FE |
| P1-7 | Lịch sử Sync request (list) | BE + FE |
| P1-8 | Quyết định lại vai trò Sync Now: hiện Robot không dùng World Model cho navigation, Zone không có consumer | BE + Robot + FE |

### P2 — Có thể làm sau

| # | Công việc | Repo |
|---|---|---|
| P2-1 | Nav2 keepout/speed costmap filter từ Zone | Robot |
| P2-2 | `DOCK` (`PATROL_ZONE` đã làm theo Endpoint — E7) | BE + Robot |
| P2-3 | Auto-sync, rollback snapshot `previous`, nhiều revision | BE + Robot |
| P2-4 | Đổi Map/multi-map, đồng bộ file bản đồ | BE + Robot |
| P2-5 | Operating geofence | BE + Robot + FE |

Không thiết kế multi-robot/fleet: hiện một Robot wire ID `hsmibot` ↔ một `MQTT_ROBOT_DATABASE_ID`.

---

## O. Tài liệu tham chiếu

**Backend (`BE-HSMIBot`)**

- `AGENTS.md` — ghi chú đầu file "Simple mission dispatch", "Manual config sync", "Current architecture"; các mục "Mapping API theo Map ID", "Phase 4 Mapping rút gọn".
- `docs/manual-configuration-sync.md`, `docs/manual-config-sync-report.md` — thiết kế & kết quả test Sync Now.
- `docs/mission-only-runtime.md` — Mission, handler, MQTT v2, dispatch `WORKFLOW` (mục "Simple dispatch").
- `docs/contracts/config-sync-v1/*` — fixture Sync.
- `docs/mqtt-v2.schema.json` — schema MQTT v2.
- `deploy/mqtt/acl.example` — ACL.
- `src/main/java/com/hsmibot/mapping/controller/{HouseMapController,MappingController}.java`
- `src/main/java/com/hsmibot/mapping/dto/MappingDtos.java`, `mapping/service/{MappingService,MapGeometry,MapImportParser}.java`, `mapping/entity/{RobotMap,Zone,Endpoint,ZoneType,EndpointType}.java`
- `src/main/java/com/hsmibot/configsync/**` — Sync Now.
- `src/main/java/com/hsmibot/mission/execution/*Handler.java` (gồm `PatrolZoneHandler`), `MissionExecutionService.java`, `StepChecks.java`; `mapping/service/ZoneEndpointResolver.java`; migration `V51__media_filesystem_storage.sql`, `V52__endpoint_zone_link.sql`, `V53__endpoint_zone_order.sql`
- `src/main/java/com/hsmibot/workflow/{controller,dto,service}/*`, `workflow/mqtt/{MqttSettings,MqttCommandService,MqttContract,PahoMqttWire,MqttInbound}.java`
- `src/main/java/com/hsmibot/robot/{api/RobotController,service/RobotTelemetryService,service/RobotService}.java`
- `src/main/java/com/hsmibot/common/api/{ApiResponse,ApiError,GlobalExceptionHandler}.java`
- `src/main/java/com/hsmibot/realtime/{WebSocketBrokerConfig,StompAuthChannelInterceptor,StompDestinations,HouseRealtimePublisher,RealtimeEvent}.java` — STOMP realtime.
- `src/main/resources/db/migration/V48__manual_robot_configuration_sync.sql`
- `.github/workflows/{ci,deploy-vps}.yml`, `deploy/{deploy-vps,verify-backend-mqtt}.sh`, `deploy/deploy_backend.py`, `deploy/migration-policy.json`, `deploy/README.md` — CI và auto-deploy.

**Robot (`HSMIBot`)**

- `ros2_ws/src/slam/maps/map_classroom_3_20261023.{yaml,pgm}`, `ros2_ws/src/navigation/config/{active-map.json,start-pose.json.example,nav2_params.yaml}`
- `ros2_ws/src/navigation/launch/hsmibot_registered_map.launch.py`
- `ros2_ws/src/robot_agent/robot_agent/{configuration.py,start_pose.py,full_navigation.py}`, `world_model/{models,store,zone_manager}.py`, `adapters/nav2_navigation.py`
- `ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/{config_sync,full_engine,full_transport,full_protocol,full_ros,localization,telemetry,protocol}.py`, `schema/mqtt-v2.schema.json`
- `docs/contracts/mqtt-v2/robot-gateway-mqtt-v2.md` — contract Gateway v2 (gồm `WORKFLOW`).
- `ops/sim/hsmibot-sim.sh`, `ros2_ws/src/simulations/hsmibot_gazebo/README.md` — mô phỏng Gazebo.
- `ros2_ws/src/robot_mqtt_gateway/test/{test_full_topics,test_config_sync,test_full_ros_and_transport,test_patrol}.py`
- `docs/manual-configuration-sync.md`, `docs/fixed-start-pose-offline.md`, `ops/mqtt/CAPTURE-MEDIA.md`, `ops/bringup/{README.md,config-sync.env.example}`, `ops/mqtt/acl.contract.example`

**Frontend Web (`FE-Web-HSMIBot`)**

- `web/src/services/{mappingApi,configurationSyncApi,workflowApi,missionApi,robotApi,realtimeClient}.ts`, `web/src/features/patrol/useHouseRealtime.ts`
- `web/src/features/mapping/components/{SlamCanvas,ConfigurationSyncPanel,RealisticMappingSidebar,ConfigureRightSidebar}.tsx`, `features/mapping/configurationTracker.ts`, `features/mapping/hooks/useLiveRobotStatus.ts`
- `web/src/features/mapping/pages/SlamStudioPage.tsx`
- `web/src/features/patrol/pages/WorkflowPanels.tsx`
- `docs/contracts/config-sync-v1/*`

**Frontend Mobile (`FE-Mobile-HSMIBot`)** — chỉ đọc `GET /api/houses/{houseId}/map`, `/api/maps/{mapId}/zones`, `/api/maps/{mapId}/endpoints`.

---

## Phụ lục: Mã lỗi thường gặp

| Code | HTTP | Ngữ cảnh | Gợi ý FE |
|---|---|---|---|
| `VALIDATION_FAILED` | 400 | DTO thiếu/sai | Hiển thị `fieldErrors` |
| `INVALID_POLYGON` | 400 | Zone < 3 / > 256 đỉnh, trùng đỉnh, tự cắt | Sửa polygon |
| `ZONE_OVERLAP` | 400 | Zone chung diện tích | Di chuyển Zone |
| `ZONE_NOT_CONVEX` | 400 | `wallFollowingEnabled` + lõm | Tắt hoặc sửa |
| `COORDINATE_OUT_OF_BOUNDS` | 400 | Ngoài Map | Đặt lại điểm |
| `INVALID_MAP_METADATA` | 400 | Frame sai, số không hợp lệ | — |
| `DUPLICATE_KEY` | 409 | `zoneKey`/`endpointKey` trùng | Đổi key |
| `RESOURCE_IN_USE` | 409 | Xóa Zone/Endpoint đang được tham chiếu | — |
| `MAP_ALREADY_EXISTS` | 409 | Import lần hai | — |
| `ROBOT_MAP_UNAVAILABLE` | 409 | Sync khi Robot chưa gán Map READY | Đăng ký Robot sau khi import Map |
| `CONFIG_SYNC_UNAVAILABLE` | 409 | Robot chưa ánh xạ MQTT | Kiểm tra `MQTT_ROBOT_DATABASE_ID` |
| `CONFIG_SYNC_IN_PROGRESS` | 409 | Start Mission khi đang SYNCING | Thử lại sau |
| `ROBOT_MAP_UNAVAILABLE` | 409 | Sync khi Robot chưa gán Map READY; hoặc start `MOVE_TO_POINT` khi House không có Map READY | Import/kích hoạt Map |
| ~~`ROBOT_CONFIGURATION_NOT_APPLIED`~~ | — | **Không còn được BE trả** (từ `d67e0de`) | FE bỏ thông điệp "nhấn Sync Now" |
| `NAVIGATION_DISABLED` | 409 | `MQTT_NAVIGATION_ENABLED` đang tắt | Liên hệ operator |
| `ROBOT_EXECUTION_UNAVAILABLE` | 503 | MQTT chưa bật cho Robot | — |
| `WORKFLOW_NOT_ACTIVE` | 409 | Tạo Mission từ Workflow chưa ACTIVE | Activate Workflow |
| `MISSION_PARAMETERS_DENIED` | 400 | Gửi `targetX`/`targetY` khi tạo Mission | Bỏ field |
| `MISSION_PAUSE_UNSUPPORTED` | 409 | Pause/Resume | Ẩn nút |
| `WORKFLOW_ACTION_NOT_EXECUTABLE` | 409 | `DOCK`, `RECEIVE_COMMAND`, … | Đổi Step |
| `WORKFLOW_ZONE_NOT_FOUND` | 409 | `zoneKey` không `ACTIVE` trên Map READY của House | Sửa key |
| `PATROL_ZONE_NO_ENDPOINTS` / `PATROL_ZONE_TOO_MANY_ENDPOINTS` | 409 | Zone chưa được gán / được gán hơn 16 Endpoint `ACTIVE` | Gán Endpoint cho Zone (D4) |
| `ENDPOINT_ZONE_CONFLICT` | 409 | Gán cho Zone một Endpoint đang thuộc Zone khác | Bỏ Endpoint khỏi Zone kia trước |
| `WORKFLOW_STATIC_CONFIG_INVALID` | 409 | staticConfig sai | Sửa Step |
| `WORKFLOW_ENDPOINT_NOT_FOUND` | 409 | `endpointKey` không `ACTIVE` trên Map READY của House (DB) | Sửa key / tạo lại Endpoint |
| `MAP_MISMATCH` | 409 / ACK | Chỉ trong luồng Sync: Map đổi hoặc file Robot khác | Kiểm tra Pi |
| `FACE_ANALYSIS_DISABLED` | 409 | Start Mission có `onDetect` khi tắt face analysis | Bật `FACE_ANALYSIS_ENABLED` hoặc bỏ `onDetect` |
| Robot `STEP_RESULT.error`: `ROS_PUBLICATION_UNCERTAIN` | — | Dispatch sang ROS lỗi, gồm cả admission bị từ chối (target không phải ô FREE, Robot bận) | Kiểm tra Endpoint / Pi |
| Robot `STEP_RESULT.error`: `PREVIOUS_STEP_FAILED` | — | Step trước trong cùng lô `WORKFLOW` lỗi | Xem step lỗi đầu tiên |
| Robot `STEP_RESULT.error`: `NAVIGATION_EXECUTION_TIMEOUT`, `EXECUTION_TIMEOUT`, `INSUFFICIENT_EXECUTION_DEADLINE` | — | Hết `timeout_seconds` / không đủ thời gian trước `expiresAt` | Tăng `timeoutSeconds` |
| Robot `STEP_RESULT.error`: `CANCELED_BY_BACKEND` | — | Người dùng cancel Mission | Mission `CANCELLED` |
| Robot `STEP_RESULT.error`: `NAV2_EXECUTION_FAILED`, `PATROL_NAVIGATION_NOT_READY` | — | `PATROL_ZONE`: một chặng Nav2 lỗi / Robot mất readiness hoặc chặng sau không được admit | Kiểm tra Endpoint, localization |
| Robot ACK: `WAYPOINT_INVALID`, `ZONE_INVALID`, `CONFIG_INVALID`, `SCHEMA_UNSUPPORTED`, `VERSION_CONFLICT`, `LOCAL_STORAGE_ERROR`, `APPLY_FAILED` | — | `lastSyncError` | Sửa dữ liệu rồi Sync lại; lỗi storage cần operator |
