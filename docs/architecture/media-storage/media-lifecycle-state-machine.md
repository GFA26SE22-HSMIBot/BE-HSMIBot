# C.14-A — Media lifecycle state machine

**C.14-A.2 design contract; not implemented.** Scope: one Backend process holding the exclusive root filesystem lock, VPS filesystem for bytes, PostgreSQL for metadata and intent. No Supabase Storage reads/backfill. Historical provider NULL is preserved, not inferred. This protocol supersedes earlier separate-publisher proposals for this scope; prior documents are historical.

## State and invariants

Media status describes business visibility; operation status describes one attempt. Neither proves the other without the stated commit and filesystem evidence. Existing Media statuses remain `PENDING`, `UPLOADING`, `AVAILABLE`, `FAILED`, `MISSING`, `DELETED`. Proposed operation types `UPLOAD`/`DELETE` and states below require additive schema changes; V56/V57 do not yet implement this full model.

| Operation | State | Evidence/allowed transition |
|---|---|---|
| Upload | `RECEIVING` | Committed before multipart parsing, server token/generation and object key, no asserted size/hash. → `PREPARED` after durable staging verification; → `ABORTED` only after actor has stopped and no publish was possible; → `CONFLICT` on ambiguity. |
| Upload | `PREPARED` | Actual size, MIME, SHA-256, staging identity committed after file and staging-directory fsync. → `FINALIZED` only with verified canonical publication and Media update in same DB transaction; mismatch/unknown → `CONFLICT`. |
| Upload | `FINALIZED` | Media `AVAILABLE`, provider LOCAL_VPS, matching size/hash and key committed atomically. Cleanup staging separately. |
| Delete | `DELETE_PREPARED` | Authorized, Media locked and eligibility checked; immutable generation, canonical identity/hash and delete intent committed. → `DELETE_EFFECT_CONFIRMED` only on durable receipt; uncertain → `CONFLICT`. |
| Delete | `DELETE_EFFECT_CONFIRMED` | Durable unlink receipt verified, accounting pending; blocks takeover. → `FINALIZED` with DB accounting atomically applied. |
| Delete | `FINALIZED` | Delete receipt, Media `DELETED` and quota accounting committed together. Metadata retained. |
| Either | `ABORTED`, `CONFLICT` | `ABORTED` is terminal; `CONFLICT` is unresolved and retains evidence and quota pending reviewed repair. A new attempt requires verified old operation resolution, never timeout alone. |

Never set AVAILABLE without confirmed canonical object and matching evidence; never treat a failed/unknown DB commit as proof that it did not commit. Never create a new attempt from `CONFLICT` automatically. Use one stable server-generated canonical object key per Media ID, including retries, as required by the approved single-VPS plan. A later attempt may use that key only after the previous operation is proven unable to publish or has been fully resolved; a retry of published bytes must match recorded size and hash. New schema and exact retention of operation history require review; don't change V56/V57 already applied elsewhere.

## Upload and recovery

Admission transaction locks Media then operation, validates robot/House association and creates `RECEIVING`; quota is admitted before servlet parsing. Stream to token-named staging; verify actual size and SHA-256; fsync file then staging parent. Commit `PREPARED` with same attempt while Media and operation are locked. Under per-Media operation mutex publish hard link no-replace and fsync destination parent. Finalize atomically in DB after checking identity and token. Cleanup staging only after a known successful commit; cleanup is retryable and does not change metadata or logical accounting.

Startup takes exclusive filesystem lock, verifies mount, reconstructs accounting and reconciles before admission; failed DB/mount/recovery keeps readiness closed. C.14-C must keep the new upload path closed while recovery is not implemented, unless a complete DB-backed check under the exclusive lock establishes there are no unresolved operations and the relevant recovery requirements are implemented. On restart a `RECEIVING` attempt has no verified evidence: after proving prior process is gone, prevent publish, safely abort and clean only its staging/spool, unless a canonical object exists, in which case preserve and flag conflict. For `PREPARED`, matching canonical can be finalized; absent canonical plus verified staging can be published then finalized. Mismatch, missing both, or inability to verify is conflict. `FINALIZED` with missing/mismatched canonical is alert and `MISSING` only after verified absence under mount identity; never auto-delete history. Recovery is idempotent; DB outage keeps files/reservations intact.

## Delete and retention

Explicit delete and retention share DELETE protocol. Retention rechecks its existing expiry, origin, pin, workflow and authorization rules under Media lock at delete preparation; a pin/delete race is serialized by the operation mutex and DB locks. During pending delete no new download admission or upload for that generation. Physical unlink and durable evidence precede finalization. No automatic marking successful solely because a file is absent. See delete design for the ambiguous unlink crash window.

## C.14-A.2 schema contract

Use a **new additive migration after V57**, never rewrite V56/V57. `media_storage_operation` is the authoritative new ledger; retain `media_upload_intent` unchanged as legacy evidence, not a second writable state machine. Before enabling, under the startup barrier inspect every V56/V57 intent: no rows permits activation; otherwise preserve, classify/reconcile using matching bytes and metadata, or keep blocked for operator review. Never silently copy, delete or mark legacy rows successful. Scope does not authorize checking or migrating production.

| Field | Contract |
|---|---|
| `operation_id` UUID PK | Server-generated, immutable idempotency identity. |
| `media_id` bigint FK, `generation` bigint > 0 | Unique `(media_id,generation)`; allocate `max(generation)+1` while Media is locked, reject overflow. |
| `attempt_token` UUID unique, `operation_type` | Server-generated immutable; type `UPLOAD` or `DELETE`. |
| `object_key` varchar(512), `staging_token` UUID | Stable server-generated key per Media; staging token required only for upload, unique when non-null. |
| `status`, `accounting_status` | Status below; accounting `PENDING` or `APPLIED`. `APPLIED` only with `FINALIZED`. |
| `expected_size`, `expected_sha256`, `content_type` | Nullable in RECEIVING; all required/validated for PREPARED and FINALIZED upload. Delete uses verified pre-delete size/hash. SHA-256 lowercase 64 hex, size nonnegative. |
| `device_id`, `inode`, `mount_identity`, `journal_generation`, `journal_sequence`, `receipt_sha256` | Delete pre-identity and receipt references; generation/sequence nonnegative; no arbitrary absolute path. Require valid evidence for confirmed delete/finalization. |
| `created_at`, `updated_at`, `completed_at`, `accounting_applied_at` | UTC timestamps; `completed_at` required for FINALIZED and ABORTED, `accounting_applied_at` required exactly for APPLIED; reject impossible combinations. |

`media_quota_account`: single explicitly configured account ID, `max_bytes`, `published_bytes`, `reserved_bytes`, `updated_at`; nonnegative with `published_bytes + reserved_bytes <= max_bytes`. Logical counters are not a filesystem hard limit. `media_quota_reservation`: one row per operation FK/unique, nonnegative spool/staging reservations, state `HELD` or `RELEASED` and timestamps; changing account counters and reservation state is one DB transaction. Physical free blocks/inodes are independent. For spool/staging accounting and conservative reconstruction see quota document; no column is used to silently reclaim an unknown effect.

Database partial unique index on `media_id` for statuses `RECEIVING`, `PREPARED`, `DELETE_PREPARED`, `DELETE_EFFECT_CONFIRMED`, `CONFLICT` enforces one unresolved operation per Media. `CONFLICT` blocks new attempts until an audited resolution moves it to an appropriate terminal state. Index `(status,updated_at,operation_id)` for reconciliation; avoid duplicating existing unique indexes. Exact PostgreSQL migration and entity mapping are implementation tasks; DB CHECK/FK/unique constraints enforce representable combinations, while filesystem identity, authorization, legal transition and durability require application enforcement.

## Conditional transitions

All transitions acquire per-Media operation mutex, then transaction locks Media → operation → quota rows. For an existing operation, each conditional update includes `operation_id`, `media_id`, `generation`, `attempt_token`, type, expected current status and relevant Media status; exactly one updated row is required, otherwise rollback/conflict. Never accept a client-provided token. Starting an operation locks Media, checks no unresolved operation, allocates generation and inserts operation and reservation atomically; unique-index conflicts are reread and mapped deterministically to active/conflicting operation, not blind retry. A retry of the same operation token returns its existing result only after immutable fields/evidence match.

* `UPLOAD RECEIVING → PREPARED`: verified staged size/hash, file and staging directory fsynced; Media not DELETED; commit before publish.
* `UPLOAD PREPARED → FINALIZED/APPLIED`: verified canonical no-replace publication, matching evidence; Media AVAILABLE, LOCAL_VPS/hash/size and accounting update in the **same** DB transaction. If commit response is unknown, query operation and reconcile, never repeat accounting blindly.
* `UPLOAD RECEIVING → ABORTED`: only after parser/writer is stopped, no publish can have occurred, no ambiguous canonical; release reservation in same transaction. `PREPARED` cannot abort just on timeout.
* `DELETE_PREPARED → DELETE_EFFECT_CONFIRMED/PENDING`: matching durable local DELETE_RESULT receipt; then `→ FINALIZED/APPLIED` commits Media DELETED, published quota decrement and receipt/accounting atomically. `DELETE_PREPARED`/confirmed/CONFLICT remain exclusive until resolved. If evidence is uncertain, `→ CONFLICT/PENDING` and retain quota.
* `CONFLICT → ABORTED` or `→ FINALIZED/APPLIED` requires a separately authorized audited repair with positive evidence; ordinary worker never chooses based on elapsed time or absence. Terminal transitions cannot be reopened. Existing media history is retained.
