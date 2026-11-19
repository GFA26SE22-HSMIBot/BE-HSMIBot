# Face VPS v2 — trạng thái triển khai mã nguồn

Cập nhật 19/11/2026. Chưa deploy VPS/Pi và chưa nghiệm thu camera thật.

## Đã triển khai

- Member enrollment bắt buộc đúng 5 ảnh. SCRFD/quality/pose/brightness và
  ArcFace 512 chạy tại AI Service. Chỉ bộ đủ 5 vector hợp lệ mới thay Gallery.
- Khi AI lỗi, 5 ảnh Member được lưu private trong enrollment attempt `PENDING`;
  bộ hiện tại giữ nguyên. Worker retry tự động và áp dụng nguyên tử khi AI hoạt
  động lại. Trạng thái PENDING/REJECTED được trả về FE.
- Visitor dùng đúng 5 ảnh, lưu đủ ảnh gốc chuẩn hóa, 5 embedding theo model,
  có `validUntil`, revoke, PENDING/retry và chỉ ACTIVE mới vào Gallery.
- Gallery response có robot/house scope, version, model fingerprint và
  `validUntil`. AI xóa cache khi auth/network/fingerprint/vector sai, kiểm tra
  scope và loại Visitor hết hạn ngay cả trước lần refresh kế tiếp.
- AI live worker xử lý nhiều mặt, tracking IoU với Track ID chỉ có ý nghĩa trong
  session camera, vote danh tính qua nhiều frame và phân loại KNOWN/VISITOR/
  UNKNOWN/UNVERIFIED độc lập từng track.
- Endpoint `/tracks` chỉ relay metadata normalized bbox qua STOMP trên RAM;
  không ghi DB, ảnh hoặc Alert. FE dùng Canvas vẽ nhiều box và tự xóa track cũ.
- UNKNOWN phải ổn định nhiều frame/thời gian mới tạo evidence. Gửi event bất
  đồng bộ; ảnh chất lượng tốt nhất của track được giữ làm evidence.
- BE quản lý Episode theo robot + track, heartbeat lastSeen tách khỏi chu kỳ
  evidence, đóng sau thời gian vắng mặt, một Alert/Episode. Subject token một
  chiều hỗ trợ cooldown cùng người mà không chặn người lạ thứ hai.
- API lịch sử/evidence tuân theo House HISTORY policy.

## Kiểm thử mã nguồn

- AI: 42 test pass (enrollment, brightness, gallery invalidation/expiry,
  multi-face tracker); còn một warning deprecation từ Starlette TestClient.
- BE: toàn bộ 1.089 test chạy, 637 pass và 452 skip theo cấu hình; 0 failure,
  0 error. OpenAPI và migration discovery V68–V70 đều pass.
- FE Web: 27 test files pass và Vite production build pass ở checkpoint cuối.

## Chưa phải nghiệm thu production

- Chưa chạy Flyway V68–V70 trên PostgreSQL staging/production.
- Chưa benchmark ngưỡng similarity/quality/pose bằng Aurora930 thực tế.
- Chưa deploy hoặc thay đổi dịch vụ đang chạy trên VPS/Pi.
- Tracking hiện là IoU tracker trong một camera session, chưa phải ByteTrack/
  DeepSORT; subject token chỉ dùng cooldown, không được xem là định danh.
- Chưa có durable HTTP outbox phía AI nếu VPS bị tắt giữa lúc POST evidence;
  request live là bất đồng bộ trong process và sẽ retry ở evidence cadence.

Thiết kế và contract: `face-vps-v2-design.md`.
