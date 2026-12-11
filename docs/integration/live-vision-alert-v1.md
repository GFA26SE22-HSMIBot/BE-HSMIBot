# Nhận diện trực tiếp và cảnh báo

## Luồng dữ liệu

- AI dùng một bộ đệm RGB cho ba worker. Person có thể mở thêm IR khi cấu hình yêu cầu. Trình duyệt chỉ dùng các kết quả cùng nguồn với luồng đang xem.
- AI gửi overlay theo batch riêng của mỗi worker qua `/ws/robots/{robotId}/vision`. Batch có `robotId`, `kind`, `source`, `frameId`, `capturedAt`, `detections`. Xác thực kết nối bằng vé 120 giây từ `POST /api/robots/{robotId}/vision-ticket`. Đưa danh sách `["hsmibot.vision.v1", ticket]` vào subprotocol. Máy chủ chọn `hsmibot.vision.v1`.
- Ba endpoint sự kiện tiếp tục nhận multipart. SQLite trên volume `live-event-state` giữ JPEG cùng request cho đến khi BE xác nhận. Chạy một replica AI cho mỗi volume. FIRE có lane gửi riêng. Ảnh chính của Face và Person không chờ encode video. Hàng đợi video chạy riêng và gửi sau khi endpoint JPEG đã xác nhận. Response lỗi tạm thời được gửi lại cùng `eventKey`. Lỗi 4xx không thể khôi phục được ghi trạng thái cho operator.
- Backend dùng Alert Engine, vị trí có thời hạn từ telemetry và phát `alert.created` sau commit. Dữ liệu sự kiện có nội dung đầy đủ cho Web và có thể chứa `mediaId` cùng `evidenceStatus=PENDING`. Web đọc chi tiết và tải file qua REST.
- `FIRE` từ AI có mức `CRITICAL`. Bộ lọc lịch sử cháy vẫn tìm được dữ liệu `FIRE_DETECTED` trước đây. Nhãn `SMOKE` từ camera dùng cho overlay. Cảm biến và các lệnh an toàn Robot tiếp tục theo luồng hiện hành.

## Kích hoạt theo giai đoạn

1. Cấp cùng một `VISION_WS_SIGNING_KEY` ngẫu nhiên với ít nhất 32 byte cho BE và AI. Giữ biến này trong cấu hình dịch vụ. Vite local có thể dùng `VISION_DEV_URL` để trỏ thẳng route overlay sang AI khi phát triển.
2. Tạo Docker bridge `hsmibot-vision` một lần trên host. Khi bridge đã có, script triển khai AI và Web sẽ tự nạp Compose override tương ứng. Nginx chỉ proxy route nâng cấp WebSocket tới `face-ai:8100` trên mạng nội bộ. Endpoint nghiệp vụ và STOMP tiếp tục qua BE.
3. Xác minh Camera và cảnh báo độc lập trên staging, sau đó đặt `VISION_LEGACY_TRACK_RELAY=false` ở AI để ngừng gửi /tracks cũ. Khi relay cũ tắt, AI không nhận `sensorHint` hồi đáp qua /tracks. BE vẫn dùng telemetry để bổ sung tín hiệu vào sự cố.
4. Xác minh lịch sử trước khi thay đổi schema. Code mới gửi payload gọn hơn. Bảng và cột hiện có tiếp tục phục vụ dữ liệu cũ trong giai đoạn chuyển đổi.

## Đo trên staging

Dùng cùng robot, cấu hình model và cùng cảnh quay khi đo trước/sau. Lấy mốc xuất hiện từ video thử nghiệm có đồng hồ. So `eventKey` trong log `live_dispatch` với event của BE, rồi đối chiếu `alertId` trong STOMP và thời điểm Web hiện thông báo. Theo dõi riêng thời điểm media thành `AVAILABLE` qua API bằng chứng. Đếm các lệnh SQL của từng endpoint trên PostgreSQL thử nghiệm, gồm cả request thành công khi có nhiều người nhận.

Đo P50 và P95 cho từng chức năng khi cả ba worker hoạt động. Kiểm tra lại với API Face bị trì hoãn, mạng gián đoạn, người đứng quay lưng, IR, khói đơn lẻ, lửa kèm cảm biến và lúc trang Camera đã đóng. Mục tiêu thiết kế là Fire ≤ 2 giây, Face ≤ 4 giây, Person ≤ 5 giây. Các mục tiêu này cần được xác nhận trên Pi/VPS thực tế.
