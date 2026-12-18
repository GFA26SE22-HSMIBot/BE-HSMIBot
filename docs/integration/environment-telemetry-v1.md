# Environment telemetry v1 — hợp đồng Robot ↔ Backend ↔ Frontend

Phạm vi: giám sát môi trường liên tục (MQ-2, MQ-135, DHT22) độc lập Mission/Workflow.
Trạng thái tài liệu: **Backend IMPLEMENTED và đã kiểm thử offline**; Robot publisher và FE consumer
**chưa triển khai** phần `environment`. Tài liệu này là hợp đồng để Robot và FE làm độc lập.

Không có phần nào ở đây cấp quyền điều khiển, thay đổi giao thức COMMAND/ACK/STEP_RESULT/CANCEL,
hay thay thế đường `READ_ENVIRONMENT` của Workflow (`SafetyEvaluationService`) đang chạy.

Mục lục:

- [1. Kiến trúc](#1-kiến-trúc)
- [2. MQTT v2 — trường `environment`](#2-mqtt-v2--trường-environment)
- [3. Backend → FE: REST snapshot](#3-backend--fe-rest-snapshot)
- [4. Backend → FE: realtime](#4-backend--fe-realtime)
- [5. Freshness: LIVE / STALE / UNAVAILABLE](#5-freshness-live--stale--unavailable)
- [6. Alert state machine](#6-alert-state-machine)
- [7. Ngưỡng và cấu hình](#7-ngưỡng-và-cấu-hình)
- [8. Tương thích ngược](#8-tương-thích-ngược)
- [9. Robot implementation contract](#9-robot-implementation-contract)
- [10. FE integration checklist](#10-fe-integration-checklist)

---

## 1. Kiến trúc

Tái sử dụng hoàn toàn hạ tầng đang có, không tạo pipeline song song:

```
Arduino Mega (MQ-2 A0, MQ-135 A1, DHT22 D28)
  → JSON-lines serial 500 ms  (firmware/arduino_sensor_bridge)
  → Robot telemetry publisher (ros2_ws/.../telemetry.py, principal hsmibot-robot-telemetry, QoS 0, expiry 5 s)
  → MQTT P/telemetry  (P = hsmibot/v2/robots/hsmibot)
  → BE PahoMqttWire → MqttInbound → MqttContract.telemetry() → RobotTelemetryService
      ├→ GET /api/robots/{robotId}/status        (snapshot, dùng khi FE reconnect)
      ├→ STOMP /topic/houses/{houseId}/robot      robot.environment.updated
      └→ EnvironmentMonitoringService → Alert / AlertRecipient / AlertDistributionService
                                      → STOMP /topic/houses/{houseId}/alerts  alert.created
```

Không có bảng telemetry mẫu nào được thêm: trạng thái môi trường mới nhất nằm trong bộ nhớ
`RobotTelemetryService`. Chỉ **state machine + cooldown** được lưu DB (`environment_episode`).

FE **không** subscribe MQTT.

## 2. MQTT v2 — trường `environment`

Topic, QoS, expiry, principal: **không đổi** (`P/telemetry`, QoS 0, retain false, expiry 5 s).
Chỉ thêm **một key tùy chọn** `environment` vào payload `TELEMETRY`.

```json
{"schemaVersion":2,"type":"TELEMETRY","robotId":"hsmibot",
 "bootId":"0123456789abcdef0123456789abcdef","sequence":1042,
 "sentAt":"2026-11-08T03:00:00.950Z",
 "pose":{"frameId":"map","x":1.70,"y":0.60,"yaw":0.0,"ageMs":120},
 "batteryMillivolts":7900,
 "navigation":{"armed":false,"faulted":false,"graphReady":true},
 "plan":{"frameId":"map","ageMs":300,"points":[[1.70,0.60],[1.72,0.66]]},
 "environment":{"ageMs":420,"mq2RawAdc":213,"mq135RawAdc":198,"temperatureC":27.4,"humidityPct":61.0}}
```

### 2.1. Ba trạng thái của key `environment`

| Dạng trên wire | Ý nghĩa | BE suy ra |
|---|---|---|
| **không có key** | Robot không có nguồn môi trường (chưa cấu hình adapter Arduino) | Nếu BE **chưa bao giờ** thấy key `environment` cho robot này: `status.environment = null`. Telemetry cũ vẫn hợp lệ 100%. |
| `"environment": null` | Có nguồn nhưng không có mẫu dùng được (serial mất, mẫu quá cũ theo đồng hồ Robot) | Cả bốn sensor `UNAVAILABLE` |
| object | Một dòng Arduino hợp lệ | Phân loại từng sensor, xem §5 |

Dùng đúng tiền lệ của `plan`: key tùy chọn, **omit** (không phải `null`) khi Robot hoàn toàn không
có nguồn, để Backend cũ vẫn chấp nhận payload.

### 2.2. Các trường sensor

| Field | Type | Range trên wire | Null? | Nguồn |
|---|---|---|---|---|
| `ageMs` | integer | 0..60000 | **không** | Tuổi của mẫu Arduino lúc Robot gửi, theo đồng hồ monotonic của Robot |
| `mq2RawAdc` | integer | 0..65535 | có | `analogRead(A0)` nguyên bản, không scale |
| `mq135RawAdc` | integer | 0..65535 | có | `analogRead(A1)` nguyên bản, không scale |
| `temperatureC` | number | −50..150 | có | DHT22 `readTemperature()`, °C |
| `humidityPct` | number | 0..100 | có | DHT22 `readHumidity()`, % |
| `mq2` / `mq135` | object | — | **tùy chọn** | Ước tính ppm từ Robot. Cảnh báo theo ppm yêu cầu `gas=PROPANE_EQ` hoặc `CO2_EQ` tương ứng, `calibrationStatus=CALIBRATED`, `measurementStatus=READY`, `ppm` trong dải và tỷ số `rsOverR0`. Token hiệu chuẩn `READY` cũ vẫn được đọc để tương thích. |

OWNER dùng API `PUT /api/houses/{houseId}/sensor-thresholds/{metricType}` để đặt
`LPG_PPM` và `AIR_QUALITY_PPM` với `unit: "PPM"` và trường tùy chọn `hysteresis`.
Hai kênh MQ dùng ppm còn mới từ mô hình đã kiểm chứng để xét ngưỡng. ADC dành cho chẩn đoán tín hiệu và tương thích dữ liệu cũ. Mẫu lỗi và mẫu lặp không xác nhận hồi phục.
Quy trình kiểm chứng và cấu hình trên Pi nằm trong
[hướng dẫn MQ](../../../HSMIBot/docs/mq-gas-ppm-conversion.md).

`additionalProperties: false`, **đủ 5 key bắt buộc** khi object có mặt; `mq2`/`mq135` là additive. Validation
strict hiện hành giữ nguyên: duplicate key, trailing token, coercion chuỗi→số đều bị từ chối;
payload ≤ 4096 byte; retained bị từ chối.

**Về resolution ADC.** Phần cứng đã xác minh là Arduino Mega (`serial_environment.py` docstring,
`DHT_PIN = 28`), ADC **10 bit → 0..1023**; `application.properties` đã khai đúng dải này trong
`app.house.sensors.metrics.SMOKE.maximum=1023` và `AIR_QUALITY.maximum=1023`. Wire giữ bound
**0..65535** vì đó chính là bound đã chốt của output `READ_ENVIRONMENT` v2 đang chạy, nên hai đường
dùng cùng một bound và một ADC độ phân giải cao hơn sau này không phá wire. Backend **không**
hard-code 1023 ở tầng wire; dải thực của phần cứng thuộc catalog `app.house.sensors.metrics.*`.

Null: `temperatureC`/`humidityPct` là `null` khi DHT22 trả NaN (firmware đã in `null`). `mq2RawAdc`/
`mq135RawAdc` là `null` nếu Robot không đọc được chân tương ứng. **Null không bao giờ được quy thành 0.**

### 2.3. Boot/session và thứ tự

Dùng nguyên envelope hiện có, không thêm trường:

- `bootId` (32 hex) đổi khi Robot restart. Trong cùng `bootId`, chỉ `sequence` lớn hơn mới được nhận.
- `sequence` ≤ sequence đã thấy trong cùng `bootId` → **bỏ lặng** (duplicate / out-of-order).
- `bootId` mới → mọi `sequence` ≥ 1 đều là mẫu mới, kể cả `sequence = 1`.
- `robotId` phải là `"hsmibot"`; `schemaVersion` phải là `2`.
- `sentAt` chỉ để hiển thị; **không** dùng cho freshness (xem §5).

Mỗi object `environment` là **một** dòng Arduino, nên cả bốn sensor dùng chung `ageMs`. Không có
timestamp riêng từng sensor vì phần cứng không cung cấp.

### 2.4. Schema file

Đã cập nhật `docs/mqtt-v2.schema.json` (nhánh `TELEMETRY`). Theo quy ước ở
`FE-BE-ROBOT-CONTRACT.md` §I1, **ba** bản schema phải khớp byte: bản BE này, Robot
`robot_mqtt_gateway/schema/mqtt-v2.schema.json`, Robot `docs/contracts/mqtt-v2/mqtt-v2.schema.json`.
Hai bản phía Robot **chưa** được cập nhật (repo read-only trong task này) — xem §9 và blocker.

## 3. Backend → FE: REST snapshot

`GET /api/robots/{robotId}/status` và `GET /api/houses/{houseId}/robots/status` — thêm field
`environment` vào `RobotStatus`. Mọi field cũ không đổi.

```json
{"data":{
  "robotId":5,"online":true,"source":"MQTT",
  "lastSeenAt":"2026-11-08T03:00:01Z","sentAt":"2026-11-08T03:00:00.950Z",
  "pose":{"frameId":"map","x":1.25,"y":-0.4,"yaw":1.57,"ageMs":120},
  "batteryMillivolts":7900,"batteryVoltage":7.90,"batteryLevel":null,
  "navigation":{"armed":true,"faulted":false,"graphReady":true},
  "plan":{"frameId":"map","ageMs":300,"points":[{"x":1.25,"y":-0.4}]},
  "environment":{
    "receivedAt":"2026-11-08T03:00:01Z",
    "sampleAgeMs":420,
    "mq2RawAdc":{"status":"LIVE","value":213,"unit":"ADC_COUNT","metric":"SMOKE","ageMs":1420},
    "mq135RawAdc":{"status":"LIVE","value":198,"unit":"ADC_COUNT","metric":"AIR_QUALITY","ageMs":1420},
    "temperatureC":{"status":"STALE","value":27.4,"unit":"CELSIUS","metric":"TEMPERATURE","ageMs":12400},
    "humidityPct":{"status":"UNAVAILABLE","value":null,"unit":"PERCENT","metric":"HUMIDITY","ageMs":null}
  }}}
```

### 3.1. Semantics

| Field | Type | Ghi chú |
|---|---|---|
| `environment` | object hoặc `null` | `null` **chỉ khi** BE chưa từng thấy key `environment` cho robot này, **và luôn null khi `source = "DATABASE"`** (snapshot DB không bao giờ khẳng định số đo cảm biến). Robot gửi `environment: null` là **có** nguồn → object với cả bốn sensor `UNAVAILABLE`, kể cả ngay sau khi Backend restart |
| `environment.receivedAt` | ISO-8601 UTC | Thời điểm **Backend** nhận mẫu telemetry gần nhất |
| `environment.sampleAgeMs` | integer hoặc `null` | `ageMs` Robot báo; `null` khi Robot không có mẫu dùng được |
| `<sensor>.status` | enum | `LIVE` \| `STALE` \| `UNAVAILABLE` |
| `<sensor>.value` | number hoặc `null` | Giá trị thô, `null` ⇔ `UNAVAILABLE` |
| `<sensor>.unit` | enum | `ADC_COUNT` \| `CELSIUS` \| `PERCENT` — cố định theo sensor |
| `<sensor>.metric` | enum | `SMOKE` \| `AIR_QUALITY` \| `TEMPERATURE` \| `HUMIDITY` — khớp `sensor_threshold.metric` |
| `<sensor>.ageMs` | integer hoặc `null` | Tuổi **hiệu dụng**, xem §5; `null` khi `UNAVAILABLE` |

Ánh xạ sensor ⇄ metric (khớp catalog `app.house.sensors.metrics.*` đã có):
`mq2RawAdc → SMOKE (MQ2)`, `mq135RawAdc → AIR_QUALITY (MQ135)`,
`temperatureC → TEMPERATURE (DHT22)`, `humidityPct → HUMIDITY (DHT22)`.

### 3.2. Phân quyền và lỗi

Không thay đổi: `401 UNAUTHORIZED` nếu thiếu JWT, `403 HOUSE_ACCESS_DENIED` nếu không phải thành
viên ACTIVE của House chứa robot, `404 ROBOT_NOT_FOUND`. User của House khác **không** đọc được
`environment`, vì nó nằm trong cùng endpoint đã kiểm `HouseAccess.member`.

## 4. Backend → FE: realtime

STOMP `/ws`, topic `/topic/houses/{houseId}/robot`, envelope `RealtimeEvent` hiện có.

| Kênh | `eventType` | `data` |
|---|---|---|
| `robot` | `robot.environment.updated` | `{online, source, pose, batteryMillivolts, batteryLevel, navigation, plan, environment}` |

- `data.environment` có đúng shape §3.1.
- Phát khi: (a) nhận telemetry có `environment`, hoặc (b) sweep nền của Backend phát hiện tuple
  `LIVE/STALE/UNAVAILABLE` của 4 sensor **đổi** (ví dụ LIVE → STALE do hết hạn, không cần telemetry mới).
- `robot.telemetry.updated`, `robot.position.updated`, `robot.status.changed` cũng mang thêm
  `environment` trong `data` (field thêm, không phá consumer cũ).
- Alert môi trường dùng **kênh alert hiện có** không đổi: `/topic/houses/{houseId}/alerts`,
  `alert.created`, `data = {alertId, type, severity, title, status}`. Không thêm số đo hay thông tin
  người nhận vào event này — đúng privacy model đang dùng. Chi tiết theo từng người nhận lấy qua
  REST alert/notification đã có quyền.
- `alertType` môi trường: `GAS_LEAK_SUSPECTED`, `AIR_QUALITY_WARNING`, `TEMPERATURE_HIGH`, `HUMIDITY_HIGH`, cùng các cảnh báo chẩn đoán `ENVIRONMENT_SENSOR_SATURATED` và `ENVIRONMENT_SENSOR_OFFLINE` (tùy chọn).

Khi reconnect, FE đọc lại `GET /api/houses/{houseId}/robots/status` để có snapshot mới nhất.

## 5. Freshness: LIVE / STALE / UNAVAILABLE

Freshness **không** tin một mình đồng hồ Robot:

```
ageMs hiệu dụng = (now của Backend − environment.receivedAt)  +  environment.ageMs
```

| Điều kiện | Kết quả |
|---|---|
| `value == null` (sensor không trả số, hoặc `environment` null/absent) | `UNAVAILABLE`, `value = null`, `ageMs = null` |
| `ageMs` hiệu dụng > `app.environment.stale-seconds` × 1000 | `STALE` — giá trị **vẫn hiển thị**, nhưng không được đánh giá |
| còn lại | `LIVE` |

- Mặc định `stale-seconds = 10`, configurable.
- Một sensor `null` là `UNAVAILABLE` **riêng nó**, không che các sensor còn lại trong cùng mẫu.
- Backend có **sweep nền** (`RobotTelemetryService.sweep`, `app.robot.mqtt.telemetry-sweep-ms`,
  mặc định 1000 ms) chuyển LIVE → STALE và chạy lại state machine **không cần MQTT callback**.
  Robot im lặng ⇒ FE vẫn thấy STALE đúng lúc.
- Telemetry cũ **không bao giờ** bị coi là NORMAL: chỉ reading `LIVE` mới được state machine dùng.

## 6. Alert state machine

`EnvironmentMonitoringService`, bảng `environment_episode`. Một row duy nhất cho mỗi
**House + robot + metric + anomaly type** (UNIQUE constraint), nên không thể có hai episode ACTIVE
song song cho cùng một cảm biến.

```
NORMAL ──breach──> PENDING ──breach giữ ≥ debounce──> ACTIVE ──trong band ≥ recovery──> RECOVERED
   ^                  │                                  │                                  │
   └──hết breach──────┘                                  └──breach lại: reset recovery      └──breach──> PENDING
```

| Chuyển | Điều kiện |
|---|---|
| `NORMAL`/`RECOVERED` → `PENDING` | một reading `LIVE` vượt `warning_value` (`firstBreachAt = now`) |
| `PENDING` → `NORMAL` | một reading `LIVE` không vượt ngưỡng |
| `PENDING` → `ACTIVE` | vẫn breach và `now − firstBreachAt ≥ debounce` (5 s) → tạo Alert + phân phối (nếu ngoài cooldown) |
| `ACTIVE` → `ACTIVE` | còn breach, **hoặc** đã dưới ngưỡng nhưng còn trong band hysteresis → `recoverySince = null` |
| `ACTIVE` → `RECOVERED` | ngoài band hysteresis liên tục `≥ recovery` (10 s) → `closedAt`, Alert chuyển `RESOLVED` |

### 6.1. Dữ liệu không hợp lệ

Reading `STALE` / `UNAVAILABLE` / `value == null` **không** kích hoạt và **không** xác nhận recovery:

- không mở episode mới,
- episode `PENDING` → **`NORMAL`, xóa `firstBreachAt`**: cửa sổ debounce chỉ tính **một chuỗi quan sát
  hợp lệ liên tục**, mất chuỗi là mất cửa sổ, không cộng dồn thời gian cũ,
- episode `ACTIVE` **giữ ACTIVE** và **xóa** tiến độ recovery đã tích lũy — cảm biến im lặng không
  được đọc là "hết nguy hiểm".

**Khoảng cách giữa hai quan sát.** `environment_episode.last_observed_at` ghi lần quan sát **hợp lệ**
gần nhất. Khi `PENDING` nhận một breach mới mà khoảng cách tới `last_observed_at` lớn hơn
`stale-seconds`, cửa sổ debounce **khởi động lại từ sample đó** thay vì hoàn tất. Đây chính là hình
dạng của một lần restart Backend giữa cửa sổ `PENDING`: row còn trong DB nhưng không ai quan sát cảm
biến trong khoảng đó, nên thời gian "không ai nhìn" không được tính là breach. Hai quan sát cách nhau
hơn `stale-seconds` về bản chất không thể là một chuỗi liên tục, vì một sample cũ như thế đã không
còn `LIVE`.

### 6.2. Cooldown và dedup

- `dedupeKey = environment:{houseId}:{robotId}:{metric}:{anomalyType}:{episodeSeq}` → **đúng một**
  Alert row cho mỗi lần activate, không phải mỗi mẫu.
- `cooldownKey = environment|{houseId}|{robotId}|{metric}|{anomalyType}` — **không chứa severity**,
  nên severity đổi (HIGH → CRITICAL) trong episode **không** mua thêm notification.
- Notification chỉ phát khi vào ACTIVE và `now − lastNotifiedAt ≥ cooldown` (600 s).
  Breach tái diễn trong cooldown: state là `ACTIVE` (FE vẫn thấy), **không** notification mới.
- `lastNotifiedAt` + `state` + `episodeSeq` nằm trong DB ⇒ **restart Backend giữa episode ACTIVE
  hoặc trong cooldown không gây spam**.
- Cooldown toàn cục `app.alert.cooldown = PT5M` phục vụ các alert khác **không bị sửa và không bị
  tra cứu** trong đường môi trường; hai cơ chế độc lập.

### 6.3. Sensor offline (tùy chọn, mặc định TẮT)

Loại alert riêng `ENVIRONMENT_SENSOR_OFFLINE`, severity `MEDIUM`, cooldown riêng
(`sensor-offline-cooldown`, mặc định 1 h), kích hoạt sau `sensor-offline-after` (60 s) ở trạng thái
non-LIVE liên tục. Không dùng chung và không làm cạn rate limit của alert số đo nguy hiểm.
Bật bằng `app.environment.sensor-offline-enabled=true`.

### 6.4. Độc lập Mission

State machine chạy từ telemetry stream, **không** cần MissionStep/MissionEvent, không ghi
`mission_event`, không chạm ACK / STEP_RESULT / navigation / command dispatch. Đường
`READ_ENVIRONMENT` của Workflow (`SafetyEvaluationService` + `safety_evaluation`) **giữ nguyên**,
không bị thay thế; hai đường có thể cùng tồn tại.

## 7. Ngưỡng và cấu hình

### 7.1. Ngưỡng theo House — bắt buộc có trước khi đánh giá

Dùng bảng `sensor_threshold` hiện có. Một metric chỉ được đánh giá khi **tất cả** đúng:

- có row `(house_id, metric)`,
- `enabled = true`,
- `unit` khớp bảng dưới,
- `warning_value` và `critical_value` đều không null (`CHECK warning_value < critical_value` đã có từ V13).

| metric | unit bắt buộc | sensor | hướng nguy hiểm |
|---|---|---|---|
| `LPG_PPM` | `PPM` | MQ-2 | GTE |
| `AIR_QUALITY_PPM` | `PPM` | MQ-135 | GTE |
| `TEMPERATURE` | `CELSIUS` | DHT22 | `app.safety.temperature-comparison` (GTE) |
| `HUMIDITY` | `PERCENT` | DHT22 | `app.safety.smoke-comparison` (GTE) |

**Thiếu ngưỡng ⇒ evaluation bị vô hiệu cho metric đó, nhưng raw reading vẫn hiển thị đầy đủ.**
Backend **không** hard-code ngưỡng nguy hiểm cho MQ-2/MQ-135 vì chưa có calibration được xác minh.

LPG dùng mức `HIGH`, CO₂ tương đương dùng `WARNING`. Nhiệt độ và độ ẩm dùng `CRITICAL` khi chạm ngưỡng trên, hoặc `HIGH` khi chạm ngưỡng cảnh báo.

Khi OWNER thay đổi giá trị, đơn vị hoặc trạng thái bật/tắt qua API, các episode ngưỡng đang
`PENDING` của metric trong House được đưa về `NORMAL`; quan sát tiếp theo bắt đầu debounce mới.
Lưu lại cấu hình không đổi không reset debounce. Episode đang `ACTIVE` không tự đóng chỉ vì
thay đổi cấu hình. Phần này không thay đổi episode cảm biến offline.

### 7.2. Hysteresis

Cột **mới, additive, nullable** `sensor_threshold.hysteresis_value` (V59). Band recovery:

- GTE: phải đọc `< warning_value − hysteresis` mới tính là đã hồi phục.
- LTE: phải đọc `> warning_value + hysteresis`.
- `null` → dùng `app.environment.default-hysteresis` (mặc định `0`, nghĩa là về dưới đúng ngưỡng
  warning là bắt đầu đếm recovery). Không tự sinh giá trị nguy hiểm nào.

### 7.3. Properties

| Property | Env | Default | Ý nghĩa |
|---|---|---|---|
| `app.environment.stale-seconds` | `ENVIRONMENT_STALE_SECONDS` | `10` | Ngưỡng STALE (1..600) |
| `app.environment.debounce` | `ENVIRONMENT_DEBOUNCE` | `PT5S` | Breach phải giữ bao lâu mới ACTIVE |
| `app.environment.recovery` | `ENVIRONMENT_RECOVERY` | `PT10S` | Trong band bao lâu mới RECOVERED |
| `app.environment.cooldown` | `ENVIRONMENT_COOLDOWN` | `PT600S` | Giãn cách notification theo House+robot+sensor+anomaly |
| `app.environment.sensor-offline-enabled` | `ENVIRONMENT_SENSOR_OFFLINE_ENABLED` | `false` | Bật alert sensor offline |
| `app.environment.sensor-offline-after` | `ENVIRONMENT_SENSOR_OFFLINE_AFTER` | `PT60S` | Non-LIVE bao lâu mới báo |
| `app.environment.sensor-offline-cooldown` | `ENVIRONMENT_SENSOR_OFFLINE_COOLDOWN` | `PT1H` | Rate limit riêng của alert đó |
| `app.environment.default-hysteresis` | `ENVIRONMENT_DEFAULT_HYSTERESIS` | `0` | Fallback khi `hysteresis_value` null |

Không đổi: `app.alert.cooldown`, `app.robot.mqtt.*`, `app.safety.*`, `app.house.sensors.metrics.*`.

### 7.4. Runbook xác minh V58 → V59 trên PostgreSQL

Test `PostgresEnvironmentMigrationTest` là **opt-in**, chỉ chạy khi có biến môi trường, và tự từ chối
nếu database không đúng tên dùng-một-lần hoặc user là superuser. **Không bao giờ trỏ vào VPS/staging.**

```bash
# 1. Một PostgreSQL local dùng-một-lần (ví dụ container tạm; cần quyền chạy Docker).
docker run -d --name hsmibot-env-v59 -p 55433:5432 \
  -e POSTGRES_PASSWORD=local-only -e POSTGRES_DB=postgres postgres:16

# 2. Database dùng-một-lần + owner KHÔNG superuser (tên phải khớp pattern test kiểm tra).
docker exec -i hsmibot-env-v59 psql -U postgres -v ON_ERROR_STOP=1 <<'SQL'
CREATE ROLE hsmibot_env LOGIN PASSWORD 'local-only' NOSUPERUSER NOCREATEDB NOCREATEROLE;
CREATE DATABASE hsmibot_env_migration_local OWNER hsmibot_env;
SQL

# 3. Chạy test.
cd BE-HSMIBot
ENV_MIGRATION_TEST_URL='jdbc:postgresql://127.0.0.1:55433/hsmibot_env_migration_local' \
ENV_MIGRATION_TEST_USERNAME=hsmibot_env \
ENV_MIGRATION_TEST_PASSWORD=local-only \
  mvn -o test -Dtest=PostgresEnvironmentMigrationTest

# 4. Hibernate ddl-auto=validate toàn ứng dụng (bước riêng, cần cả Spring context).
SPRING_DATASOURCE_URL='jdbc:postgresql://127.0.0.1:55433/hsmibot_env_migration_local' \
SPRING_DATASOURCE_USERNAME=hsmibot_env SPRING_DATASOURCE_PASSWORD=local-only \
FLYWAY_ENABLED=true MQTT_ENABLED=false \
  mvn -o spring-boot:run   # dừng ngay khi log báo Flyway + Hibernate validate thành công

# 5. Dọn.
docker rm -f hsmibot-env-v59
```

Test kiểm: Flyway migrate V58 → V59 thành công và `validate` pass, không còn migration pending, dữ liệu
`sensor_threshold` có từ V58 còn nguyên, `hysteresis_value` thêm mới và **nullable**, bảng
`environment_episode` đủ 17 cột + `uq_environment_episode` + `ck_environment_episode_state` +
`ix_environment_episode_house` + 3 foreign key, chèn trùng key bị DB chặn, state lạ bị chặn, và kiểu
cột khớp JPA mapping. Không migration nào trước V59 bị sửa.

### 7.5. Prerequisites trước khi dữ liệu môi trường có tác dụng

1. `MQTT_ENABLED=true` và `MQTT_ROBOT_DATABASE_ID` trỏ đúng robot (telemetry chỉ chảy khi MQTT bật).
2. Robot publish `environment` trong `TELEMETRY` (chưa có — §9).
3. OWNER của House đã lưu `sensor_threshold` cho metric muốn giám sát, đúng unit, `enabled = true`.
   Chưa lưu ⇒ chỉ hiển thị, không alert. Đây là **chủ đích**, không phải bug.
4. Flyway V59 đã áp dụng (xem blocker).

## 8. Tương thích ngược

| Tình huống | Hành vi |
|---|---|
| Robot cũ gửi `TELEMETRY` không có `environment` | Hợp lệ. `status.environment = null`. Pose/battery/navigation/plan và `online` không bị ảnh hưởng. |
| Robot gửi `plan` nhưng không `environment`, hay ngược lại, hay cả hai, hay không cái nào | Cả 4 tổ hợp đều hợp lệ (validation đổi từ "2 field-set cố định" sang "required set + subset của optional set") |
| FE cũ đọc `RobotStatus` | `environment` là field **thêm**; mọi field cũ nguyên vẹn |
| FE cũ nhận `robot.telemetry.updated` | `data.environment` là key thêm |
| Workflow `READ_ENVIRONMENT` | Không đổi một dòng nào trong output contract hay `SafetyEvaluationService` |
| Lệnh COMMAND / COMMAND_ACK / STEP_RESULT / RESULT_ACK / CANCEL / TELEOP | Không đổi |

## 9. Robot implementation contract

Phần Robot **chưa làm**; đây là đúng những gì cần, không phải đoán:

1. `TelemetryState` thêm `self.environment = None`, cập nhật qua callback từ
   `SerialEnvironmentAdapter.read_sample()` (hoặc một node ROS bọc nó), lưu
   `((mq2_raw, mq135_raw, temperature_c, humidity_pct), self.monotonic())`.
2. Thêm `ENVIRONMENT_FRESH_SECONDS` (đề xuất `5.0`, cùng bậc với `POSE_FRESH_SECONDS`) và dùng
   `self._fresh(...)` đang có.
3. Trong `snapshot()`:
   - Nếu adapter **không được cấu hình**: **không** đặt key `environment` (giống `plan`).
   - Nếu có cấu hình nhưng `_fresh` trả `None`: `value['environment'] = None`.
   - Nếu có mẫu tươi: `value['environment'] = dict(ageMs=int(age*1000), mq2RawAdc=..., mq135RawAdc=...,
     temperatureC=..., humidityPct=...)` — đủ **cả 5 key**, giá trị không đọc được là `None`.
4. `temperatureC`/`humidityPct` làm tròn 1 chữ số thập phân (firmware đã in 1 chữ số).
   `mq2RawAdc`/`mq135RawAdc` là **int** nguyên bản, không scale, không clamp xuống 1023.
5. `ageMs` phải trong `0..60000`; mẫu già hơn thì gửi `environment: None`.
6. Giữ nguyên QoS 0, retain false, expiry 5 s, principal `hsmibot-robot-telemetry`, `canonical()`.
7. Cập nhật **cả hai** bản schema phía Robot cho khớp byte với `BE docs/mqtt-v2.schema.json`
   (`robot_mqtt_gateway/schema/mqtt-v2.schema.json`, `docs/contracts/mqtt-v2/mqtt-v2.schema.json`).
8. Test Robot cần có: payload đủ 5 key, DHT22 NaN → `null`, mẫu quá cũ → `environment: None`,
   không cấu hình → không có key, và `canonical()` vẫn pass.

Robot **không** cần: topic mới, principal mới, ngưỡng, state machine, hay bất kỳ thay đổi nào ở
command/ACK/result/cancel.

## 10. FE integration checklist

- [ ] Đọc `environment` từ `GET /api/robots/{robotId}/status` (hoặc `/api/houses/{houseId}/robots/status`)
      cho lần render đầu và **mỗi lần reconnect WebSocket**.
- [ ] Subscribe `/topic/houses/{houseId}/robot`, xử lý `robot.environment.updated` (và nhận
      `environment` kèm trong `robot.telemetry.updated`).
- [ ] `environment == null` → hiển thị "chưa có dữ liệu môi trường", **không** hiển thị 0.
- [ ] Render theo từng sensor `status`:
      `LIVE` → giá trị bình thường; `STALE` → giá trị **mờ/có nhãn "số đo cũ"** kèm `ageMs`;
      `UNAVAILABLE` → "—" hoặc "mất tín hiệu", **tuyệt đối không render 0**.
- [ ] Không suy ra an toàn từ raw value ở FE: trạng thái nguy hiểm chỉ đến từ alert của Backend.
- [ ] Alert môi trường đọc qua kênh `alerts` + REST alert/notification hiện có (`alert.created` chỉ
      có `{alertId, type, severity, title, status}`; chi tiết lấy bằng REST đã phân quyền).
- [ ] Đơn vị lấy từ `<sensor>.unit`, không hard-code; `metric` dùng để map sang cấu hình ngưỡng của House.
- [ ] Không subscribe MQTT, không tự tính STALE (Backend đã tính và sẽ đẩy khi tuple đổi).
- [ ] Màn hình cấu hình ngưỡng: nếu House chưa có `sensor_threshold` cho metric, nói rõ "đang hiển thị,
      chưa cảnh báo"; có thể cho OWNER nhập `hysteresisValue` (nullable).

---

## Tham chiếu

- Wire schema: `docs/mqtt-v2.schema.json` (nhánh `TELEMETRY`)
- Hợp đồng tổng: `docs/integration/FE-BE-ROBOT-CONTRACT.md` §H3/§H4/§I
- Validation: `workflow/mqtt/MqttContract.telemetry()`
- Snapshot/freshness/realtime: `robot/service/RobotTelemetryService`
- State machine: `environment/service/EnvironmentMonitoringService`, `environment/entity/EnvironmentEpisode`
- Phân phối alert: `alert/service/AlertDistributionService.distributeEnvironmentAlert`
- Migration: `src/main/resources/db/migration/V59__environment_monitoring.sql`
- Test: `src/test/java/com/hsmibot/environment/EnvironmentMonitoringIntegrationTest.java`
- Robot firmware/adapter (read-only): `HSMIBot/firmware/arduino_sensor_bridge/arduino_sensor_bridge.ino`,
  `HSMIBot/ros2_ws/src/robot_agent/robot_agent/adapters/serial_environment.py`,
  `HSMIBot/ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/telemetry.py`
