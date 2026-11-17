# Backend CI/CD lên VPS

Luồng: Preflight → Build → Backup PostgreSQL → Flyway validate/migrate → Docker cutover → HTTP/MQTT health → Success hoặc rollback an toàn → (chỉ khi Success) dọn Docker cũ.

## 1. GitHub Actions

- `ci.yml`: chạy trên mọi PR vào `main`; deploy gọi lại workflow này **chỉ khi** không chứng minh được CI đã chạy trên đúng cây nguồn sắp deploy.
  - Job `deploy-scripts`: `bash -n`, `shellcheck`, `deploy/tests/deploy-scripts-test.sh`, `deploy/tests/test_*.py`.
  - Job `backend`: `./mvnw -B -ntp test` (toàn bộ suite trên H2/in-memory).
  - Job `backend-postgres`: **Tier 1** — toàn bộ **9 class** integration test của Flyway migration (**34 test**) chạy trên một PostgreSQL ephemeral (service container `postgres:16-alpine`, cổng `127.0.0.1:55440`, `POSTGRES_HOST_AUTH_METHOD=trust`). Lần đầu chạy (run 44017552826 và 44018510467) phát hiện 5 class fail; **cả 5 đều là test bị ghim vào một ảnh chụp cũ của migration chain, không phải lỗi migration**, và đã được sửa tận gốc chứ không loại khỏi tier — không assertion nào bị xoá hay làm yếu. Chi tiết từng nguyên nhân nằm ngay trong `ci.yml`. Các test này ghim sẵn điều kiện riêng và job phải thoả chúng, **không** sửa test cho khớp job: mọi class assert `rolsuper = false` (không bao giờ migrate bằng superuser), 4 class ghim tên database throwaway riêng, `IsolatedPostgresSchemaValidationTest` connect bằng role `lab` với `ddl-auto=validate` và Flyway tắt nên cần một bước `flyway:migrate` dựng sẵn `flyway_full_test`, còn `PostgresMissionMigrationTest` hard-code role `hau` và hai class hard-code password rỗng — nên dùng `trust`, an toàn **chỉ ở đây** vì container chỉ loopback trong một job ephemeral, không chứa gì ngoài schema throwaway, và job không mang credential production nào.
    - **5 class để ngoài tier required**, mỗi cái là quyết định về source chứ không phải CI: `PostgresMqttMigrationTest` (4 test — `Integer.parseInt` trên version của tên file migration, nên `V17.1__repair_media_alert_link.sql` gây `NumberFormatException: "17.1"`), `PostgresZoneEndpointMigrationIntegrationTest` (1 — assert schema head là `"55"` nhưng repo ở V66), `LegacySchemaMigrationTest` (5, 3 pass — 2 fail vì còn một dòng `account` dư sau chuyển đổi legacy; có thể là bug migration, không chắc là bug test), `PostgresEnvironmentMigrationTest` (2, 1 pass), `PostgresMissionMigrationTest` (1). **Không class nào trong số này từng chạy ở đâu**, nên không có regression. H2 **không thể** xác thực các migration này, mà `deploy_backend.py` lại chạy `flyway migrate` thật lên production, nên đây là tier bảo vệ đúng bước rủi ro nhất của một deployment.
    - `deploy/check-ci-database-env.py` chạy **trước** test và từ chối job nếu bất kỳ `*_TEST_URL` không trỏ tới host loopback / đúng cổng / đúng database, hoặc nếu môi trường có bất kỳ biến database production nào. Cần cả hai: 16 class `PG_AUTH_*` fallback sang biến production khi biến riêng của chúng không được set, và JUnit gate của chúng chỉ là `matches = ".+"` — URL không rỗng **không** chứng minh được nó trỏ đi đâu. Có unit test riêng trong `deploy/tests/test_ci_database_env.py`.
    - Mật khẩu của service container là literal trong workflow, **không** đưa vào GitHub Secrets: nó không phải secret, và đưa vào secrets sẽ làm mờ ranh giới với credential production mà job này không bao giờ được thấy.
    - Bước cuối đối chiếu surefire report với một **manifest cấp class**: đúng 9 class, đúng số test mỗi class, tổng 34, và `skipped = failures = errors = 0`. Đếm tổng thôi là chưa đủ — một class biến mất vì bị đổi tên vẫn có thể cho tổng "hợp lý". Manifest bắt cả ba trường hợp: class không chạy, class chạy nhưng sai số test, và class chạy mà không có trong manifest. Không có bước này, một biến gate không được set sẽ khiến JUnit skip toàn bộ trong im lặng và job vẫn **xanh** — đã kiểm chứng: chạy đúng lệnh Tier 1 mà không có DB cho `Tests run: 34, Skipped: 34, BUILD SUCCESS`. Thêm test vào một class trong manifest sẽ **cố ý** làm fail bước này cho tới khi con số được cập nhật.
    - **Chưa chạy ở đâu cả:** Tier 2 (3 class concurrency), Tier 3 (16 class `PG_AUTH_TEST_URL` + `IndependentCapturePostgresIntegrationTest`), các test ext4/ENOSPC, `P03_LONG_LOCK_TIMEOUT` và `ROBOT_AGENT_SOURCE`. Artifact `tested-tree` **không** chứng nhận gì về chúng.
  - Job `tested-tree`: `needs: [deploy-scripts, backend, backend-postgres]`. Chỉ job này upload artifact `tested-tree-<tree sha>` ghi lại cây nguồn (`git rev-parse HEAD^{tree}`) mà test đã pass; artifact giữ 5 ngày. Vì nó phụ thuộc **mọi** job required, một cây không bao giờ được chứng nhận "đã test" khi một tier required thất bại hoặc bị skip. Nếu thêm tier required mới thì **phải** thêm vào `needs` ở đây, nếu không cổng deploy sẽ coi cây là đã test dù tier đó chưa chạy — có assertion cưỡng chế trong `deploy-scripts-test.sh`.
  - Test không bao giờ đọc `.env`, xem `NoDotenvConfigDataLocationResolver` và `classpathDependencyExcludes` trong `pom.xml`.
- `deploy-vps.yml`: chạy khi PR được merge vào `main` hoặc khi chạy tay (`workflow_dispatch`). Không bao giờ có hai lần deploy song song (`concurrency: deploy-be-production`).
  1. Job `gate`: tìm một CI run **thành công** trên head commit của PR đã có artifact `tested-tree-<tree của merge commit>`. Trùng tree nghĩa là cây nguồn sắp deploy giống từng byte cây đã test, nên kết quả test là như nhau và không cần chạy lại.
     - In `CI_PROOF=PASS` → bỏ job `checks`.
     - In `CI_PROOF=ABSENT` → chạy lại toàn bộ CI. Gate **fail closed**: chạy tay, base đã dịch chuyển, không có run thành công, artifact hết hạn, hoặc GitHub API lỗi đều dẫn tới chạy lại.
     - Repository này là private trên Free plan nên không bật được branch protection; `gate` + `checks` là bảo đảm duy nhất rằng bản deploy đã qua test. Không được xoá hai job này.
     - Logic của gate được test offline trong `deploy/tests/test_deploy_gate.py` (trích đúng đoạn shell từ YAML, nên YAML và test không thể lệch nhau).
  2. Nếu repository variable `BE_VPS_DEPLOY_ENABLED` khác `true` (mặc định): job `rollout-gate` in `DEPLOY_NOT_RUN`, production không bị động tới.
  3. Nếu bằng `true`: SSH vào VPS. Chỉ chấp nhận commit thuộc `origin/main`, lấy `deploy/` của đúng commit đó bằng `git archive` rồi chạy `deploy-vps.sh` → `deploy_backend.py`.
  - `rollout-gate` và `deploy` chỉ chạy khi `gate` thành công **và** `checks` ở trạng thái `success` hoặc `skipped`. `checks` thất bại luôn chặn deploy.
- Docker image vẫn được build trên VPS (không có container registry). `Dockerfile` tách việc tải dependency (`dependency:go-offline`) thành layer riêng trước `COPY src`, nên release chỉ đổi source sẽ dùng lại layer dependency đã cache thay vì tải lại toàn bộ Maven repository.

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

## 9. Build cache và báo cáo dung lượng

Sau `BE_CLEANUP`, deploy chạy thêm ba bước **advisory**: giới hạn build cache, liệt kê bản được giữ, báo cáo dung lượng. Chúng độc lập nhau và độc lập với cleanup — một bước lỗi chỉ in `*_WARNING` rồi tiếp tục bước sau. Deploy vẫn `DEPLOY_SUCCESS` (exit 0), không rollback, không xóa thêm gì.

**Build cache (`BE_BUILD_CACHE`).**

- Hai lệnh, mỗi lệnh mang **đúng một** giới hạn, chạy theo thứ tự này:
  ```
  docker buildx prune --force --filter until=<giờ>h
  docker buildx prune --force --max-used-space=<bytes>
  ```
  Cả hai **chỉ** tác động tới BuildKit cache store; không thể chạm tới image, container, volume hay file backup, bất kể tham số. `--force` chỉ để trả lời prompt xác nhận, không phải để ép xóa. Không bao giờ dùng `--all`.
- **Vì sao phải tách thành hai lệnh.** Gộp chúng vào một lệnh làm **vô hiệu hóa trần**. Chuỗi nguyên nhân, đã đọc source:
  - buildx `commands/prune.go` (v0.30.1) **tách** `until=` ra khỏi filter set và chuyển thành `KeepDuration`, truyền song song với `--max-used-space` qua `client.WithKeepOpt(...)`.
  - BuildKit `cache/manager.go` (v0.26.2): trong `pruneOnce`, một record **chỉ** được đưa vào danh sách ứng viên xóa nếu `lastUsedAt` **cũ hơn** cut-off của `KeepDuration`. `totalSize` thì tính trên **toàn bộ** store. `prune` dừng ngay khi một lượt không giải phóng được gì, **dù totalSize vẫn trên trần**.
  - Cache của ta được tái dùng ở *mọi* lần deploy, nên `lastUsedAt` luôn mới hơn 168h ⇒ không record nào là ứng viên ⇒ trần không bao giờ được thi hành và cache phình vô hạn.

  Khi truyền trần **một mình** (`KeepDuration == 0`), BuildKit vào chế độ thu hồi dung lượng: `sortDeleteRecords` xếp theo `lastUsedAt` tăng dần cộng `usageCount` tăng dần và xóa **một record mỗi lượt** cho tới khi store dưới trần — tức LRU thật. Layer dependency Maven được mọi build tái dùng nên vừa mới nhất vừa dùng nhiều nhất, do đó bị xóa **sau cùng**: trần có hiệu lực mà không phá cache hữu ích nhất.
- Lượt tuổi chạy trước vì nó rẻ: dọn phần thực sự cũ trước có thể đã đưa store xuống dưới trần, để lượt LRU ít việc hơn.
- **Mỗi lượt báo cáo và thất bại độc lập.** Mỗi lượt in một dòng riêng kèm exit status và số byte thu hồi:
  ```
  BE_BUILD_CACHE_PASS pass=age     status=PASS exit=0       reclaimed=1.5GB reclaimed_bytes=1500000000
  BE_BUILD_CACHE_PASS pass=ceiling status=PASS exit=0       reclaimed=0B    reclaimed_bytes=0
  BE_BUILD_CACHE_WARNING pass=age  status=FAIL exit=nonzero reclaimed_bytes=0 reason=...
  BE_BUILD_CACHE=PASS|PARTIAL|FAIL max_age_hours=168 max_used_bytes=8589934592 age=PASS ceiling=PASS
  ```
  Một lượt lỗi **không** ngăn lượt còn lại chạy và không che kết quả của nó: `PARTIAL` nghĩa là một lượt PASS một lượt FAIL. `reclaimed_bytes` suy ra từ dòng `Total:` của buildx — Docker làm tròn một chữ số thập phân trước khi in, nên đây là giá trị đã làm tròn, không phải byte chính xác; không logic nào rẽ nhánh theo nó. Không parse được thì in `unreported`, không bịa số.
- **Lock dùng chung với Frontend (`BUILDKIT_LOCK`).** BE giữ `<state_dir>/deploy.lock`, FE giữ `/var/lock/hsmibot-frontend-deploy.lock` — **hai lock rời nhau**, nên trước đây không gì ngăn hai repo cùng build và cùng prune một cache store. Nay cả hai lấy thêm `/var/lock/hsmibot-buildkit.lock` (đổi bằng `buildkit_lock_path`) quanh đúng hai cửa sổ chạm BuildKit:

  | Giai đoạn | Chờ | Khi lock đang bị giữ (BUSY) | Khi không mở được file lock (UNAVAILABLE) |
  |---|---|---|---|
  | `build` | 900 s | **Dừng deployment** (exit 1) — không build khi không serialise được | **Dừng deployment** (exit 1) |
  | `cache` (prune) | 60 s | **Bỏ prune** + warning, lần deploy sau áp lại đúng giới hạn | **Bỏ prune** + warning |

  Hai giai đoạn xử lý khác nhau vì **giá của việc từ chối khác nhau**. `build` là bước cuối trước khi có bất kỳ thay đổi nào: chưa build image, chưa backup, chưa migrate, chưa restart container — nên từ chối ở đó không mất gì, và cả BUSY (repo kia đang build) lẫn UNAVAILABLE (host này không serialise được) đều **không được phép bỏ qua trong im lặng**. Ngược lại, `cache` chỉ chạy **sau** khi deployment đã SUCCESS và health PASS; prune là advisory nên nó nhường đường và ghi warning. UNAVAILABLE ở `cache` không thể làm cache phình vô hạn, vì trên host đó `build` đã từ chối chạy ngay từ đầu.

  Log để kiểm chứng trên VPS: `BUILDKIT_LOCK=HELD stage=build` → `BUILDKIT_LOCK=RELEASED stage=build` → `BUILDKIT_LOCK=HELD stage=cache` → `BUILDKIT_LOCK=RELEASED stage=cache`. Lock được giải phóng cả khi build **thành công** lẫn khi build **thất bại** (`finally`), có test cho cả hai.
- Về mức độ nghiêm trọng: BuildKit tự giữ store nhất quán và **không bao giờ** prune một record mà build đang chạy đang giữ (`len(cr.refs) == 0` trong `pruneOnce`), nên concurrency **không thể** làm hỏng image hay cache entry. Rủi ro thật là (a) prune của repo này xoá cache repo kia sắp tái dùng → build chậm, và (b) hai build Maven cùng lúc trên host 3 core / 4 GB RAM. Lock giải quyết cả hai; nó là biện pháp về hiệu năng và tài nguyên, không phải về tính đúng đắn. Hệ quả vận hành của việc `build` nay dừng khi không lấy được lock: nếu `/var/lock` không ghi được, **deployment sẽ thất bại thay vì chạy không serialise** — đây là đánh đổi có chủ ý, và thông điệp lỗi nêu đúng nguyên nhân.
- **Vì sao `--max-used-space` chứ không phải `--keep-storage`.** Buildx 0.30+ (VPS) không còn `--keep-storage`: CLI in `keep-storage flag has been changed to reserved-space`. Ba flag dung lượng có ngữ nghĩa **khác nhau**, đã kiểm chứng bằng `docker buildx prune --help`:

  | Flag | Ý nghĩa | Dùng ở đây |
  |---|---|---|
  | `--max-used-space` | Mức cache **tối đa** được phép giữ lại | **Có** — đây là trần cần thiết |
  | `--reserved-space` | Mức cache **luôn** được giữ (sàn). Đây mới là tên mới của `--keep-storage` | Không — sàn không chặn được tăng trưởng |
  | `--min-free-space` | Dung lượng trống mục tiêu **sau** khi prune | Không |

  Đổi `--keep-storage` thành `--max-used-space` **không** phải đổi tên: đó là đổi ngữ nghĩa từ sàn sang trần.
- Luôn áp **cả hai** giới hạn. Mặc định `max_age_hours: 168` (7 ngày) và `max_used_bytes: 8589934592` (8 GiB): giữ cache đủ để tái dùng layer dependency (xem mục 1), nhưng không để nó phình vô hạn. Trần 8 GiB chọn theo số đo thật trên VPS ngày 2026-11-16: cache đã ở 3.583 GB với 25 GB trống, nên trần 4 GiB sẽ kích hoạt thu hồi gần như mỗi lần deploy.
- Cấu hình trong `/etc/hsmibot/deploy.json`:
  ```json
  "build_cache": {"enabled": true, "max_age_hours": 168, "max_used_bytes": 8589934592}
  ```
  Bỏ key đi thì mặc định như trên. `"enabled": false` để tắt (in `BE_BUILD_CACHE=SKIPPED reason=disabled`). Giá trị ngoài khoảng cho phép (`max_age_hours` không thuộc 1–8760, hoặc `max_used_bytes` < 512 MiB) bị **từ chối**: in `BE_BUILD_CACHE_WARNING` và **không** prune, thay vì prune với giới hạn vô nghĩa.
- **Trần là ngân sách của cả host, không phải của từng repo.** Backend và Frontend build qua **cùng một Docker daemon và cùng builder mặc định** (driver `docker`), nên dùng **chung một** BuildKit cache store: lệnh prune của repo nào cũng tác động tới cache của cả hai. Hai trần 8 GiB **không** cộng thành 16 GiB — trần nào chạy **sau** sẽ là trần có hiệu lực. Vì vậy hai giá trị **phải khớp nhau**: nếu Frontend để 4 GiB trong khi Backend để 8 GiB, mỗi lần deploy Frontend sẽ cắt cache của Backend xuống 4 GiB. Đổi một bên thì phải đổi bên kia (`--cache-max-used-bytes` của `FE-Web-HSMIBot/deploy/retain-frontend-images.py`).
- Thứ tự bắt buộc: prune chạy **sau** build, backup, migration và cutover. Có test cưỡng chế (`test_the_build_never_prunes_and_the_prune_never_builds`).

**Bản được giữ (`BE_RETAINED`).** In Current và Previous theo container, tag và image ID kèm kích thước image:

```
BE_RETAINED reason=current container=hsmibot-be tag=hsmibot-be:<sha> image=sha256:... image_size=420.0MiB
BE_RETAINED reason=previous_rollback container=hsmibot-be.previous-<UTC> tag=... image=... image_size=...
```

**Dung lượng (`BE_STORAGE_*`).**

- `BE_STORAGE_DOCKER <dòng>`: nguyên văn `docker system df`. Đây là lệnh **chỉ đọc** — nó báo cáo và không thu hồi gì, và là lệnh `system` duy nhất mà deploy được phép gọi. Dòng `Build Cache` ở đây là cơ sở để điều chỉnh `keep_bytes`.
- `BE_STORAGE_FS which=root|docker|state`: tổng/đã dùng/còn trống của từng filesystem (`/`, Docker root, state dir), tương đương `df -h /`. Nếu nhiều mục trùng filesystem, dòng sau ghi chú rõ.

**Ngưỡng dung lượng trước khi deploy.** Preflight (chỉ đọc, chạy trước build/backup/migration) yêu cầu Docker root **và** state dir mỗi nơi còn ít nhất `minimum_free_bytes` (mặc định 2 GiB), nếu không thì `DEPLOY_PREFLIGHT=FAIL` và không có gì bị thay đổi. Deploy **không bao giờ** xóa image rollback để lấy chỗ: thiếu chỗ là dừng, không phải dọn thêm.

## 10. Lệnh build: Buildx tường minh

**Trước:**

```sh
docker --host unix:///var/run/docker.sock build \
  --build-arg GIT_SHA=<sha> --tag hsmibot-be:<sha> <release>
```

`docker build` chọn builder theo mặc định của CLI và daemon, nên **builder nào chạy là thuộc tính của host, không phải của script này**. Log production ngày 2026-11-15 in `Step 1/16` / `Successfully built` — tức classic builder — trên một host nay đã có Buildx.

**Sau:**

```sh
docker --host unix:///var/run/docker.sock buildx build \
  --progress plain \
  --platform linux/amd64 \
  --build-arg GIT_SHA=<sha> \
  --tag hsmibot-be:<sha> \
  --load \
  <release>
```

- `buildx build`: builder không còn phụ thuộc mặc định của host.
- `--load`: nạp image vào local image store. Mọi bước sau (`inspect`, `create`, health, cleanup, rollback) đều cần image ở đó; với driver khác `docker` thì không có `--load` là image sẽ bị bỏ đi sau khi build.
- `--platform linux/amd64`: cấu hình qua `build_platform`; chỉ nhận platform `linux/*`.
- `--progress plain`: log xác định, giữ được dòng `CACHED` để kiểm chứng cache reuse.
- **Không đổi:** tag bất biến `hsmibot-be:<sha>`, build-arg `GIT_SHA` (nguồn của label `org.opencontainers.image.revision` mà cleanup và rollback dùng để nhận diện revision), trần 30 phút, và không cần registry.

**Cache strategy của Dockerfile.** Thứ tự layer: `.mvn` + `mvnw` + `pom.xml` → `dependency:go-offline` → `COPY src` → `package` → runtime stage. Thay đổi chỉ ở source **không** làm mất layer dependency.

Đã cân nhắc và **không** dùng `RUN --mount=type=cache,target=/root/.m2`: layer dependency đã đạt đúng tính chất mà yêu cầu cần, trong khi cache mount sẽ (a) khiến Dockerfile không build được bằng classic builder, (b) là BuildKit cache nên vẫn bị `buildx prune` thu hồi, (c) thêm phức tạp mà lợi ích chỉ xuất hiện khi `pom.xml` đổi. Nếu sau này `pom.xml` đổi thường xuyên thì mới nên xem lại.
