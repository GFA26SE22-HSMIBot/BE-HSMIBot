# Hướng Dẫn Chi Tiết Bộ Unit Test Report 5 (`FA26SE017_Unit Test_v3.3`)

Tài liệu này mô tả đầy đủ quy trình thực hiện, cấu trúc ma trận **234 Unit Test Cases** (`UT-AUTO-001`–`UT-AUTO-234`), cách phân biệt với bộ **239 Functional Test Cases**, danh sách toàn bộ file test có sẵn trên nhánh `main` của **Backend (`BE-HSMIBot`)**, **Frontend Web (`FE-Web-HSMIBot`)**, **Frontend Mobile (`FE-Mobile-HSMIBot`)**, cùng hướng dẫn chạy kiểm thử và tái xuất báo cáo Excel/Word trên Windows.

---

## 1. Tổng Quan & Nguyên Tắc Thực Hiện (`v3.3`)

- **100% code test có sẵn trên `main`:** Toàn bộ 234 unit test cases ánh xạ 1-to-1 vào các file unit test đã có sẵn của nhóm trong `BE-HSMIBot` (`src/test/java/`), `FE-Web-HSMIBot` (`web/test/`) và `FE-Mobile-HSMIBot` (`test/`). Không thêm test giả và không sửa bất kỳ dòng source code sản phẩm nào (`src/main`, `web/src`, `src/`).
- **Tổng kết quả xác minh thực chạy:** **234 / 234 Passed** (`0 Failed`, `0 Untested`), phân loại thành **`111` Normal (`N`)**, **`102` Abnormal (`A`)**, **`21` Boundary (`B`)** trải trên **25 sheet hàm (`UT-01`–`UT-25`)**.
- **Vì sao Web runner báo `70` tests nhưng Report 5 ghi `66`?** Khi chạy 7 file Web unit test, runner Node.js thực thi tổng cộng `70` test cases; script thu thập chứng cứ (`capture_report5_units.py`) giữ đúng `66` behavioral unit cases và loại `4` kiểm tra tĩnh (`WEB_SOURCE_CHECKS`) vốn chỉ đọc nội dung file nguồn/`nginx.conf` để kiểm tra wiring.
- **Vì sao loại Robot (`HSMIBot`)?** 18 unit test cases Python của Robot (`test_zone_resolver.py`, `test_scan_match.py`, `test_serial_environment.py`) phụ thuộc `pytest`, `numpy` và môi trường ROS 2 nên không chạy được trên cấu hình Windows local hiện tại; theo quy tắc chỉ ghi nhận test chạy thực tế được, 18 case này đã được loại bỏ khỏi bản `v3.3`.
- **Phân biệt với Functional Test Report (`Report5_Test Report.xlsx`):**
  - `Report5_Unit Test.xlsx` (`v3.3`, **234 cases**): Kiểm thử mức **hàm/class cô lập** (Mock/Stub) theo ma trận tham số đầu vào `Condition` (`Precondition`, `Parameters`) và đầu ra `Confirm` (`Return`, `Exception`, `Log message`).
  - `Report5_Test Report.xlsx` (`v2.1`, **239 cases**): Kiểm thử mức **chức năng/luồng người dùng** (`FR 3.2`–`FR 3.7` và `WF1`–`WF5`) qua 3 vòng IT/ST/AT (tách ở nhánh `test/report5-functional-suites`).

### Phân bổ 234 cases theo 6 nhóm tính năng

| Nhóm tính năng | Sheet hàm | Mã Case ID | Số cases | Thành phần |
| --- | --- | --- | --- | --- |
| **Authentication** | `UT-01`–`UT-03` | `UT-AUTO-001`–`UT-AUTO-030` | **30** | 17 Backend + 6 Web + 7 Mobile |
| **House Access** | `UT-04` | `UT-AUTO-031`–`UT-AUTO-042` | **12** | 1 Backend + 11 Mobile |
| **Mapping and Navigation** | `UT-05`–`UT-08` | `UT-AUTO-043`–`UT-AUTO-087` | **45** | 21 Backend + 24 Web |
| **Workflows and Missions** | `UT-09`–`UT-13` | `UT-AUTO-088`–`UT-AUTO-137` | **50** | 21 Backend + 17 Web + 12 Mobile |
| **Camera Voice and Control** | `UT-14`–`UT-20` | `UT-AUTO-138`–`UT-AUTO-185` | **48** | 35 Backend + 10 Web + 3 Mobile |
| **Face Safety and Alerts** | `UT-21`–`UT-25` | `UT-AUTO-186`–`UT-AUTO-234` | **49** | 40 Backend + 9 Web |
| **Tổng cộng** | **`UT-01`–`UT-25` (25 sheets)** | **`UT-AUTO-001`–`UT-AUTO-234`** | **234** | **135 Backend + 66 Web + 33 Mobile** |

---

## 2. Ánh Xạ Đầy Đủ 25 Sheet Hàm (`UT-01`–`UT-25`) Trong `Report5_Unit Test.xlsx`

| Sheet Code | Tên Sheet / Chức năng | Nhóm tính năng | Thành phần | Khoảng Case ID | Số cases |
| --- | --- | --- | --- | --- | --- |
| `UT-01` | `Account Access` | Authentication | Backend | `UT-AUTO-001`–`UT-AUTO-008` | 8 |
| `UT-02` | `Google Token and Account ID` | Authentication | Backend | `UT-AUTO-009`–`UT-AUTO-017` | 9 |
| `UT-03` | `Web and Mobile Sessions` | Authentication | Web + Mobile | `UT-AUTO-018`–`UT-AUTO-030` | 13 |
| `UT-04` | `Household Access` | House Access | Backend + Mobile | `UT-AUTO-031`–`UT-AUTO-042` | 12 |
| `UT-05` | `Map Files and Zones` | Mapping and Navigation | Backend | `UT-AUTO-043`–`UT-AUTO-051` | 9 |
| `UT-06` | `Robot Localization` | Mapping and Navigation | Backend | `UT-AUTO-052`–`UT-AUTO-063` | 12 |
| `UT-07` | `Mapping Studio` | Mapping and Navigation | Web | `UT-AUTO-064`–`UT-AUTO-075` | 12 |
| `UT-08` | `Multi-Map Management` | Mapping and Navigation | Web | `UT-AUTO-076`–`UT-AUTO-087` | 12 |
| `UT-09` | `Mission States and Conditions` | Workflows and Missions | Backend | `UT-AUTO-088`–`UT-AUTO-096` | 9 |
| `UT-10` | `Workflow Validation` | Workflows and Missions | Backend | `UT-AUTO-097`–`UT-AUTO-108` | 12 |
| `UT-11` | `Vision and Patrol Setup` | Workflows and Missions | Web | `UT-AUTO-109`–`UT-AUTO-119` | 11 |
| `UT-12` | `Web Mission Events` | Workflows and Missions | Web | `UT-AUTO-120`–`UT-AUTO-125` | 6 |
| `UT-13` | `Mobile Missions` | Workflows and Missions | Mobile | `UT-AUTO-126`–`UT-AUTO-137` | 12 |
| `UT-14` | `Media Access` | Camera Voice and Control | Backend | `UT-AUTO-138`–`UT-AUTO-141` | 4 |
| `UT-15` | `Manual Control Rules` | Camera Voice and Control | Backend | `UT-AUTO-142`–`UT-AUTO-151` | 10 |
| `UT-16` | `Manual Control Responses` | Camera Voice and Control | Backend | `UT-AUTO-152`–`UT-AUTO-161` | 10 |
| `UT-17` | `MJPEG Parsing` | Camera Voice and Control | Backend | `UT-AUTO-162`–`UT-AUTO-167` | 6 |
| `UT-18` | `Voice Requests` | Camera Voice and Control | Backend | `UT-AUTO-168`–`UT-AUTO-172` | 5 |
| `UT-19` | `Web Camera` | Camera Voice and Control | Web | `UT-AUTO-173`–`UT-AUTO-182` | 10 |
| `UT-20` | `Mobile Speed Controls` | Camera Voice and Control | Mobile | `UT-AUTO-183`–`UT-AUTO-185` | 3 |
| `UT-21` | `Alerts and Robot Pose` | Face Safety and Alerts | Backend | `UT-AUTO-186`–`UT-AUTO-192` | 7 |
| `UT-22` | `Face Matching` | Face Safety and Alerts | Backend | `UT-AUTO-193`–`UT-AUTO-206` | 14 |
| `UT-23` | `Alert Delivery and AI` | Face Safety and Alerts | Backend | `UT-AUTO-207`–`UT-AUTO-211` | 5 |
| `UT-24` | `Environmental Safety` | Face Safety and Alerts | Backend | `UT-AUTO-212`–`UT-AUTO-225` | 14 |
| `UT-25` | `Notifications and Enrollment` | Face Safety and Alerts | Web | `UT-AUTO-226`–`UT-AUTO-234` | 9 |

---

## 3. Danh Sách 40 File Unit Test Trong 3 Repo

### 3.1 Backend (`BE-HSMIBot/src/test/java/`) — 28 Classes, 135 Tests

| Nhóm | Class kiểm thử | Số tests |
| --- | --- | --- |
| Authentication | `com.hsmibot.auth.AuthClientRoleRestrictionTest` | 8 |
| Authentication | `com.hsmibot.auth.service.EmailServiceTest` | 1 |
| Authentication | `com.hsmibot.auth.service.GoogleTokenVerifierTest` | 5 |
| Authentication | `com.hsmibot.common.security.CurrentAccountResolverTest` | 3 |
| House Access | `com.hsmibot.configsync.ConfigurationNotificationTest` | 1 |
| Mapping and Navigation | `com.hsmibot.alert.engine.ZoneResolverOverlapTest` | 1 |
| Mapping and Navigation | `com.hsmibot.mapping.MapParserTest` | 4 |
| Mapping and Navigation | `com.hsmibot.mission.route.MissionRoutePlannerTest` | 4 |
| Mapping and Navigation | `com.hsmibot.navigation.LocalizationServiceTest` | 12 |
| Workflows and Missions | `com.hsmibot.mission.MissionStateMachineTest` | 2 |
| Workflows and Missions | `com.hsmibot.mission.execution.ConditionEvaluationTest` | 4 |
| Workflows and Missions | `com.hsmibot.mission.execution.WaitHandlerTest` | 3 |
| Workflows and Missions | `com.hsmibot.workflow.StepActionValidatorTest` | 5 |
| Workflows and Missions | `com.hsmibot.workflow.StepTypeCatalogServiceTest` | 2 |
| Workflows and Missions | `com.hsmibot.workflow.WorkflowStateMachineTest` | 5 |
| Camera Voice and Control | `com.hsmibot.media.service.MediaOwnershipValidatorTest` | 4 |
| Camera Voice and Control | `com.hsmibot.robot.TeleopServiceTest` | 20 |
| Camera Voice and Control | `com.hsmibot.robot.service.MjpegReaderTest` | 6 |
| Camera Voice and Control | `com.hsmibot.voice.service.VoiceCommandMissionExecutionTest` | 3 |
| Camera Voice and Control | `com.hsmibot.voice.service.VoiceLocationNormalizerTest` | 2 |
| Face Safety and Alerts | `com.hsmibot.alert.AlertDistributionServiceTest` | 2 |
| Face Safety and Alerts | `com.hsmibot.alert.engine.FireSeverityMatrixTest` | 2 |
| Face Safety and Alerts | `com.hsmibot.alert.engine.PoseHistoryServiceTest` | 3 |
| Face Safety and Alerts | `com.hsmibot.face.live.LiveFaceMatcherTest` | 4 |
| Face Safety and Alerts | `com.hsmibot.face.recognition.FaceRecognizerTest` | 10 |
| Face Safety and Alerts | `com.hsmibot.fire.live.LiveFireCooldownKeyTest` | 2 |
| Face Safety and Alerts | `com.hsmibot.mission.execution.AnalyzeVisionHandlerTest` | 3 |
| Face Safety and Alerts | `com.hsmibot.safety.SafetyEvaluationServiceTest` | 14 |

### 3.2 Frontend Web (`FE-Web-HSMIBot/web/test/`) — 7 Files, 66 Behavioral Cases (70 Runner Tests)

| Nhóm | File kiểm thử | Behavioral cases | Ghi chú |
| --- | --- | --- | --- |
| Authentication | `test/authLogout.test.ts` | 6 | Runner chạy 8 tests (loại 2 static wiring checks) |
| Mapping and Navigation | `test/mappingStudio.test.ts` | 12 | 12/12 behavioral |
| Mapping and Navigation | `test/multiMap.test.ts` | 12 | 12/12 behavioral |
| Workflows and Missions | `test/missionRuntime.test.ts` | 17 | 17/17 behavioral |
| Camera Voice and Control | `test/cameraStream.test.ts` | 10 | 10/10 behavioral |
| Face Safety and Alerts | `test/alertNotifications.test.ts` | 4 | Runner chạy 6 tests (loại 2 static wiring checks) |
| Face Safety and Alerts | `test/faceEnrollment.test.ts` | 5 | 5/5 behavioral |

### 3.3 Frontend Mobile (`FE-Mobile-HSMIBot/test/`) — 5 Files, 33 Tests

| Nhóm | File kiểm thử | Số tests |
| --- | --- | --- |
| Authentication | `test/nativeAuthFetch.test.ts` | 7 |
| House Access | `test/houseAccess.test.ts` | 8 |
| House Access | `test/houseSelection.test.ts` | 3 |
| Workflows and Missions | `test/runtimeClient.test.ts` | 12 |
| Camera Voice and Control | `test/teleopSpeed.test.ts` | 3 |

---

## 4. Yêu Cầu Môi Trường & Cách Chạy Chi Tiết (Windows / IDE)

### 4.1 Yêu cầu môi trường
- **Backend:** Java 21 (`C:\Program Files\Java\jdk-21.0.10`) + Maven Wrapper (`.\mvnw.cmd`).
- **Web & Mobile:** Node.js 24 LTS (`node --import tsx --test` cho Web; `node --experimental-strip-types --test` cho Mobile).
- **Xuất báo cáo Office (tuỳ chọn, tại thư mục `SEP490`):** Python 3.12 với `Pillow` và `openpyxl`.

### 4.2 Chạy toàn bộ 135 Backend Unit Tests
```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.10'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location "D:\FPT_MAXLO\9-FA26\SEP490\BE-HSMIBot"
.\mvnw.cmd -B test "-Dtest=AuthClientRoleRestrictionTest,CurrentAccountResolverTest,EmailServiceTest,GoogleTokenVerifierTest,ConfigurationNotificationTest,LocalizationServiceTest,MapParserTest,MissionRoutePlannerTest,ZoneResolverOverlapTest,ConditionEvaluationTest,MissionStateMachineTest,StepActionValidatorTest,StepTypeCatalogServiceTest,WaitHandlerTest,WorkflowStateMachineTest,MediaOwnershipValidatorTest,MjpegReaderTest,TeleopServiceTest,VoiceCommandMissionExecutionTest,VoiceLocationNormalizerTest,AlertDistributionServiceTest,AnalyzeVisionHandlerTest,FaceRecognizerTest,FireSeverityMatrixTest,LiveFaceMatcherTest,LiveFireCooldownKeyTest,PoseHistoryServiceTest,SafetyEvaluationServiceTest"
```
- **Chạy riêng 1 class trong Backend** (ví dụ `LocalizationServiceTest`):
  ```powershell
  .\mvnw.cmd -B test -Dtest=LocalizationServiceTest
  ```
- **Chạy trên IntelliJ IDEA / VS Code:** Mở file bất kỳ trong danh sách Mục 3.1 rồi bấm biểu tượng mũi tên **Run** cạnh tên class hoặc từng `@Test`.

### 4.3 Chạy toàn bộ 70 Web Unit Tests (66 Behavioral Cases) và xuất JUnit XML
```powershell
Set-Location "D:\FPT_MAXLO\9-FA26\SEP490\FE-Web-HSMIBot\web"
node --import tsx --test test/authLogout.test.ts test/mappingStudio.test.ts test/multiMap.test.ts test/missionRuntime.test.ts test/cameraStream.test.ts test/alertNotifications.test.ts test/faceEnrollment.test.ts
```
- Để xuất file JUnit XML phục vụ nhập chứng cứ Report 5:
  ```powershell
  node --import tsx --test --test-reporter=junit --test-reporter-destination=web-unit.xml test/authLogout.test.ts test/mappingStudio.test.ts test/multiMap.test.ts test/missionRuntime.test.ts test/cameraStream.test.ts test/alertNotifications.test.ts test/faceEnrollment.test.ts
  ```
- Để chạy riêng 1 file: `node --import tsx --test test/multiMap.test.ts`.

### 4.4 Chạy toàn bộ 33 Mobile Unit Tests và xuất JUnit XML
```powershell
Set-Location "D:\FPT_MAXLO\9-FA26\SEP490\FE-Mobile-HSMIBot"
node --experimental-strip-types --test test/nativeAuthFetch.test.ts test/houseAccess.test.ts test/houseSelection.test.ts test/runtimeClient.test.ts test/teleopSpeed.test.ts
```
- Để xuất file JUnit XML phục vụ nhập chứng cứ Report 5:
  ```powershell
  node --experimental-strip-types --test --test-reporter=junit --test-reporter-destination=mobile-unit.xml test/nativeAuthFetch.test.ts test/houseAccess.test.ts test/houseSelection.test.ts test/runtimeClient.test.ts test/teleopSpeed.test.ts
  ```
- Để chạy riêng 1 file: `node --experimental-strip-types --test test/teleopSpeed.test.ts`.

---

## 5. Tra Cứu Ngược & Tái Xuất Bộ Báo Cáo Report 5 + Report 7

### 5.1 Tra cứu từ mã `UT-AUTO-xxx` trong Excel sang đúng hàm code
1. Mở file bảng kê `docs/reports/report-5-unit-test/automated-unit-results.csv` tại thư mục gốc `SEP490`.
2. Tìm dòng có `case_id` tương ứng (ví dụ `UT-AUTO-055` hoặc `UT-AUTO-228`).
3. Cột `source` chỉ chính xác file code, và cột `test` chỉ chính xác tên phương thức / test case trong file đó.

### 5.2 Tái tạo `automated-unit-results.csv`, biểu đồ `Figure 5.1` và xuất lại Report 5 + Report 7
Chạy từ thư mục gốc `D:\FPT_MAXLO\9-FA26\SEP490` (sau khi đã chạy xong BE, Web và Mobile với XML ở trên):

```powershell
Set-Location "D:\FPT_MAXLO\9-FA26\SEP490"

python -I docs/tools/capture_report5_units.py `
  --backend BE-HSMIBot/target/surefire-reports `
  --web FE-Web-HSMIBot/web/web-unit.xml `
  --mobile FE-Mobile-HSMIBot/mobile-unit.xml `
  --date 2026-12-15 `
  --chart docs/reports/report-5-test-documentation/assets/charts/hsmibot-automated-unit-results.png

python -I docs/tools/report5_unit_matrix_specs.py

python -I docs/tools/export_all.py `
  --only report5-documentation report5 report5-unit report7 `
  --unit-reference "docs/reports/generated/2026-12-12-report5-compact-tabs/Report5_Unit Test.xlsx" `
  --output "docs/reports/generated/2026-12-15-report5-unit-verified"

python -I -m unittest discover -s docs/tools/tests -p "test_*.py" -v
```
*(Lưu ý: Khi thêm test mới làm thay đổi số lượng case hoặc xuất hiện dòng mới chưa có cột `case_type`, cần điền `N`/`A`/`B` trong `automated-unit-results.csv` và cập nhật `FUNCTIONS` + `report5_unit_matrix_specs.py` trước khi chạy `export_all.py`.)*
