# Hướng Dẫn Bộ Functional Test Report 5 (BE, Web & Mobile)

Tài liệu này mô tả chi tiết cấu trúc bộ **239 Functional Test Cases** phục vụ **Report 5 — Functional Requirements Test Report (`FA26SE017_Test_Report_v2.1`)**, cách đối chiếu với từng mã test case trong Excel, giải thích số lượng test khi chạy lệnh, và hướng dẫn chạy kiểm tra ở cả **Backend**, **Frontend Web** và **Frontend Mobile**.

---

## 1. Tổng Quan Bộ Functional Test (`v2.1`)

- **Phạm vi nghiệp vụ:** Phủ đủ **6 nhóm FR (`FR 3.2`–`FR 3.7`)** tương ứng **28 chức năng** của hệ thống HSMIBot (`27` workflow cases `WF1_01`–`WF5_05` + `212` functional cases `TC_3_*` = **239 test cases**, đạt **100.00% PASS** trên nhánh `main`).
- **Không sửa code sản phẩm:** Toàn bộ 11 file test/hạ tầng mới chỉ nằm trong các thư mục `test` (`src/test`, `web/test`, `test/`), không chỉnh sửa bất kỳ dòng source code chạy thật nào (`src/main`, `web/src`, `src/`).
- **Phạm vi loại trừ trên Windows (`HSMIBot` Robot):** Repo `HSMIBot` (Raspberry Pi 5 / ROS 2 / Python AI) phụ thuộc môi trường Linux + ROS 2 + camera/AI runtime nên không chạy bộ test Robot trên Windows và không đưa vào tổng 239 cases của Report 5 bản Windows này.
- **Lưu ý Function 10 (`FR 3.3`):** Theo đúng code thực tế trên `main`, Function 10 kiểm thử **Protect Household Ownership and Step-Up Reauthentication** (`Ownership & Step-Up`, bảo vệ quyền chủ nhà bất biến & xác thực bước hai bằng mật khẩu) thay cho tên cũ `Transfer Household Ownership`.

### Phân bổ 239 test cases theo 6 nhóm FR

| Nhóm Module | Số hàm | Số test cases | Phân bổ chính |
| --- | --- | --- | --- |
| **FR 3.2 Auth & Account** (`3.2.1`–`3.2.5`) | 5 | **45** | Đăng ký, OTP 6 số, Google Sign-In/Link, JWT & Refresh Token, Profile/Password |
| **FR 3.3 House & Policy** (`3.3.1`–`3.3.5`) | 5 | **44** | Household CRUD/Admin guard, Members, Lời mời 7 ngày, Access Policy & Away Mode, Ownership Protection |
| **FR 3.4 Mapping & Nav** (`3.4.1`–`3.4.5`) | 5 | **38** | Mapping Studio (`WF5_01`–`WF5_05`), Multi-Map Switch/Rollback, 2D Zones/Points, Sync Now, Pose & Direct Goal |
| **FR 3.5 Workflow & Mission** (`3.5.1`–`3.5.4`) | 4 | **35** | Patrol Workflows & Timeouts, Recurring Schedules, Missions (`WF1_01`–`WF1_06`), Mission Events & History |
| **FR 3.6 Camera & Voice** (`3.6.1`–`3.6.4`) | 4 | **36** | Live Camera & Limits, Manual Teleop & Soft Stop, Standalone Captures, Voice/AI Assistant (`WF4_01`–`WF4_05`) |
| **FR 3.7 Face, Safety & Alert** (`3.7.1`–`3.7.5`) | 5 | **41** | Face Enrollment & Visitors (`WF2_01`–`WF2_06`), Face Gallery Sync & Live, Env Sensors (`WF3_01`–`WF3_02`), Live Fire (`WF3_03`–`WF3_04`), Alerts & Evidence (`WF3_05`) |
| **Tổng cộng** | **28** | **239** | **153 Backend + 50 Web + 36 Mobile (100% PASS)** |

---

## 2. Vì Sao Khi Chạy `npm test` Ở Web & Mobile Thấy Nhiều Hơn 50 / 36 Tests?

Lệnh `npm test` trong Web và Mobile quét **tất cả file `*.test.ts` / `*.test.tsx`** trong thư mục `test/`, bao gồm cả **bộ unit/integration test cũ đã có sẵn của nhóm trên nhánh `main`** cộng thêm **các file functional test mới viết cho Report 5**:

| Repo | Test có sẵn trên `main` | Test mới cho Report 5 | Tổng khi chạy `npm test` / cả gói |
| --- | --- | --- | --- |
| **BE (`BE-HSMIBot`)** | Hàng trăm unit/integration test theo từng module (`auth`, `media`, `voice`...) | **153** tests (`com.hsmibot.functional.Fr32`–`Fr37`) | Chỉ cần chạy `-Dtest="Fr32...,...,Fr37..."` để chạy riêng 153 tests Report 5 |
| **Web (`FE-Web-HSMIBot/web`)** | **325** tests | **50** tests (`24 + 26`) | **375 / 375 PASS** |
| **Mobile (`FE-Mobile-HSMIBot`)** | **41** tests | **36** tests (`18 + 18`) | **77 / 77 PASS** |

---

## 3. Chi Tiết Từng File Test Trong 3 Repo

### 3.1 Backend (`BE-HSMIBot/src/test/java/com/hsmibot/functional/`) — 153 Tests

| File | Số tests | Phạm vi chính & Mã test |
| --- | --- | --- |
| `BaseFunctionalTest.java` | *(Base)* | Khởi tạo Spring Boot Test (`H2`), `MockMvc`, `@MockitoBean EmailService / GoogleTokenVerifier / MqttWire / MediaUploadRecovery`, `@MockitoSpyBean FaceAiClient`, và `MediaStorage` in-memory `ConcurrentHashMap` (tránh lỗi Windows NTFS `NOFOLLOW_LINKS`). |
| `Fr32AuthFunctionalTest.java` | **31** | `TC_3_2_01`–`TC_3_2_31`: Đăng ký, OTP 6 chữ số & cooldown, Google Sign-In/Link (`409 GOOGLE_LINK_REQUIRED`), JWT/Refresh rotation & reuse revocation, Profile/Password/Step-up. |
| `Fr33HouseFunctionalTest.java` | **30** | `TC_3_3_01`–`TC_3_3_30`: Household CRUD & giới hạn 1 nhà/account, chặn `ADMIN`, Member không-account/có-account, lời mời 7 ngày (accept/resend/revoke), Policy 7 quyền & Away Mode, Ownership Protection. |
| `Fr34MappingFunctionalTest.java` | **24** | `WF5_01`–`WF5_05`, `TC_3_4_01`–`TC_3_4_19`: Mapping Studio scan/preview/discard/save, Multi-Map import/activate/rollback (`APPLY_MAP` + SHA-256 telemetry), Zones/Endpoints (`KEEP_OUT`/`SPEED`), `Sync Now` ACK, Initial Pose & Direct Goal. |
| `Fr35MissionFunctionalTest.java` | **21** | `WF1_01`–`WF1_06`, `TC_3_5_01`–`TC_3_5_15`: Workflow versioning/lock/retired `CAPTURE_MEDIA`, `MOVE_TO_POINT` (1..600s) & `PATROL_ZONE` (1..120s), Schedules & busy conflicts, Mission start/progress/cancel/timeout & Event history. |
| `Fr36CameraVoiceFunctionalTest.java` | **22** | `WF4_01`–`WF4_05`, `TC_3_6_01`–`TC_3_6_17`: Live Camera relay (tối đa 3 viewers/policy/offline), Manual Teleop & Stop, Standalone Captures (`claim`/`LOCAL_READY`/upload/`AVAILABLE`, dùng `asyncDispatch` đợi `StreamingResponseBody` + `ETag`/`304`), Voice commands (`confirm`/`selectedOptionIds`/TTS) & AI conversations. |
| `Fr37SafetyAlertFunctionalTest.java` | **25** | `WF2_01`–`WF2_06`, `WF3_01`–`WF3_05`, `TC_3_7_01`–`TC_3_7_14`: Face enrollment 5 slots + Visitor 3 slots, Gallery manifest/version & `READY`/`ERROR` ACK, Live recognition (`KNOWN`/`UNKNOWN`/`UNVERIFIED`), Environment `LIVE`/`STALE`/`PENDING`->`ACTIVE`->`RECOVERED`, Live Fire (`fire` vs từ chối `smoke`) & evidence/policy, Alerts & evidence unlink. |

> **Lưu ý khi chạy BE trên máy local:** Thư mục `BE-HSMIBot/var/avatars/` có thể được sinh ra tạm khi chạy các test upload avatar/face — không cần commit thư mục tạm này lên Git.

### 3.2 Frontend Web (`FE-Web-HSMIBot/web/test/`) — 50 Tests Mới

| File | Số tests | Phạm vi chính & Mã test |
| --- | --- | --- |
| `functionalAuthHouseMap.test.ts` | **24** | `TC_3_2_32`–`39`, `TC_3_3_31`–`38`, `TC_3_4_20`–`27`: Web auth headers, `ADMIN_WEB_ONLY` & `MEMBER_MOBILE_ONLY`, OTP error mapping, House & Invitation query API, `Away Mode`, Multi-Map gates (`PENDING`/`EXPIRED`), chuyển đổi tọa độ World <-> Pixel/Percent, `Sync Now` & Direct Goal helpers. |
| `functionalMissionCameraAlert.test.ts` | **26** | `TC_3_5_16`–`23`, `TC_3_6_18`–`25`, `TC_3_7_15`–`24`: Mapping lỗi `CAPTURE_MEDIA` & `NAVIGATION_EXECUTION_TIMEOUT`, Robot pose freshness, Teleop `READY`/`OFFLINE`/`BUSY`, WASD+D-pad axes & clamping, Capture API error mapping, chuẩn hóa dấu tiếng Việt voice commands, Face 5/3-slot hints, Gallery SHA-256 sync check, Stranger location sanitization, Gas PPM units, Fire severity tones & Alert notification fallback. |

### 3.3 Frontend Mobile (`FE-Mobile-HSMIBot/test/`) — 36 Tests Mới

| File | Số tests | Phạm vi chính & Mã test |
| --- | --- | --- |
| `functionalMobileAuthHouse.test.ts` | **18** | `TC_3_2_40`–`45`, `TC_3_3_39`–`44`, `TC_3_4_28`–`33`: Native client (`X-Client-Type: mobile`, strip Origin/Cookie, chặn URL ngoài Backend), 401 token refresh & `singleFlight`, Multipart `FormData` upload, `AbortSignal`, House selection & Policy polling matrix (`HOUSE_POLICY_DENIED`), UTC->VN time, Mobile scoped runtime/zone/routeRows checks. |
| `functionalMobileOpsSafety.test.ts` | **18** | `TC_3_5_24`–`29`, `TC_3_6_26`–`31`, `TC_3_7_25`–`30`: Workflow pagination envelope, Schedule actor tags, Idempotency mission create & terminal states, `RuntimeApiError`, Mobile Teleop clamping & slider/deg conversion, CaptureMode inference (`SNAPSHOT`/`VIDEO`), AI chat history pagination (`7` + `+10`), Mobile role boundaries, `LIVE`/`STALE`/`UNAVAILABLE` sensors, NaN speed guard & Mobile alert timestamps. |

---

## 4. Hướng Dẫn Chạy Test Chi Tiết

### 4.1 Yêu cầu môi trường
- **Backend:** Java **JDK 21** (`JAVA_HOME` trỏ tới JDK 21) + Maven Wrapper có sẵn (`mvnw.cmd` trên Windows hoặc `./mvnw` trên macOS/Linux).
- **Web & Mobile:** **Node.js 22/24+** (bản đã cài sẵn `npm`, `tsx` trong `FE-Web-HSMIBot/web/node_modules`).

### 4.2 Chạy Backend (`BE-HSMIBot`)

Mở terminal tại `BE-HSMIBot`:

**Trên Windows PowerShell / VS Code Terminal:**
```powershell
# (Nếu JAVA_HOME chưa trỏ sẵn về JDK 21, set tạm cho phiên terminal hiện tại)
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.10'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

# Chạy đầy đủ cả 6 bộ functional test Report 5 (153 tests)
.\mvnw.cmd test -Dtest="Fr32AuthFunctionalTest,Fr33HouseFunctionalTest,Fr34MappingFunctionalTest,Fr35MissionFunctionalTest,Fr36CameraVoiceFunctionalTest,Fr37SafetyAlertFunctionalTest"
```

**Chạy nhanh riêng từng bộ (khi kiểm tra 1 module):**
```powershell
.\mvnw.cmd test -Dtest="Fr36CameraVoiceFunctionalTest"
```

**Hoặc bấm chạy trực tiếp trong IDE:** Mở bất kỳ file `Fr3*FunctionalTest.java` trong IntelliJ IDEA hoặc VS Code (Extension Pack for Java) rồi nhấn nút **Run ▶** ngay cạnh tên class hoặc tên hàm `@Test`.

### 4.3 Chạy Frontend Web (`FE-Web-HSMIBot/web`)

Mở terminal tại `FE-Web-HSMIBot\web`:

```powershell
# Cách 1: Chạy toàn bộ test Web (325 test cũ + 50 test Report 5 = 375 tests)
npm test

# Cách 2: Chỉ chạy đúng 2 file functional test của Report 5 (50 tests)
node --import tsx --test test/functionalAuthHouseMap.test.ts test/functionalMissionCameraAlert.test.ts
```

### 4.4 Chạy Frontend Mobile (`FE-Mobile-HSMIBot`)

Mở terminal tại `FE-Mobile-HSMIBot`:

```powershell
# Cách 1: Chạy toàn bộ test Mobile (41 test cũ + 36 test Report 5 = 77 tests)
npm test

# Cách 2: Chỉ chạy đúng 2 file functional test của Report 5 (36 tests)
node --experimental-strip-types --test test/functionalMobileAuthHouse.test.ts test/functionalMobileOpsSafety.test.ts
```

---

## 5. Cách Đối Chiếu 1-1 Với Report 5

Mỗi `@DisplayName(...)` (Backend) và tiêu đề `test(...)` (Web/Mobile) đều tuân theo chuẩn:

```text
<Test Case ID> | <Tên Module / Chức năng> | <Mô tả kịch bản test>
```

Ví dụ:
- `WF4_05 | Media Gallery & Robot Capture | Execute end-to-end capture workflow from owner create through LOCAL_READY, upload, AVAILABLE, and ETag download` -> khớp 1-1 với dòng **`WF4_05`** trong sheet `Capture Requests` của `Report5_Test Report.xlsx`, cột `Note` ghi rõ `Verified automated BE test (Fr36CameraVoiceFunctionalTest.java).`.
- Tổng thể Report 5 (`v2.1`): **239 / 239 Passed (0 Failed, 0 Pending, 100.00% Coverage)** ở cả 3 vòng.
