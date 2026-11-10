# Backend CI/CD lên VPS

Luồng: Preflight → Build → Backup PostgreSQL → Flyway validate/migrate → Docker cutover → HTTP/MQTT health → Success hoặc rollback an toàn → (chỉ khi Success) dọn Docker cũ.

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
| Cleanup | Chỉ sau `DEPLOY_SUCCESS`: xóa các generation cũ hơn bản previous (§8) | `BE_CLEANUP_WARNING`; deploy vẫn thành công, không rollback |

**Preflight** kiểm tra lần lượt:

- Media root `media_storage_host_root` (mặc định `/var/lib/hsmibot/media`) đã tồn tại, là thư mục tuyệt đối và không có symlink trong đường dẫn. Container mới được bind mount vào `/app/var/media` với `MEDIA_STORAGE_REQUIRE_MOUNT=true`; mount khác tại cùng đích bị từ chối. Operator phải kiểm tra UID/GID container có quyền ghi trước rollout.
- Chỉ chạy **một Backend cho mỗi Media root**. Preflight từ chối nếu container đang chạy khác mount chính root, thư mục con hoặc thư mục cha của root, kể cả khi container không có label Backend. Cutover dừng Backend cũ trước khi chạy Backend mới. Khóa `.backend.lock` vẫn là lớp bảo vệ lúc khởi động; không xóa hoặc thay file khóa khi Backend đang chạy.
- Kiểm tra riêng các process ngoài Docker, host khác và mọi đường dẫn/mount alias dẫn tới cùng filesystem: kiểm tra Docker trên host này không phát hiện được toàn bộ các trường hợp đó. Không scale replicas hoặc dùng nhiều host chung root cho đến khi có giao thức fencing và kiểm thử nhiều process phù hợp.
- Cổng `enabled` trong file config, hostname, quyền 0600 của `.env`.
- DB đúng project, cổng 5432, bắt buộc TLS.
- Journal, container hiện tại đang chạy và healthy (HTTP + MQTT), không có Backend thứ hai.
- Đã biết schema của image cũ: label `com.hsmibot.schema`, hoặc với container không do deploy tạo thì image phải đúng `bootstrap_old_image` và schema lấy từ `bootstrap_old_schema`.
- Flyway history không có bản ghi lỗi.
- Admission: không có Mission RUNNING/PAUSED…, command chưa xong, schedule đang bật, ảnh đang chờ phân tích, config-sync chưa duyệt.
- Migration policy.
- `flyway info` và `validate` ở chế độ read-only.
- Flyway được cấu hình `connectRetries=3`, `connectRetriesInterval=5`: retry mở kết nối DB khi lỗi tạm thời,
  không chạy lại toàn bộ lệnh `migrate` từ Python. `lockRetryCount=0`, SQL timeout, checksum và history guards giữ nguyên.
  Nếu vẫn lỗi, deployment giữ nguyên quy tắc `needs_review`; không tự reset journal hoặc tự rollback DB.
  Tham khảo [Flyway connection retries](https://documentation.red-gate.com/flyway/reference/configuration/environments-namespace/environment-connect-retries-setting).
- Với `08001 / Connect timed out`, kiểm tra DNS/TCP từ VPS và JVM/container dùng đúng endpoint đã cấu hình.
  TCP đang thông không chứng minh kết nối trước đó đã thành công. Đối soát `flyway_schema_history`, chạy
  `validate` read-only và kiểm tra Backend hiện tại trước khi người vận hành xử lý journal theo mục 3.
  Không đổi DB URL, dùng `repair`/`baseline`, sửa migration cũ hay retry `migrate` mù để bỏ qua lỗi kết nối.
- Chỉ skip một release đã thành công khi journal trỏ đúng container hiện tại, revision/schema labels và image ID
  đúng, đồng thời effective environment, Media bind, MQTT DNS pin và restart policy đều khớp desired state.
  Việc so sánh env diễn ra trong bộ nhớ; không ghi hoặc in giá trị hay fingerprint secret. Thiếu metadata hoặc
  cấu hình không phân tích an toàn được thì không được coi là `already_current`.

**Container mới khi cutover** giữ nguyên port, volume, các `ExtraHosts` khác và giới hạn tài nguyên. Pin DNS của MQTT luôn được đặt lại từ `deploy/mqtt-broker.conf` của release (xem §6), không phụ thuộc container cũ. Env chỉ lấy từ `.env`, các default lấy từ image mới, và `RestartPolicy=no` cho đến khi healthy.

**Health** gồm:

- `/actuator/health/readiness` = `UP`, có tính cả kết nối DB.
- Có các dòng log khởi động Spring/JPA/Hikari.
- `verify-backend-mqtt.sh` PASS: pin DNS trong `ExtraHosts`, phân giải tên bên trong container, TCP `ESTABLISHED`, subscription `GRANTED`.
- Ổn định 30 giây, không restart.

**Rollback** chỉ khởi động lại container cũ khi đủ cả bốn điều kiện:

- migration được đánh dấu tương thích;
- schema không đổi sau khi verify;
- container mới chưa nhận công việc nào;
- container cũ có pin DNS MQTT (§6). Thiếu pin thì nó không bao giờ qua được health MQTT, nên không được khởi động lại.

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
- **Container cũ tạo tay thiếu pin.** Chỉ chấp nhận khi container không có label `com.hsmibot.schema` và image đúng bằng `bootstrap_old_image` mà người vận hành đã xác minh. Khi đó:
  - Preflight vẫn kiểm tra HTTP và độ ổn định của container cũ, in `PREVIOUS_MQTT=UNVERIFIED reason=dns_pin_missing` và `BACKEND_MQTT=UNVERIFIED`.
  - Admission, backup, Flyway và migration policy vẫn áp dụng như bình thường.
  - Container mới luôn nhận pin và phải PASS MQTT đầy đủ.
  - **Rollback tự động bị tắt**: nếu container mới lỗi sau cutover, nó bị dừng, container cũ không được khởi động lại, kết quả `ROLLBACK=NO-GO` và journal `needs_review` (xem §7).

  Container do deploy tạo ra (có label schema) mà thiếu pin vẫn bị từ chối như cũ.
- **Đổi IP broker** = sửa file này qua PR. Container cũ không còn qua được health với pin mới, nên preflight sẽ dừng. Khi đó cần chuyển đổi thủ công có phê duyệt.

## 7. Vận hành

- **Retry** khi outcome cho phép: `gh workflow run deploy-vps.yml --ref main`.
- **Áp dụng thay đổi `.env` mà không đổi Git SHA:** sửa file private trên VPS theo quy trình vận hành rồi chạy
  lại workflow. Controller nhận ra effective environment khác và đi qua luồng deploy chính thức (build, backup,
  admission, migration verification, cutover và health), thay vì skip theo SHA.
- **Dọn dẹp thủ công** (cần phê duyệt production): những gì §8 không tự xóa, gồm `hsmibot-be.failed-*` (sau khi đã xem `failure-*.log`), container không có label deployment, image `hsmibot-be:<sha>` chưa từng deploy thành công, và thư mục `state_dir/releases/`. Luôn giữ bản `previous` mới nhất làm điểm rollback.
- **Không tạo lại `hsmibot-be` bằng tay.** Container tạo tay mất label và pin, nên lần deploy sau không còn điểm rollback tự động. Cần đổi env thì sửa `.env` rồi chạy lại workflow deploy.
- **`ROLLBACK=NO-GO` vì container cũ thiếu pin.** Không có Backend nào chạy. Sau khi xem `failure-*.log`, người vận hành tự quyết định. Ví dụ, chạy tạm container cũ chỉ phục vụ HTTP, biết rằng MQTT của nó không hoạt động:

  ```sh
  docker rename hsmibot-be hsmibot-be.failed-manual
  docker rename hsmibot-be.previous-<UTC> hsmibot-be
  docker update --restart=unless-stopped hsmibot-be && docker start hsmibot-be
  ```

  Sau đó sửa `active.json`, rồi deploy lại.
- **Khôi phục DB** từ `auto-*.dump`: chỉ làm thủ công, sau khi có phê duyệt (`pg_restore` vào DB/project đích đã kiểm tra).

## 8. Tự động dọn Docker sau `DEPLOY_SUCCESS`

**Khi nào chạy:**

- Chỉ chạy sau khi deploy thành công trọn vẹn: readiness, MQTT, 30 giây ổn định, journal đã ghi `success`.
- Chạy trong cùng tiến trình nên giữ nguyên `flock` của deploy. Không có cron, daemon hay workflow riêng.
- Không chạy khi `DEPLOY_PREFLIGHT_ONLY=1`, `already_current`, deploy lỗi ở bất kỳ bước nào (kể cả migration) hoặc khi rollback. Lúc đó log in `BE_CLEANUP=SKIPPED reason=...`.

**Retention:**

| Luôn giữ | Tự xóa |
|---|---|
| Container `hsmibot-be` đang chạy và image của nó (so theo image ID) | Container `hsmibot-be.previous-<UTC>` thuộc các generation cũ hơn bản previous |
| Container previous ngay trước đó (điểm rollback) và image của nó, kể cả khi image ID có nhiều tag | Image `hsmibot-be:<sha>` của chính các container vừa xóa, nếu không còn container nào dùng |
| Mọi image còn được container khác dùng (bất kể trạng thái) | |
| Container và image không liên quan, mọi volume, mọi file backup PostgreSQL | |

**Bằng chứng sở hữu.** Container chỉ bị xóa khi có **đủ** các điều kiện sau. Thiếu một điều kiện là giữ lại và in `BE_CLEANUP retained=<tên> reason=...`:

- Không phải container hiện tại hay previous (so theo container ID).
- Tên đúng `hsmibot-be.previous-<YYYYMMDDTHHMMSSZ>`, với thời điểm cũ hơn lần deploy này.
- Có đủ label do `clone_spec` ghi lúc cutover: `com.hsmibot.backend=true`, `com.hsmibot.readiness=v1`, `com.hsmibot.schema=<version>`, `org.opencontainers.image.revision=<sha 40 ký tự>`. Image và `docker run` thủ công đều không có các label này.
- `Config.Image` đúng bằng `hsmibot-be:<revision>`.
- Trạng thái `exited` với `RestartPolicy=no`, tức là đã bị deploy dừng.

Image chỉ bị xóa khi không phải image hiện tại hay previous, không còn container nào dùng, chỉ có đúng tag `hsmibot-be:<revision>` (hoặc không còn tag), và có label revision khớp. Nếu không, in `BE_CLEANUP retained_image=<tag> reason=...`.

Hệ quả: `hsmibot-be.failed-*`, container staging/debug, container cũ tạo trước cơ chế này (không có label) và image chưa từng deploy đều **không bao giờ** bị tự xóa.

**Bảo đảm an toàn:**

- Chỉ dùng `docker rm <id>` và `docker image rm <id>`, không `-f` và không `-v`. Docker tự từ chối xóa container đang chạy, image còn được container dùng, hoặc image có nhiều tag.
- Không dùng `prune`, không xóa volume.
- Object đã bị xóa từ trước thì bỏ qua. Chạy lại cleanup không có tác dụng phụ (idempotent).
- Mọi lỗi cleanup, kể cả không xác minh được container hiện tại hay previous, đều chỉ in `BE_CLEANUP_WARNING reason=...` rồi dừng. Deploy vẫn `DEPLOY_SUCCESS` (exit 0), journal vẫn `success`, không rollback. Lần deploy sau sẽ dọn tiếp.
- Log chỉ in tên container, tag image và lý do, không in env hay secret.
- Dung lượng: trước và sau cleanup in `BE_CLEANUP_STORAGE before_free_bytes=N` và `BE_CLEANUP_STORAGE after_free_bytes=N reclaimed_bytes=N`, đo bằng free space của filesystem chứa Docker root.
- Kết quả: `BE_CLEANUP=PASS removed_containers=N removed_images=N`.

**Kiểm tra điểm rollback đang được giữ** (chỉ đọc):

```sh
docker ps -a --filter name=hsmibot-be \
  --format 'table {{.Names}}\t{{.State}}\t{{.Image}}\t{{.Label "com.hsmibot.schema"}}'
docker image ls hsmibot-be
cat /var/lib/hsmibot-deploy/active.json   # previous_id = điểm rollback, candidate_id = bản đang chạy
```

**Tạm tắt cleanup** (ví dụ khi cần giữ lại các bản cũ để điều tra). Cần phê duyệt production:

- Đặt `"cleanup_enabled": false` trong `/etc/hsmibot/deploy.json`. Lần deploy sau in `BE_CLEANUP=SKIPPED reason=disabled` và không xóa gì.
- Bật lại: đặt `true` hoặc xóa key. Mọi giá trị khác `true` đều được coi là tắt.
