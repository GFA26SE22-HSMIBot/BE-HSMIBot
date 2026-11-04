# PR1-C.14-C.0 — Media storage hardening checklist

Scope: regression hardening only. This work does not replace C.14-B.2 Final Review, connect `DurableMediaUploadService` to HTTP, or make Durable Upload end-to-end complete.

## Media writers and callers inventory

| Write or storage boundary | Writers / callers | Guard and current boundary |
|---|---|---|
| Create Media in `PENDING` | `MediaService.create`; `CaptureMediaHandler`; `AnalyzeVisionHandler`; `PatrolZoneHandler` | User request and mission execution create metadata before bytes exist. |
| User-reported upload status | `MediaController` → `MediaService.uploadStatus` | Per-Media mutex, row lock and owner access check. Accepts only the transition matrix below; cannot claim `AVAILABLE`, `MISSING` or `DELETED`. |
| Robot upload status and object writes | `MediaGatewayController` → `MediaUploadService.uploadFromGateway` → `MediaStorage.store` | Legacy synchronous upload path; per-Media mutex spans row and storage operations. It sets `UPLOADING`, then `AVAILABLE` after storage verification, or `FAILED` on storage failure. Existing `AVAILABLE` retries require the same content. |
| Durable staged upload | No HTTP/controller caller; `DurableMediaUploadService` → `MediaStorage.stage`; `MediaUploadFinalizer` → `publish`, `inspect`, `cleanup` | Isolated path only. It is not the active Robot upload path and does not provide complete retry/recovery lifecycle. |
| Missing-object observation | `MediaUploadService` retry and download branches | Sets `MISSING` only after the referenced local object is observed absent. |
| Delete and retention | `MediaService.delete`; `MediaRetentionCleanup` | Delete is serialized by the Media mutex; retention writes `DELETED` after its cleanup path. |
| Capture/mission failure | `MqttCommandService`; `MissionMediaCleanupWorker` | Failure callbacks change only eligible in-progress capture rows to `FAILED`. |
| Durable ledger finalization | `MediaStorageOperationTransitions` via `MediaUploadFinalizer` | Conditional SQL transitions publish metadata to `AVAILABLE` only after canonical object verification. The durable service remains unwired. |

Other `MediaStorage` accessors used by the active Media flows are `MediaService` download/open/exists/delete and `MediaRetentionCleanup` delete. Face-image and mapping-bundle storage are separate domains and are not Media row writers.

## Upload-status transition contract

The `/upload-status` endpoint supports these transitions:

| Current | Allowed next status |
|---|---|
| `PENDING` | `PENDING` |
| `UPLOADING` | `PENDING`, `UPLOADING`, `FAILED` |
| `FAILED` | `PENDING`, `FAILED` |
| `AVAILABLE`, `MISSING`, `DELETED` | None |

No endpoint request can set `AVAILABLE`, `MISSING` or `DELETED`; those states require the corresponding storage verification or delete path. A null current status follows the `PENDING` rules.

The C.14 lifecycle state-machine design specifies durable upload states but does not expand the user-reported `/upload-status` endpoint contract. No independent requirement was found to allow `PENDING → UPLOADING` through this endpoint; the legacy transition guard is therefore retained. The gateway upload service itself owns the storage-backed `UPLOADING` transition.

## Regression evidence

| Item | Regression coverage |
|---|---|
| 1. Inventory all Media writers/callers | Inventory above; verify against Media setters, `MediaStorage` usages and the controller/mission/MQTT paths. |
| 2. Upload-status transitions | `MediaUploadStatusTransitionTest` checks every pair across all six current and requested statuses, plus every requested destination from null current status using the independent `PENDING` fallback matrix. `MediaUploadServiceTest` covers successful upload, storage failure, missing object and same/different-content retry behavior. |
| 3. Mutex release on exception | `MediaOperationLockTest.exceptionReleasesAllLocks` throws inside the critical section and proves another thread can reacquire both locks. |
| 4. Staging checksum and changed content | `LocalMediaStorageTest.changedStagingIsNotPublishedAndRemainsForInspection` mutates staged bytes and confirms publish rejects them without creating a canonical object. |
| 5. No-replace publish | `LocalMediaStorageTest.stagedConflictAndInvalidTokenNeverOverwriteOrEscape` confirms a different-content destination conflict preserves the original bytes. Same-content publication remains an idempotent retry. |
| 6. Idempotent staging cleanup | `LocalMediaStorageTest.stagingPublishInspectionAndCleanupAreIndependent` cleans the same token twice and confirms the published object remains intact. |

Filesystem primitive tests use a real local temporary filesystem. They do not prove Linux crash durability, process-restart recovery, cross-host locking or production mount behavior.

## Execution groups and test results

| Group | Checklist | Result |
|---|---|---|
| PR1-C.14-C.0.1 | 1. Media writer/caller inventory; 2. full upload-status transition matrix; 3. mutex release on exception | Complete. Transition, mutex, upload-service and local storage tests passed. |
| PR1-C.14-C.0.2 | 4. staging checksum/change detection; 5. publish no-replace; 6. idempotent cleanup | Complete. Local filesystem regression tests passed. |

| Evidence | Result |
|---|---|
| Focused clean Maven run (`MediaUploadStatusTransitionTest`, `MediaOperationLockTest`, `LocalMediaStorageTest`, `MediaUploadServiceTest`) | 26 tests; 0 failures, 0 errors. |
| `PostgresMediaLifecycleConcurrencyTest` | PASS: 24 tests; 0 failures, 0 errors, 0 skipped. |
| `PostgresMqttMediaPolicyIntegrationTest` | PASS: 45 tests; 0 failures, 0 errors, 0 skipped. |
| Combined PostgreSQL suites | 69/69 PASS; failed/error/skipped: 0/0/0. Database: `127.0.0.1:5432/flyway_full_test`. |
| Latest rerun (`MediaUploadStatusTransitionTest` + both PostgreSQL suites) | 71 tests; 0 failures, 0 errors, 0 skipped. Breakdown: 2 + 24 + 45. |
| Flyway history in isolated database | 59/59 migrations successful; `public.account` exists. |
| Related lifecycle run (local/H2 + PostgreSQL) | 124 tests counted; 0 failures, 0 errors, 69 skipped. The skip count is from this earlier run before PostgreSQL credentials were configured; it is not the final PostgreSQL result above. |

These PostgreSQL results cover only the two named suites on the disposable loopback test database; they do not establish that the full Backend suite passed or validate production.

## Completion boundary

These test results are regression evidence for the six hardening items only. Durable Upload remains an explicit future integration:

`RECEIVING → STAGE → PREPARED → PUBLISH → VERIFY → FINALIZED → CLEANUP`
