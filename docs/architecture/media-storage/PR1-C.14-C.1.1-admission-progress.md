# PR1-C.14-C.1.1 — Admission progress

**INCOMPLETE — not connected to HTTP upload.** `MediaUploadAdmission` is a standalone transaction foundation; the filter still does not call it and does not create a request attribute. Existing Robot upload remains the legacy implementation. Do not deploy this as durable admission.

The admission service takes the existing Media mutex before opening a transaction, locks Media, validates Robot/House association, rejects unresolved V56/V57 or V58 operations, allocates operation/attempt/staging UUIDs and a monotonically increasing per-Media generation, inserts V58 `RECEIVING`, and reserves conservative spool and stage bytes in the configured existing quota account in the same transaction. An unavailable account or quota causes rollback. It does not authenticate the gateway itself; its caller must do that first. It is not a recovery worker, and has no abort/release protocol for a request whose multipart processing fails.

The filter's gateway credential check now takes servlet context path into account. This is not proof for an untrusted proxy prefix or all real servlet mappings; deployment must configure trusted proxy stripping/forwarding and an embedded-container test must prove ordering. Do not use untrusted forwarded headers to infer request identity.

## Evidence

Two isolated PostgreSQL tests passed: committed RECEIVING plus reserved quota, wrong Robot rejection, insufficient-quota rollback, duplicate request and two concurrent admissions for the same Media. They invoke the admission service directly; they do **not** exercise a real servlet container or multipart parser. No staging or production database is touched by admission. Filter tests are reported separately.

## Required before wiring

The controller/upload service must consume and fence the internal attempt, not call the legacy `store` path after an admission operation has been committed. Define safe handling for malformed/oversize multipart, disconnects, duplicate retries, quota and spool cleanup, unknown commits and stale RECEIVING recovery. Add physical free-space checks and account initialization/reconciliation for existing objects; V58 deliberately creates no quota account. Test a real embedded server, context path/trusted proxy behavior, actual multipart timing and independent DB visibility, and failure/crash recovery. Until then do not claim C.1.1 PASS or enable production admission.
