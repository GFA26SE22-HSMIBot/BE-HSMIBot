# Person evidence and Backend face recognition (FACE-04) — 2026-10-31

Status: offline implementation. Not deployed; the Robot is OFF; no live Broker/Gateway/ROS/VPS operation was done.

## Edge vs Backend

| Robot (Raspberry Pi 5) | Backend (VPS) |
| --- | --- |
| YOLO26n NCNN person detection (existing Vision Worker) triggers capture | Workflow orchestration, CHECK_IF, LOG_EVENT, PUSH_ALERT |
| SCRFD-500M face detection + capture-quality score, only to choose frames | Evidence storage (existing Media rows, Supabase private bucket) |
| BEST_SHOT: up to 3 full-frame JPEGs, uploaded over HTTPS | SCRFD detection + 5-point alignment + MobileFaceNet `w600k_mbf` embedding (Python, ONNX Runtime CPU) |
| No embedding, gallery, identity or alert | Gallery from registered House face images, KNOWN / UNKNOWN / UNVERIFIED |

JPEG never travels over MQTT; MQTT carries only the command, result and media references.

## Workflow step

`SENSE_AND_DETECT / ANALYZE_VISION`, `mode` `PERSON_DETECTION`, optional `onDetect` (camelCase static config):

```json
{"schemaVersion": 1, "mode": "PERSON_DETECTION", "minConfidence": 0.5,
 "onDetect": {"captureEvidence": true, "captureMode": "BEST_SHOT", "durationSeconds": 4, "maxImages": 3, "upload": true}}
```

- `onDetect` only with PERSON_DETECTION. `captureEvidence`/`upload` may only be `true`; `captureMode` only `BEST_SHOT`
  (BURST/VIDEO_CLIP are not implemented); `durationSeconds` 1..10 (default 4); `maxImages` 1..3 (default 3).
- Step `timeoutSeconds` (clamped 1..30) is how long the Robot watches for a person.
- Without `onDetect` the step, command and output are byte-for-byte what they were.

Typical workflow: `ANALYZE_VISION(onDetect)` → `CHECK_IF recognition_status EQ "UNKNOWN"` (onTrue `Báo người lạ`, onFalse `END`)
→ `PUSH_ALERT`. Nothing alerts automatically; UNVERIFIED never satisfies an `EQ "UNKNOWN"` check.

## MQTT v2 (additive, schema copies byte-identical)

At dispatch the Backend reserves a `PERSON_EVIDENCE_CAPTURED` Mission Event and `maxImages` PENDING image Media rows
for this MissionStep (idempotent per step) and sends their IDs:

```json
{"stepType": "SENSE_AND_DETECT", "action": "ANALYZE_VISION",
 "input": {"mode": "PERSON_DETECTION", "timeout_seconds": 15, "min_confidence": 0.5,
           "on_detect": {"capture_mode": "BEST_SHOT", "duration_seconds": 4, "max_images": 3, "media_ids": [101, 102, 103]}}}
```

Execution budget: `timeout_seconds + 2 + duration_seconds + 40` (Gateway and Backend), expiry +15 s.

Success output = the existing 8 fields plus `evidence` (present exactly when the command had `on_detect`):

```json
{"action": "ANALYZE_VISION", "mode": "PERSON_DETECTION", "detected": true, "count": 1, "max_confidence": 0.88,
 "recognition_status": null, "person_id": null, "unknown_person": null,
 "evidence": {"capture_mode": "BEST_SHOT", "face_status": "USABLE_FACE", "frames": 12,
              "media": [{"media_id": 102, "size_bytes": 51234, "face_count": 1, "face_score": 0.86},
                        {"media_id": 101, "size_bytes": 49876, "face_count": 1, "face_score": 0.42}]}}
```

- No person: `detected:false`, `evidence:null`, nothing captured or uploaded; the step completes immediately.
- `face_status`: `USABLE_FACE`, `NO_USABLE_FACE` (still uploads the best person frame), `NOT_ASSESSED` (Robot face detector unavailable).
- Capture or upload failure is a FAILED step (e.g. `MEDIA_UPLOAD_HTTP_503`), never a guessed result.
- The Backend accepts only media reserved for this step, AVAILABLE in storage, `image/jpeg`, with the reported size.
  Reserved IDs the Robot did not use become FAILED (`Evidence not captured`).
- A Mission cancel publishes CANCEL for an in-flight capture (as for navigation); the Robot stops sampling/uploading and
  answers `CANCELED_BY_BACKEND`.

## Backend recognition

1. The Robot result commits and is ACKed; the step stays `RUNNING` with the Robot output (`MissionExecutionService.awaitAnalysis`).
2. `FaceEvidenceAnalysisWorker` (own single-thread scheduler, poll 2 s, never the MQTT consumer/outbox) downloads each
   evidence JPEG, calls the Python service, loads the gallery and decides; then `completeAnalysis` completes the step and
   continues the Mission (CHECK_IF/PUSH_ALERT see the final identity). A cancelled Mission discards the analysis.
3. The stored step output keeps the evidence and adds `recognition_status`, `person_id` (face profile ID),
   `unknown_person` and a `recognition` object (`status`, `reason`, `display_name`, `similarity`, `margin`, per-image
   votes, model fingerprint, thresholds, `calibrated:false`, `liveness_verified:false`).

Decision (`FaceRecognizer`): per usable face, best cosine per registered profile; KNOWN if ≥ known threshold with margin
over the next profile, UNKNOWN if ≤ unknown threshold, otherwise it abstains. Step result:
KNOWN/UNKNOWN only when all voting faces agree; UNVERIFIED with reason `NO_USABLE_FACE`, `MULTIPLE_FACES`,
`GALLERY_EMPTY`, `AMBIGUOUS`, `IDENTITY_INCONSISTENT`, `AI_NOT_CONFIGURED`, `AI_UNAVAILABLE` or `EVIDENCE_UNREADABLE`.

Gallery (`FaceGallery`): AVAILABLE images of ACTIVE face profiles whose member is ACTIVE. Each image is embedded once per
model fingerprint into `face_embedding` (V49, additive; READY only with exactly one usable face). A new model fingerprint
rebuilds lazily; old rows are ignored. Registered images are never modified. No embedding is ever sent to the Robot.

Retention: evidence media is `media_source=ROBOT_EVENT` and expires 3/14/7 days after upload for
KNOWN/UNKNOWN/UNVERIFIED unless pinned; see [media-retention.md](media-retention.md).

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `FACE_AI_URL` | empty | Internal origin of the AI service, e.g. `http://face-ai:8100`. Empty → UNVERIFIED `AI_NOT_CONFIGURED` |
| `FACE_AI_TOKEN` | empty | Bearer token shared with the AI service |
| `FACE_AI_CONNECT_TIMEOUT_MS` / `FACE_AI_READ_TIMEOUT_MS` | 2000 / 20000 | Per request |
| `FACE_ANALYSIS_ENABLED` | true | Poller switch. When `false`, a Mission with an `onDetect` step is refused at start (409 `FACE_ANALYSIS_DISABLED`, stays QUEUED, no Robot command) and dispatch re-checks it, so evidence never waits for an idle worker. Plain PERSON_DETECTION is unaffected |
| `FACE_KNOWN_MIN_SIMILARITY` | 0.45 | **Uncalibrated** |
| `FACE_KNOWN_MIN_MARGIN` | 0.08 | **Uncalibrated** |
| `FACE_UNKNOWN_MAX_SIMILARITY` | 0.25 | **Uncalibrated** |

The AI service (`AI-service-HSMIBot`) exposes `/v1/faces/analyze`; the Backend sends raw JPEG/PNG/WebP bytes and receives
SCRFD detections plus quality-gated `w600k_mbf` embeddings. Identity matching remains in this Java service;
`--model-dir` (`scrfd_500m.onnx`, `w600k_mbf.onnx`), `--det-size 640`, `--min-face-px 40`, `--min-sharpness 20`, `--threads ≤ 2`;
body ≤ 8 MiB, ≤ 25 MP; binds 127.0.0.1 by default. Logs never contain images or embeddings.

## VPS target (not verified)

Ubuntu 22.04, x86_64, 2 vCPU Xeon E5-2695 v2 (AVX, no AVX2), ~3.8 GiB RAM, no GPU, Docker 29, Python 3.10.
Plan: one container, `--memory 768m --cpus 1`, private Docker network only (no published port), threads 2.
The models were never run on that CPU nor benchmarked: ONNX Runtime/NumPy wheel compatibility without AVX2, latency and
RAM are **VPS runtime verification pending**. Spring Boot currently has no memory limit; leave headroom.

## Models

`scrfd_500m.onnx` and `w600k_mbf.onnx` are the InsightFace `buffalo_sc` models already used on the Robot
(`/home/ubuntu/ros2_ws/vision/models/face/...`). They are not in any repository and were not available on the Mac,
so no real inference ran in this task. InsightFace pretrained models are licensed for non-commercial research only;
confirm this fits the academic project before use. Copy them from the Pi to a private VPS path (not Git), record their
SHA-256, mount read-only. The fingerprint is derived from both files.

## Offline tests (this task)

- `FaceRecognizerTest` (10): decisions, abstention, conflicts, multiple faces, empty gallery, AI unavailable, strict
  AI response parsing, evidence wire contract.
- `MissionPersonEvidenceIntegrationTest` (9, H2 + mocked Storage/AI): validation and backward compatibility, reservation,
  upload ownership checks, KNOWN before workflow continues, UNKNOWN → CHECK_IF → one PUSH_ALERT, UNVERIFIED never alerts,
  no-person, Robot failure, cancel during capture/analysis, duplicate result, model fingerprint rebuild.
- `ai-service/tests` (5 + 1 skipped real-model test): SCRFD decode, alignment, embedding encoding, HTTP limits.
- Mock integration only. Real model inference, VPS runtime and physical Robot E2E are NOT verified.

## Live prerequisites (do not perform without separate approval)

1. Review backup; apply V48 (manual config sync, from main) and V49 (`face_embedding`) to the target DB **before** deploying this Backend
   (`spring.jpa.hibernate.ddl-auto=validate` fails otherwise).
2. Build/run the face container on a private network with limits; verify `/health` and one real image on the VPS.
3. Set `FACE_AI_URL`; deploy Backend + Robot (Gateway, effects agent, schema) together — the wire change is additive but
   an old Gateway rejects `on_detect`.
4. Calibrate thresholds on real Robot evidence (2–2.5 m, low camera angle) before relying on KNOWN.
