# Face VPS v2 — đặc tả triển khai

Ngày 19/11/2026. Trạng thái: thiết kế dựa trên source local, chưa triển khai runtime,
chưa migration, chưa nghiệm thu VPS/Pi. Không chứa thông tin đăng nhập.

## Ranh giới

- Pi/Aurora: camera và MJPEG có xác thực; không chạy model nhận diện cho luồng v2.
- AI-service-HSMIBot trên VPS: SCRFD, alignment, ArcFace, tracking và matching.
- BE: quyền House, ảnh gốc private, enrollment jobs, gallery, relay và Episode/Event/Alert.
- FE: upload 5 ảnh, trạng thái xử lý, video qua Camera Relay và overlay nhiều track.
- FACE-04 Mission evidence là đường riêng; không thay đổi hành vi Mission trong release này.
- Không dừng Vision Worker/Pi AI hiện hữu cho đến khi xác định các consumer khác
  (PERSON_DETECTION, fire, media AI, v.v.). Chuyển face live sang VPS không đồng nghĩa
  được phép tắt toàn bộ perception trên Pi.

## Hiện trạng đã đối chiếu

1. `FaceService.enroll`: lưu ảnh và ACTIVE profile trước; pad ảnh thiếu thành 5;
   AI reject/unavailable chỉ ghi log. Không đáp ứng validation bắt buộc của v2.
2. `FaceVisitorService.register`: một ảnh, ACTIVE trước, chọn embedding đầu tiên;
   chưa có bộ 5 ảnh hoặc job durable cho Visitor.
3. AI `live_stream.py`: bỏ frame có nhiều usable faces, một last_key chống lặp,
   gọi HTTP ingest đồng bộ trong vòng inference. Gallery lỗi giữ cache cũ vô hạn;
   chưa kiểm tra fingerprint Gallery với model đang chạy trước matching.
4. `LiveRecognitionIngestService`: lưu event/evidence, tạo alert UNKNOWN và phát
   `recognition.updated` cùng đường. Không dùng endpoint này để gửi metadata mỗi frame.
5. FE `RecognitionOverlay`: một label và thumbnail chứng cứ; chưa vẽ bbox nhiều mặt.
6. Gateway live controller hiện gọi validateKey; v2 phải kiểm tra thêm Robot được
   provisioned và scope hiện tại, không chỉ kiểm tra shared secret hợp lệ.

## Enrollment chung cho Member và Visitor

Tạo enrollment attempt riêng, không dùng ACTIVE/INACTIVE của danh tính làm trạng thái
xử lý ảnh. Attempt có UUID, House, subject kind/id, generation, modelFingerprint,
status, slot errors, retryAt, attemptCount và timestamps; tham chiếu đúng 5 ảnh gốc.
Visitor cần bảng ảnh con thay vì ghi đè cột storage_key đang có. Migration additive,
không sửa SQL đã áp dụng; quyết định số migration từ HEAD tại lúc implementation.

State: PENDING -> PROCESSING -> READY hoặc REJECTED; lỗi mạng/model/service ->
RETRY_WAIT -> PROCESSING. Retry hữu hạn mỗi đợt, có backoff và retry thủ công;
không retry vô hạn một ảnh đã bị REJECTED vì chất lượng.

- Giữ endpoint Member `.../face-profile/enrollment` với slot1..slot5; yêu cầu đúng
  5 file không rỗng, không pad/truncate. Visitor thêm endpoint bộ ảnh tương tự;
  endpoint một ảnh cũ không được âm thầm coi là enrollment v2 đã READY.
- BE kiểm tra quyền trước khi đọc/ghi ảnh; áp dụng HouseAccess.face hiện hữu cho
  Member, OWNER cho Visitor. Recheck quyền/scope khi promote sau HTTP AI.
- Lưu ảnh chuẩn hóa private trước, tạo durable attempt. AI lỗi vẫn giữ ảnh trong
  attempt để xử lý lại. Không đưa ảnh chưa kiểm tra vào Gallery.
- SCRFD xác nhận đúng một mặt trong mỗi ảnh; kiểm tra kích thước, độ nét, ánh sáng,
  pose trái/phải có dấu và cùng danh tính. Chỉ absolute yaw không đủ chứng minh
  có cả hai phía. Threshold là cấu hình ban đầu cần hiệu chỉnh, không cam kết accuracy.
- InsightFace đã thực hiện alignment trong recognizer; không thêm alignment lần hai.
- Trả đúng 5 vector L2-normalized 512 float32, fingerprint từ weights thực tế.
  Không dùng seeded vector, vector null, relaxed hoặc skip-validation cho READY v2.
- READY promote cả bộ trong transaction sau khi xác nhận attempt/generation còn
  hiện hành, subject còn hợp lệ và model đúng. Response lỗi nêu slot/code rõ ràng.
- Khi cập nhật: bộ READY cũ tiếp tục phục vụ đến khi bộ mới READY; xóa/thu hồi là
  thao tác riêng có hiệu lực ngay. Xử lý ảnh cũ sau commit, không xóa ảnh mới khi cleanup lỗi.
- Worker claim theo DB lock/lease để recover crash; gọi AI ngoài transaction DB dài.
  Lease hết hạn chỉ cho phép retry cùng attempt; generation fencing chặn kết quả cũ.

## Gallery

Snapshot gồm House/Robot scope token do BE cấp, version SHA-256 ổn định,
modelFingerprint, generatedAt, validUntil và entries hợp lệ. Mỗi subject giữ đủ
embedding đã READY; matching xếp hạng theo subject, không coi hai ảnh của cùng
một người là hai đối thủ khi tính margin.

Version thay đổi khi ảnh/embedding/model/trạng thái/Visitor validity thay đổi.
AI refresh có điều kiện bằng version; BE chọn model rõ ràng, không chọn global
latest fingerprint từ một House khác. Không restart AI để reload Gallery.

Visitor hết hạn phải bị loại ngay tại AI bằng validUntil dù chưa tới lần refresh.
Thu hồi/đổi House tăng scope/version; worker xóa labels/cache cũ. Cache được dùng
chỉ trong freshness window hữu hạn; quá hạn, HTTP auth/scope error hoặc fingerprint
không khớp -> UNVERIFIED, không tiếp tục gắn tên hoặc kết luận UNKNOWN.
Gallery rỗng được phân biệt với Gallery không tải được. Mặc định Gallery không có
enrollment READY -> UNVERIFIED/GALLERY_EMPTY, không tạo cảnh báo hàng loạt.

## Tracking và inference VPS

Track key = workerSessionId + streamSessionId + trackId; ID không phải personId.
Một frame có N mặt được xử lý độc lập, với ngưỡng N/candidate queue có cấu hình.
Association một-một, dùng motion/IoU và tùy chọn embedding; không gán hai mặt
đồng thời vào một track. Không gộp người dựa vào tên hoặc trạng thái UNKNOWN.

Capture và inference dùng latest-frame buffer; frame cũ bị thay, không xếp hàng
video vô hạn. Tracking update và recognition cadence tách nhau: bbox có thể cập
nhật thường xuyên, embedding refresh khi mặt đủ chất lượng/cadence thích hợp.
Giữ best shot riêng từng track, có TTL và giới hạn byte/RAM. Bỏ embedding/ảnh
khi track hết hạn, chỉ giữ dữ liệu cần cho outbox sự kiện đã được tạo.

KNOWN/VISITOR yêu cầu score và margin đạt ngưỡng cùng fingerprint; UNKNOWN chỉ
khi Gallery khỏe, mặt đủ chất lượng và score thấp rõ ràng. Vùng trung gian hoặc
ảnh kém là UNVERIFIED. Dùng nhiều quan sát để chuyển trạng thái ổn định; không
để một frame chất lượng thấp ghi đè danh tính chắc chắn hoặc kích hoạt alert.

## Relay realtime — endpoint mới, không lưu event

Đề xuất `POST /api/gateway/robots/{robotId}/live-recognition/frames`, JSON:

```json
{
  "schemaVersion": 2,
  "workerSessionId": "<uuid>",
  "streamSessionId": "<uuid>",
  "sequence": 42,
  "capturedAt": "2026-11-19T03:00:00Z",
  "image": {"width": 1280, "height": 720},
  "galleryVersion": "<sha256>",
  "modelFingerprint": "<sha256>",
  "scopeToken": "<opaque-server-issued-scope>",
  "tracks": [
    {"trackId": "7", "bbox": [100, 80, 230, 250], "status": "UNKNOWN"}
  ]
}
```

BE authenticate worker, resolve provisioned Robot -> current House và kiểm tra
scope; không tin houseId/displayName từ client. KNOWN/VISITOR label lấy từ snapshot
ủy quyền còn hiệu lực. Validate finite bbox, kích thước, sequence, timestamps,
max tracks/body/rate; từ chối stream cũ hoặc scope đã đổi.

Relay chỉ giữ snapshot mới nhất trong RAM, publish event mới
`recognition.tracks.updated`, không gọi event/evidence/alert repositories.
Tra cứu quyền/scope vẫn có thể cần DB; “RAM-only” nghĩa là không persist metadata
mỗi frame, không có nghĩa bỏ authorization. Cache scope có invalidation và TTL.
Realtime subscription phải áp dụng LIVE_VIEW policy cho MEMBER; membership đơn
thuần không đủ để cho người không được xem camera đọc metadata nhận diện.

FE render mảng tracks, không lấy event DB để cập nhật overlay. Transform bbox theo
source image dimensions, object-fit/letterbox/crop/mirror thực tế của viewport.
Không dùng tọa độ CSS như tọa độ camera. Frame rỗng xóa ngay các track không còn;
TTL phía FE xóa overlay nếu stream/relay ngừng. Đổi House/Robot/session hoặc Gallery
revoke xóa nhãn cũ ngay. Không đưa embedding/secret vào payload FE.

MJPEG hiện không có frame ID đồng bộ với overlay: timestamp chỉ giúp loại stale,
không bảo đảm bbox khớp chính xác từng video frame. Nghiệm thu cần đo độ lệch;
muốn đồng bộ chính xác phải thêm identity/timestamp của frame từ camera relay.

## Event và Episode

UNKNOWN ổn định cần số quan sát tối thiểu VÀ thời lượng tối thiểu, không dựa vào
một frame hoặc đếm nhiều retry của cùng một observation. Các giá trị khởi đầu
(ví dụ 3 observations/2 giây) cấu hình được và phải hiệu chỉnh thực tế.

Đường sự kiện dùng bounded asynchronous queue/outbox riêng. Event key cố định
cho cùng một logical request; retry cùng key và bytes, không tạo UUID mới mỗi retry.
Không block capture/inference khi upload chậm. Khi queue đầy, giữ snapshot tốt
nhất theo track và báo drop/deferred metrics; không tuyên bố event đã persist.

Mở rộng `/events` bằng contract versioned có observationId, track key, scope,
galleryVersion/modelFingerprint và evidence. BE kiểm tra binding, thời gian và
idempotency scoped theo Robot; cùng key khác payload -> 409, không trả duplicate
thành công cho dữ liệu khác. Recheck Member/Visitor validity trước persistence.

Episode persist độc lập theo House + Robot + track/session, có openedAt,
lastObservedAt, closedAt, status và event/alert links. Unique active key và khóa
transaction chống hai request mở hai Episode. Không dùng cooldown chung Robot
làm mất Alert của người lạ thứ hai. Một Episode chỉ tạo một Alert đầu tiên.

Heartbeat quan sát UNKNOWN gửi trên đường event-control nhẹ ở cadence riêng,
không dùng overlay frames để ghi DB. Evidence tối đa một event/30 giây/Episode
(mặc định đề xuất); heartbeat chỉ cập nhật lastObservedAt ở cadence giới hạn.
Không gắn lastObservedAt với lần lưu ảnh: nếu chỉ gửi ảnh mỗi 30 giây và timeout
cũng 30 giây thì sẽ đóng/mở Episode sai. Đóng sau 30 giây không còn quan sát;
job sweep dùng thời gian BE, không tin clock AI để kéo dài vô hạn.

Sau worker restart không tự suy ra track mới là người cũ. MVP chấp nhận Episode
mới, có notification cooldown riêng; liên kết bằng embedding là bước tùy chọn
sau validation, không gộp nhầm nhiều người để giảm spam. Không broadcast vector.
UNVERIFIED mặc định chỉ relay; lưu/cảnh báo kéo dài là policy opt-in riêng.

Event/Alert publish STOMP sau commit. Ảnh private kiểm tra policy phù hợp; không
lấy việc “có membership” thay cho quyền LIVE_VIEW/MEDIA/HISTORY. Sau Robot transfer,
request cũ phải bị fence, không ghi bằng chứng của nhà trước vào nhà mới.

## Thứ tự release và nghiệm thu

1. BE schema/job + AI strict enrollment + FE 5 ảnh cho cả hai loại; chứng minh AI
   outage/retry, reject theo slot, replacement race, revoke/expire và rebuild model.
2. AI multi-face/tracker + Gallery freshness; test hai mặt giao nhau, mất/reappear,
   stream restart, model mismatch, revoked Visitor và empty/unavailable Gallery.
3. BE frame relay + FE overlay; test authorization, stale/reordered frames,
   letterbox/resize và bảo đảm frame route không gọi các DB write/storage/alert ports.
4. Durable Episode/Event/Alert + async evidence; test concurrent open, stable
   unknown, hai người lạ, retry/conflicting payload, timeout/cooldown/restart.
5. Build/tests offline từng repo, migration trên DB disposable; chuẩn bị release
   cụ thể, backup/rollback. SSH chỉ đọc log/status trước nghiệm thu có vận hành.
   Không chạy navigation/motor để kiểm thử face. Triển khai live là bước riêng.

Thông tin SSH không nằm trong đặc tả. Đường liên lạc riêng của MQTT, navigation,
camera và FACE-04 được giữ nguyên cho đến khi có thay đổi contract tương ứng.
