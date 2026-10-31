# Camera trực tiếp: Robot → Backend VPS → Web

Cập nhật 2026-10-31. Tài liệu triển khai; chưa thực hiện trên Raspberry Pi/VPS thật.

```
Aurora930 → /aurora/rgb/image_raw → robot_agent_effects (MjpegStreamServer, Tailscale IP:8081/stream)
  → Tailscale → Spring Boot VPS GET /api/robots/{robotId}/camera/stream (Bearer JWT + House LIVE_VIEW)
  → HTTPS reverse proxy → trình duyệt (fetch + đọc multipart, hiển thị vào <img>)
```

- Trình duyệt không cần Tailscale và không biết địa chỉ robot. Backend chỉ mở URL lấy từ cấu hình server;
  request không chọn được upstream (chống SSRF). Không lưu video, không đi qua MQTT, không đổi contract MQTT/CAPTURE_MEDIA.
- Mọi người xem dùng chung **một** kết nối tới robot; kết nối mở khi có người xem đầu tiên và đóng khi người cuối rời đi.
  Mỗi người xem chỉ giữ khung mới nhất (trình duyệt chậm bị bỏ khung, không tăng buffer). Khung > 2 MiB bị từ chối.
- Phân quyền: OWNER luôn được xem; MEMBER cần `memberLiveViewEnabled` của House; ADMIN bị chặn.
  Phiên tối đa 10 phút rồi đóng; Web tự mở lại với JWT mới, nên quyền bị thu hồi có hiệu lực trong ≤ 10 phút.
- Lỗi trước khi stream: JSON `ROBOT_NOT_FOUND`/`CAMERA_NOT_CONFIGURED` (404), `HOUSE_*` (403),
  `CAMERA_UNAVAILABLE` (503, robot không gửi khung trong ~8 s), `CAMERA_BUSY` (503, quá số người xem).

## 1. Raspberry Pi — FULL bringup và camera

1. Camera Aurora930 chạy như hiện tại (`hsmibot_stationary.launch.py`, RGB 15 fps, topic `/aurora/rgb/image_raw`).
2. Trong môi trường của `robot_agent_effects` (mẫu: HSMIBot `ops/mqtt/media-upload.env.example`; container dùng
   host network nên bind được IP Tailscale của Pi), bổ sung:
   ```
   HSMIBOT_STREAM_HOST=<Tailscale IPv4 của Pi, 100.64.0.0/10>
   HSMIBOT_STREAM_PORT=8081          # tùy chọn, 1024..65535
   ```
   Không đặt `HSMIBOT_STREAM_HOST` thì live stream tắt; các effect khác không bị ảnh hưởng.
   Listener chỉ bind địa chỉ Tailscale, không bind 0.0.0.0. Không có xác thực ở robot: giới hạn bằng Tailscale ACL
   (chỉ VPS được tới `tcp:8081` của Pi).
3. Khởi động `ros2 run robot_agent robot_agent_effects` như quy trình FULL hiện có. Log cần có
   `Live camera MJPEG listener on http://100.x.y.z:8081/stream`. Chỉ một node `robot_agent_effects` được chạy
   (Gateway đã kiểm tra), nên không có hai listener/subscription camera.

## 2. VPS — kết nối camera qua Tailscale

Từ VPS (không phải từ máy cá nhân):
```
curl -s http://<pi-tailscale-ip>:8081/health          # ok
curl -s --max-time 3 http://<pi-tailscale-ip>:8081/stream | head -c 200 | strings | head
# --frame / Content-Type: image/jpeg / Content-Length: ...
```
`/health` chỉ chứng minh listener đang chạy, không chứng minh camera có khung.

## 3. Backend

Biến môi trường mới (không phải secret):
```
ROBOT_CAMERA_STREAM_URL=http://<pi-tailscale-ip>:8081/stream   # trống = tắt live view
ROBOT_CAMERA_ROBOT_DATABASE_ID=<robotId>                        # mặc định = MQTT_ROBOT_DATABASE_ID
ROBOT_CAMERA_MAX_VIEWERS=4                                      # tùy chọn
ROBOT_CAMERA_MAX_SESSION=10m                                    # tùy chọn
```
URL sai định dạng (không phải http/https, có user:password) làm Backend dừng khi khởi động.

Reverse proxy HTTPS trước Spring Boot phải không buffer và không cắt kết nối dài. Ví dụ nginx:
```
location /api/robots/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_buffering off;          # Backend cũng gửi X-Accel-Buffering: no
    proxy_read_timeout 60s;       # > khoảng cách giữa hai khung; Backend tự đóng sau max-session
}
```
Caddy `reverse_proxy` mặc định đã stream; nếu có `flush_interval` thì đặt `-1`.
Không bật gzip cho `multipart/x-mixed-replace`.

## 4. Frontend

Không cần cấu hình mới. Tab **Camera** (`LiveTeleopVoicePage`) lấy robot của House đang chọn, gọi
`GET /api/robots/{robotId}/camera/stream` qua `authApi.authFetch` (Bearer header, tự refresh JWT) và vẽ
từng JPEG vào `<img>`. Trạng thái: đang kết nối, LIVE + fps thực, kết nối lại, lỗi + nút Thử lại.
Tự thử lại tối đa 5 lần (1/2/4/8 s) với lỗi 5xx/mạng; không thử lại với 401/403/404/CAMERA_BUSY.
Tạm dừng khi tab ẩn; rời trang thì hủy fetch và đóng kết nối.

## 5. Kiểm tra stream thực tế

1. Pi: log listener (mục 1). VPS: `curl` (mục 2).
2. Backend: lấy access token qua đăng nhập bình thường rồi
   `curl -sN -H "Authorization: Bearer $TOKEN" https://<api>/api/robots/<id>/camera/stream | head -c 300 | strings`
   → `--hsmibotframe`, `Content-Type: image/jpeg`. Không token → 401.
3. Web: đăng nhập OWNER, chọn House, mở tab Camera → thấy LIVE và fps ~15 (theo camera).
4. Đăng nhập MEMBER khi House tắt live view → thông báo không có quyền.
5. Dừng camera hoặc `robot_agent_effects` → Web hiện “Mất tín hiệu…”, sau 5 lần thất bại hiện lỗi + Thử lại.
6. Đóng tab → trên Pi kết nối tới `:8081` biến mất (`ss -tn sport = :8081`).

Đã kiểm thử offline (không robot): MJPEG parser, relay với mock camera loopback, phân quyền, ngắt kết nối,
giới hạn khung/người xem/phiên, parser Web với định dạng Backend và với `mjpeg_stream.py` thật (camera giả).
Chưa xác minh: Aurora930 thật, Tailscale Pi↔VPS, reverse proxy HTTPS, hiển thị trong trình duyệt thật, tải CPU trên Pi.
