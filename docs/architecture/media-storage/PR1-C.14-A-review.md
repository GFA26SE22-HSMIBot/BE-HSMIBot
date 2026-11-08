# PR1-C.14-A — Cross-lifecycle protocol review

**C.14-A.2 verdict: APPROVED FOR IMPLEMENTATION.** The contracts below are sufficient to start the gated implementation sequence; they are not evidence that upload, recovery, quota or deployment works. The user selected one Backend on the current VPS and no initial backup; earlier dedicated Publisher decisions are superseded for this scope. This verdict does not authorize production migration, feature activation or deployment.

## Decisions and evidence

| Decision | Baseline / status | Evidence |
|---|---|---|
| One replica, local VPS, PostgreSQL metadata | User-selected; actual topology/mount unverified | User-approved single-VPS plan; LocalMediaStorage exclusive root lock |
| Admission before multipart resolution | Protocol selected; not implemented/proven in real servlet | MediaUploadAdmissionFilter checks key/semaphore; controller `@RequestPart`; no intent call |
| `RECEIVING → PREPARED → FINALIZED` | Protocol selected; not wired | V56/V57, MediaUploadIntentRepository, MediaUploadService still invokes `store()` |
| Media → operation → quota | Proposed global row order with per-Media mutex outside DB | MediaRepository/IntentRepository; no quota DB table; requires concurrent test |
| Single-process operation lock + generation/token | Proposed, not implemented | Existing root lock is process-level only; DB token check alone cannot fence filesystem |
| Delete two-phase | Journal/receipt v1 contract selected; not implemented or validated | MediaService and MediaRetentionCleanup currently call delete under Media transaction |
| 5 GiB quota/25 MiB/3 uploads/5 GiB free | User-selected initial planning targets, not runtime proof | application settings and user-approved plan; multipart spool remains unaccounted |
| Old media | Preserve historical rows, no inferred provider/backfill | V51 nullable provider, V56/V57 additive |

## Historical C.14-A issues and remaining evidence

* C.14-A.2 specifies additive DB schema for generation/history, active-operation uniqueness, abort, delete intent/receipt, accounting and conditional predicates; implement and validate it as C.14-B. Establish whether V56/V57 ran elsewhere without changing them. No production DB access was made.
* Implement per-Media mutex, lock hierarchy, attempt fencing, startup readiness/recovery, and ensure status/download/mission writers and retention obey it. Resolve inode identity and cleanup failure semantics.
* C.14-A.2 specifies delete journal v1, integrity and fsync ordering; compaction is intentionally unsupported and admission stops at the configured bound. An unlink with no durable receipt remains ambiguous; audited operator repair tooling and its authorization remain implementation/operational requirements.
* Prove actual servlet filter order and bounded spool on deployment stack; root filesystem free-space/inode/permissions/mount and reservation reconstruction require evidence. Current local stage/inspect/publish helpers do not implement full protocol; legacy `store()` remains in use.
* C.14-A.2 blocks new downloads once delete is prepared; already-open streams may complete on Linux and require explicit Linux verification. Conflict resolution is audited and staging/orphan evidence is retained until safely resolved. No automatic cleanup of unverified object or historical metadata.

## C.14-A consistency review

The prior generation-specific object-key sentence conflicted with the approved stable key per Media ID; it is corrected in the state and fencing documents. Same-ID retries reuse the key and must match content, while a new attempt cannot start until the old one is resolved or demonstrably cannot publish. An early in-memory capacity ticket must not invert Media → intent → quota DB lock order: acquire and release the in-memory mutex before beginning DB work, retaining the ticket on uncertain commit. During multipart parsing the full spool reservation is the conservative charge until actual bytes are known; counting both would duplicate usage, and assuming incremental parser callbacks would be unsupported. Physical free space already reflects bytes written, so only remaining reservations are subtracted.

The startup barrier cannot claim recovery is complete merely because its worker does not exist; C.14-C fails closed for unresolved work, and C.14-D remains disabled outside isolated tests until C.15/C.16 are integrated. C.14-A.2 specifies journal encoding, schema-level active-operation uniqueness, quota reconstruction and startup behavior in the linked design documents. C.14-B implements the additive schema without modifying V56/V57; no DB history beyond the prior disposable test was verified. Platform locking/fsync and real servlet behavior remain unverified implementation and rollout gates, not facts established by this review.

## Required test matrix

| Setup / fault | Action | Required result |
|---|---|---|
| Real servlet + isolated PostgreSQL | Pause before multipart parsing | Second connection observes committed RECEIVING before any multipart read/spool; auth/DB failure invokes no parser. |
| Same Media, two requests | Concurrent admission | One active generation, other deterministic conflict; no duplicate side effect. |
| Stale worker | Attempt takeover while old worker pauses at publish | Takeover blocked by mutex/OS ownership; old token cannot mutate DB or publish after takeover. |
| Upload vs explicit delete/retention/pin/status | Interleave each state | Common lock ordering; no publish after delete, no deletion of pin/active intent, no lost update. |
| Quota | Three max multipart uploads with spool and staging | Unique bytes plus reservations never exceed limit; no double-counted hard link; free-space floor checked independently. |
| Linux/isolated PostgreSQL | Kill during parse, staging, after fsync, after PREPARED, link, before/after DB commit | Restart under exclusive lock reconciles or retains conflict; no false AVAILABLE; run recovery twice. |
| DELETE | Kill before/after unlink, before/after parent fsync, before/after receipt/DB commit | Match evidence rules; absence alone never finalizes; no double accounting. |
| Journal/mount/DB | Corruption, outage, symlink, missing mount, ENOSPC/inodes/fsync failure | Fail closed, preserve evidence, no false terminal state or quota release. |
| Windows vs Linux | Run independent filesystem tests and real Linux bind-mount recreate | Record actual platform evidence; Windows directory-fsync no-op is not Linux durability proof. |
| Journal v1 | Truncate, corrupt, duplicate, replay, roll back sequence; crash at temp/link/fsync | Reject corruption/rollback and conflicting replay; preserve intent and accounting; no unauthenticated success. |
| Recovery readiness | Startup with DB outage, orphan, old V56 intent, lost mount or over-limit accounting | Mutation endpoints return 503 and retention remains disabled until reconciliation succeeds. |
| Reservation reconstruction | Kill during parser spool and each reservation-to-actual transfer | Rebuild bounded unique inode charges without duplicate accounting or freeing uncertain bytes. |
| Preconditions | Two independent roots pointed at one ledger or second instance with same root | Deployment policy forbids first; second fails exclusive lock; no claim of distributed fencing. |

## Implementation dependencies

Implement C.14-B additive schema → isolated PostgreSQL schema validation → C.14-C single-process locking, fail-closed barrier and pre-multipart admission → C.14-D staging/prepare/finalize behind a disabled-by-default feature gate → C.15 delete, retention and all Media writers → C.16 recovery and accounting → C.17 Linux crash/concurrency/servlet integration tests → read-only VPS preflight and separately authorized rollout. No partial implementation should be represented as crash-safe or activated in production. This review does not grant permission to deploy. Six C.14-A documents are design only; no tests, migrations or deployment were executed for this review.
