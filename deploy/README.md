# Backend CI/CD lên VPS

Luồng: Preflight → Build → Backup PostgreSQL → Flyway validate/migrate → Docker cutover → HTTP/MQTT health → Success hoặc rollback an toàn.

## 1. GitHub Actions

- `ci.yml`: chạy trên mọi PR vào `main`; deploy cũng gọi lại workflow này trên đúng merge commit.
  - Job `deploy-scripts`: `bash -n`, `shellcheck`, `deploy/tests/deploy-scripts-test.sh`, `deploy/tests/test_deployment.py`.
  - Job `backend`: `./mvnw -B test`.
  - Test không bao giờ đọc `.env`, xem `NoDotenvConfigDataLocationResolver` và `classpathDependencyExcludes` trong `pom.xml`.
- `deploy-vps.yml`: chạy khi PR được merge vào `main` hoặc khi chạy tay (`workflow_dispatch`). Không bao giờ có hai lần deploy song song (`concurrency: deploy-be-production`).
  1. Job `checks` chạy lại toàn bộ CI.
  2. Nếu repository variable `BE_VPS_DEPLOY_ENABLED` khác `true` (mặc định): job `rollout-gate` in `DEPLOY_NOT_RUN`, production không bị động tới.
  3. Nếu bằng `true`: SSH vào VPS. Chỉ chấp nhận commit thuộc `origin/main`, lấy `deploy/` của đúng commit đó bằng `git archive` rồi chạy `deploy-vps.sh` → `deploy_backend.py`.

## 2. Các bước của `deploy_backend.py`

| Bước | Hành vi | Khi lỗi |
|---|---|---|
| Preflight (chỉ đọc) | Kiểm tra tuần tự các mục sau (chi tiết ngay dưới bảng) | Không thay đổi gì, journal giữ nguyên |
| Build | `docker build` image `hsmibot-be:<sha>`; Backend cũ vẫn chạy | `failed_before_migration` |
| Backup | `pg_dump -Fc --schema=public` vào `backup_dir/auto-<UTC>-<sha>.dump` (quyền 0600), sau đó `pg_restore --list` | Không migrate. `failed_before_migration` |
| Admission | Kiểm tra lại công việc phát sinh trong lúc build (Mission, command…) | `failed_before_migration`, có thể retry |
| Migrate | `flyway migrate -Dflyway.target=<version mới nhất của release>`; kiểm tra history; `validate` | `needs_review`, không cutover, **không bao giờ tự rollback DB** |
| Cutover | Admission → stop container cũ (`--restart=no`) → đổi tên thành `hsmibot-be.previous-<UTC>` → tạo `hsmibot-be` mới | Lỗi trước khi stop: `old_retained`, Backend cũ vẫn chạy. Lỗi sau khi stop: rollback (dòng dưới) |
| Health | Readiness, log khởi động, MQTT, ổn định 30 giây (chi tiết ngay dưới bảng) → `--restart=unless-stopped` → `DEPLOY_SUCCESS` | Rollback (dòng dưới) |
| Rollback | Dừng container mới, lưu log đã che secret vào `state_dir/failure-*.log`, rồi khởi động lại container cũ | Trường hợp không đủ điều kiện: `ROLLBACK=NO-GO`, không container nào chạy |

**Preflight** kiểm tra lần lượt:

- Cổng `enabled` trong file config, hostname, quyền 0600 của `.env`.
- DB đúng project, cổng 5432, bắt buộc TLS.
- Journal, container hiện tại đang chạy và healthy (HTTP + MQTT), không có Backend thứ hai.
- Đã biết schema của image cũ.
- Flyway history không có bản ghi lỗi.
- Admission: không có Mission RUNNING/PAUSED…, command chưa xong, schedule đang bật, ảnh đang chờ phân tích, config-sync chưa duyệt.
- Migration policy.
- `flyway info` và `validate` ở chế độ read-only.

**Container mới khi cutover** giữ nguyên port, volume, các `ExtraHosts` khác và giới hạn tài nguyên. Pin DNS của MQTT luôn được đặt lại từ `deploy/mqtt-broker.conf` của release (xem §6), không phụ thuộc container cũ. Env chỉ lấy từ `.env`, các default lấy từ image mới, và `RestartPolicy=no` cho đến khi healthy.

**Health** gồm:

- `/actuator/health/readiness` = `UP`, có tính cả kết nối DB.
- Có các dòng log khởi động Spring/JPA/Hikari.
- `verify-backend-mqtt.sh` PASS: pin DNS trong `ExtraHosts`, phân giải tên bên trong container, TCP `ESTABLISHED`, subscription `GRANTED`.
- Ổn định 30 giây, không restart.

**Rollback** chỉ khởi động lại container cũ khi đủ cả ba điều kiện: migration được đánh dấu tương thích, schema không đổi sau khi verify, và container mới chưa nhận công việc nào.

Bảo đảm chung:

- Không bao giờ có hai Backend MQTT consumer cùng chạy.
- Không tự restart vô hạn.
- Robot không cần online.

## 3. Journal `state_dir/active.json`

- `success`, `rolled_back`, `failed_before_migration`, `old_retained`: lần deploy sau được phép chạy. `old_retained` nghĩa là migration đã xong nhưng Backend cũ vẫn phục vụ.
- `in_progress`, `needs_review`: mọi lần deploy sau bị chặn. Người vận hành phải kiểm tra trước, rồi mới sửa hoặc xóa file:
  - `flyway_schema_history`;
  - `docker ps -a --filter name=hsmibot-be`;
  - các file `failure-*.log`.

## 4. Migration policy (`deploy/migration-policy.json`)

Mỗi migration mới phải có một entry, nếu không deploy sẽ bị từ chối. CI kiểm tra điều này ngay ở PR.

```json
"V54__example.sql": {
  "sha256": "<shasum -a 256 src/main/resources/db/migration/V54__example.sql>",
  "backward_compatible": true,
  "compatible_from": ["53"],
  "reason": "Vì sao image đang chạy (schema 53) vẫn hoạt động đúng trên schema mới"
}
```

- `backward_compatible: false`: deploy dừng Backend cũ trước khi migrate (maintenance), không có rollback tự động, và cần `approved_incompatible_sha` bằng đúng SHA đó trong config VPS.
- Đã sửa một migration sau khi review: checksum lệch nên deploy bị chặn.

## 5. Cài đặt VPS một lần

Bước này cần phê duyệt production riêng.

1. **Công cụ trên VPS:**
   - `python3` có `tarfile.data_filter`: Python 3.12+, hoặc 3.10.12+ như trên Ubuntu 22.04;
   - `docker`, `git`, `curl`;
   - user deploy thuộc nhóm `docker`.
2. **Thư mục và quyền.** Thay `<deploy-user>` bằng user deploy:

   ```sh
   sudo install -d -m 700 -o <deploy-user> /var/lib/hsmibot-deploy /var/backups/hsmibot /etc/hsmibot
   chmod 600 /opt/hsmibot/.env
   ```

3. **File config.** Copy `deploy/production.example.json` thành `/etc/hsmibot/deploy.json` (quyền 0600), rồi điền:
   - `expected_hostname`: kết quả lệnh `hostname`.
   - `bootstrap_old_image`: kết quả `docker inspect -f '{{.Config.Image}}' hsmibot-be`.
   - `bootstrap_old_schema`: version mới nhất trong `flyway_schema_history`. Hiện tại là `53`.
   - `db.url` và `db.user`, chọn một trong hai:
     - Supabase **Session pooler** cổng 5432 (`aws-0-<region>.pooler.supabase.com`, user `postgres.<project-ref>`);
     - direct `db.<project-ref>.supabase.co` nếu VPS có IPv6.

     Transaction pooler (6543) luôn bị từ chối.
   - `db.password_env`: tên biến trong `.env` chứa mật khẩu DB đó. Giá trị không bao giờ bị in ra.
   - `enabled: true` là cổng thứ hai, độc lập với biến `BE_VPS_DEPLOY_ENABLED` trên GitHub.
4. **Chạy thử preflight (chỉ đọc, không build/backup/migrate/restart):**

   ```sh
   cd /opt/hsmibot && git fetch --no-tags origin main && sha="$(git rev-parse origin/main)"
   d="$(mktemp -d)" && git archive "$sha" deploy | tar -x -C "$d"
   DEPLOY_PREFLIGHT_ONLY=1 DEPLOY_GIT_SHA="$sha" bash "$d/deploy/deploy-vps.sh"
   ```

   Kết quả mong đợi: `DEPLOY_PREFLIGHT_ONLY=PASS`.
5. **Bật deploy tự động.** Khi đã sẵn sàng, đặt GitHub repository variable `BE_VPS_DEPLOY_ENABLED=true`. Lần deploy đầu nên chạy tay: `gh workflow run deploy-vps.yml --ref main`.

## 6. Pin DNS của MQTT broker

- Nguồn duy nhất là `deploy/mqtt-broker.conf` trong Git: `hsmibot-vps.tailefcec3.ts.net` → `100.118.254.28`, cổng 8883.
- File này được `deploy_backend.py` và `verify-backend-mqtt.sh` cùng đọc (đọc dạng dữ liệu, không `source`).
- Preflight bắt buộc `MQTT_URI` trong `.env` phải là `ssl://hsmibot-vps.tailefcec3.ts.net:8883` (TLS).
- Mỗi lần deploy, container mới nhận đúng pin này. Pin cũ hoặc pin sai của container trước bị thay; container cũ (điểm rollback) không bị sửa.
- **Đổi IP broker** = sửa file này qua PR. Container cũ không còn qua được health với pin mới, nên preflight sẽ dừng. Khi đó cần chuyển đổi thủ công có phê duyệt.

## 7. Vận hành

- **Retry** khi outcome cho phép: `gh workflow run deploy-vps.yml --ref main`.
- **Dọn dẹp:** các container `hsmibot-be.previous-*` / `.failed-*`, image `hsmibot-be:<sha>` và thư mục `state_dir/releases/` tích tụ dần. Xóa thủ công những bản cũ, nhưng giữ bản `previous` mới nhất làm điểm rollback.
- **Khôi phục DB** từ `auto-*.dump`: chỉ làm thủ công, sau khi có phê duyệt (`pg_restore` vào DB/project đích đã kiểm tra).
