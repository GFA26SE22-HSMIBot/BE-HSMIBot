# PR1-C.14-C.1 — Durable upload integration progress

**Status: INCOMPLETE.** Robot upload is still the legacy `MediaUploadService.uploadLocked` → `MediaStorage.store` path inside a transaction. The admission filter checks the gateway credential and concurrent-request semaphore, but does not create a durable RECEIVING operation or reserve spool quota. V58 quota accounts are not automatically provisioned, and no upload recovery worker/readiness barrier is connected. This review does not establish end-to-end durability or production readiness.

## Implemented slice

`MediaUploadFinalizer.publishAndFinalize` already performs conditional PREPARED preflight, no-replace publication, canonical inspection and conditional DB/accounting finalize. It now tries staging cleanup only after `TransactionTemplate.execute` reports a successful finalization commit, while still holding the Media mutex. A false result, publish exception, finalize exception or uncertain commit acknowledgement does not trigger cleanup. A cleanup exception after a successful commit is logged and the already committed result remains successful; the staging entry may already have been removed before an fsync failure, and no automatic retry worker is claimed.

## Tests executed

* `MediaUploadFinalizerCleanupTest`: 5 passed, 0 failed/skipped. Uses H2 transaction manager and mocked storage/transitions; the lost commit acknowledgement is simulated after an actual H2 commit, not a PostgreSQL/server crash.
* `LocalMediaStorageTest`: 14 passed, 0 failed/skipped in the earlier selected run; filesystem tests do not establish end-to-end DB recovery.

## Work still required

Authenticate and resolve Robot/Media before multipart parsing, create and commit fenced RECEIVING and quota reservation; provide safe spool accounting and reservation release/reconstruction; adapt actual Robot upload to stage, PREPARED, publish and finalize; implement idempotent duplicate and unknown-outcome paths; reconcile RECEIVING/PREPARED/FINALIZED on startup and periodically; guarantee spool cleanup/accounting before releasing reservations; and run real Linux/PostgreSQL process-kill and restart tests at each boundary. A new retry must not overwrite an object or supersede an unresolved operation. Do not deploy or move to delete journal based on this slice.
