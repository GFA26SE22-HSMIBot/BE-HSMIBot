# Guarded media mutation trust model

Status: **architecture proposal only — not implemented or production-approved**

Compatibility target: PostgreSQL 16
Data-ownership rule: preserve every existing `account.account_id`, House membership, Media association, and other business relationship.

## Decision and security boundary

The Backend process is treated as compromised for this design. It is not a trusted identity issuer, authorization authority, storage verifier, receipt issuer, or canonical-file reader/writer.

| Component | Trust and responsibility | Must not have |
|---|---|---|
| Keycloak, independently deployed | OIDC identity provider for all supported login methods; owns OIDC signing keys and user credentials. | Backend-hosted signing keys or Backend administrative credentials. |
| Capability Issuer, independently deployed | Validates Keycloak tokens, maps exact `(issuer, subject)` to the existing `account_id`, checks current account/House/Media authorization in PostgreSQL, and issues short-lived, scoped capabilities. | Canonical storage mount; broad business-table DML; authority based on email or Backend-supplied identity claims. |
| Storage Publisher/Verifier, independently deployed | Validates capabilities itself; accepts upload streams and download requests; exclusively owns staging/canonical filesystem access; verifies bytes; inserts the operation-bound receipt and invokes the guarded database transition. | Trust in Backend-provided `account_id`, SHA, size, MIME, object path, or authorization decisions. |
| PostgreSQL | Authoritative source for account status, ownership relations, quota, operation state, capability use, and receipt consumption. Guarded functions perform protocol transitions. | Runtime direct DML on storage ledgers, quota counters, capability/receipt records, or protected Media lifecycle fields. |
| Backend | Untrusted API/workflow process for this boundary. It may request capabilities and return metadata. | Canonical filesystem mount, storage signing keys, Keycloak admin credentials, receipt-issuer DB credentials, or direct guarded-ledger writes. |
| VPS root/database owner | Infrastructure/database administrators remain trusted. | They are not covered by the Backend-compromise guarantee. |

This design protects storage integrity and media authorization against a compromised Backend only after the Backend runtime role is reduced and all relevant operation and ownership mutations are enforced through the approved protocol. It does not claim resistance to compromise of Keycloak, Capability Issuer, Storage Publisher, PostgreSQL owner/superuser, or VPS root.

### Current implementation facts

- `JwtService` currently issues HS256 access JWTs using `JWT_SECRET` held by Backend. This is not an independent identity authority.
- Password authentication currently uses `BCryptPasswordEncoder(12)`. Email OTP is an email-verification flow, not evidence of a migrated MFA enrollment.
- Google identity links are stored by provider and provider subject in `account_identity`; login does not automatically link an existing account by matching email.
- `MediaUploadService.download` currently opens the local canonical object in Backend and returns its stream. `LocalMediaStorage` is instantiated in Backend and owns the staging/canonical paths.
- `MediaUploadAdmission`, operation transitions, and candidate grants still have direct-DML/ownership protocol gaps. The candidate grant profile is not production-approved.

Consequently, a sidecar receipt insert alone is insufficient. The design requires the storage boundary, identity/capability boundary, guarded database transitions, and direct-download path to move together. No existing writer is switched by this document.

## Identity migration without ownership changes

1. Provision an independent Keycloak instance and its own durable database, backups, recovery procedure, HTTPS endpoint, private admin network, and restricted network policy. Pin OIDC issuer, audience/client, redirect URIs, and algorithms explicitly.
2. Keep `account_id` as the immutable business principal. Add an identity mapping keyed by exact `(issuer, subject)` and referencing the existing account row. Enforce uniqueness for `(issuer, subject)` and prohibit updates to the mapping after activation except through an audited, explicitly authorized repair path.
3. Never match or merge accounts automatically by email. A missing, conflicting, or unverified mapping fails closed; it must not delete an account or reassign a House or Media.
4. Inventory password-hash formats without exposing hash contents. Verify Keycloak import/verification compatibility against the existing BCrypt cost-12 hashes in a disposable environment. If byte-for-byte compatible verification and safe rehash-on-login cannot be proven, require a secure password-reset flow rather than weakening the password algorithm.
5. Link existing Google identities only after a user proves control of the Google identity and the existing HSMIBot account. Match the exact verified Google subject already recorded in `account_identity`; email equality alone is not proof.
6. Do not copy pending email-verification OTPs as MFA credentials. Expire them at cutover. Re-establish any required OTP/MFA enrollment and recovery with Keycloak's supported secure enrollment and recovery flow. Preserve `account_id` and all business rows.
7. Keep legacy login only during a time-bounded transition. Define the cohort, audit, token expiry, account recovery, and cutover date before enabling OIDC. Existing Backend-issued tokens must not authorize verifier operations after cutover.

## Capability and verifier protocol

The Backend does not submit trusted identity claims or storage evidence. Clients obtain scoped, short-lived capabilities from the independent Capability Issuer using a Keycloak OIDC token.

Every OIDC validation checks the pinned issuer and audience, signature/allowed algorithm, `kid` from the trusted JWKS, `exp`, `nbf`, `iat`, and required authentication/session claims. The issuer resolves `(iss, sub)` through the immutable mapping; a request-supplied account ID is ignored. The issuer independently reads current account status and the relevant House/Media relationship from PostgreSQL.

Capabilities are signed by a key held only by the Capability Issuer and contain at least:

- issuer, verifier audience, subject, and mapped `account_id`;
- one action (`media-upload` or `media-download`);
- exact Media ID and, for upload, operation ID, generation, and attempt token;
- a cryptographically random `jti`/nonce, `iat`, and short `exp`;
- upload byte limit and allowed content policy, or download response constraints.

The Capability Issuer persists one-time capability state using its separate database identity. The Storage Publisher validates the signature and claims independently against the Issuer's pinned key set, then checks the unconsumed database grant and current operation/ownership state. It does not trust a capability copied from Backend metadata, a Backend-selected account ID, or a stale authorization snapshot. Capabilities are audience-bound, single-use for upload publication, short-lived, and revocable by `jti`; key rotation supports a bounded overlap, while emergency revocation denies outstanding grants.

### Upload and receipt issuance

1. The Capability Issuer authorizes the authenticated subject against current account/House/Media state and creates an operation and one-time capability through a guarded database function. Backend SQL cannot insert or rewrite the operation, reservation, expected hash, or quota values.
2. The client sends bytes directly to the Storage Publisher using the scoped capability. Backend does not proxy the body and has no canonical or staging mount.
3. The Publisher reads operation identity and constraints from PostgreSQL, streams into an exclusively owned staging directory, enforces actual byte limits, and calculates SHA-256 from the bytes written. It uses no-follow/exclusive file creation and validates regular-file type, path containment, and configured filesystem/device constraints.
4. Before publication, the Publisher flushes the file and staging-directory entry. A guarded `prepare` transition can record only the verifier-measured size/hash/content type and bind them to the operation/generation/attempt. Backend cannot supply or update these values directly.
5. The Publisher creates the canonical object with no-replace semantics, flushes the canonical directory, then reopens the canonical path without following symlinks. It hashes the bytes read from the canonical object and checks size, SHA-256, content type policy, operation identity, and expected stage evidence. A mismatch fails closed and never produces an AVAILABLE Media row.
6. In one PostgreSQL transaction, the Publisher uses its dedicated verifier login to insert an immutable receipt and invokes the guarded finalization function. The receipt binds operation ID, Media ID, generation, attempt token, canonical object key, measured size, SHA-256, content type, and filesystem identity/evidence. The database records the authenticated issuer identity and database-generated issuance time; callers cannot set either.
7. The finalization function verifies the receipt issuer, exact operation binding and state, quota/reservation predicates, and one-time consumption. It atomically updates quota, reservation, Media, and operation. It does not trust a hash, timestamp, or state asserted by Backend.
8. The Publisher commits the transaction before cleaning staging. Cleanup is idempotent and recoverable; it never deletes the canonical object as compensation for an ambiguous DB result.

Receipt authenticity comes from the isolated PostgreSQL login that alone may insert receipt rows, protected by restricted network access and a dedicated credential unavailable to Backend. The database function trusts that role, not the receipt fields merely because they are present. The verifier login cannot update ownership, quota, or operation state directly; it can insert a receipt and execute narrowly scoped guarded functions only.

Replay resistance combines the unique `(operation_id, generation, attempt_token)` binding, a one-time capability `jti`, operation-state validation, an immutable receipt row, and receipt consumption within the finalization transaction. Repeating an already committed finalization is an idempotent read of the matching FINALIZED result and must not apply quota twice. A receipt for an expired, aborted, conflicted, different-generation, or different-attempt operation cannot finalize another operation.

PostgreSQL 16 migration must use a supported, explicitly provisioned schema and safe object ownership. No crypto extension is required for receipt authenticity if database role separation is correctly enforced; OIDC/capability signatures are verified by the independent services. Any later choice to verify signatures in PostgreSQL requires a separate extension availability, ACL, schema qualification, and PG16 compatibility test.

### Download without Backend file access

The user obtains a short-lived `media-download` capability from the independent Issuer. The Storage Publisher validates it and current authorization, then streams the canonical object directly to the client over HTTPS. The download path must not issue an unscoped permanent URL, expose filesystem paths, redirect to an untrusted host, or accept `account_id`/object key from Backend. The Backend may request metadata but never reads or proxies canonical bytes. Range requests, cache headers, CORS, content disposition, and revocation behavior must be explicitly tested.

### Canonical deletion and retention — protocol required, not implemented

An upload receipt does not authorize or prove canonical deletion. API deletion, retention expiry, and recovery cleanup must use a separate operation-bound protocol. The following is a design candidate; it is not an approved schema or an implemented application contract.

1. **Authorize and tombstone:** A user delete request is authorized by the independent Capability Issuer against current identity, account status, and Media ownership. Retention uses a separately scoped service identity and explicit retention policy. Through a guarded DB transition, create a unique delete operation bound to the exact Media ID, canonical key, expected upload receipt/version, and request idempotency key. Mark the Media as deletion-pending (conceptual state) so new upload admission and new download capabilities fail closed. Keep committed quota charged.
2. **Serialize reads and writes:** The delete transition must use the same cross-process/database serialization contract as upload admission, finalization, ownership mutation, and download lease acquisition. Stop issuing new download grants before unlink. Existing streams must either hold an exclusive protocol lease that deletion waits out or be forcibly terminated before their lease expires; deleting under an untracked active stream is not allowed. The exact lock/lease and transaction design remains a G1 blocker.
3. **Verify the expected storage:** The Publisher checks that the configured canonical root is the expected mounted filesystem, resolves the exact object beneath that root without following symlinks, and confirms a regular file. When present, compare its size and SHA-256 with the immutable successful-upload evidence. A wrong object, unexpected filesystem/device identity, symlink, or changed object identity becomes a conflict; do not unlink it or release quota.
4. **Unlink idempotently:** Only the Publisher may unlink the canonical object. For a present matching object, unlink the exact no-follow path and fsync its parent directory. On retry, absence is success only after confirming the expected mount/root identity and exact parent path; never interpret an absent mount as a successful deletion. Do not remove DB ownership rows or recursively clean storage.
5. **Issue deletion evidence:** After verifying absence on the expected filesystem and syncing the parent directory, the Publisher inserts an immutable deletion receipt using its isolated DB principal. Bind the receipt to the delete operation, Media ID, prior upload receipt/version, canonical key, prior size/SHA-256 and file identity when available, verified filesystem/root identity, post-unlink absence, and verifier-generated time. Receipt insertion is not a substitute for the Publisher's independent filesystem check.
6. **Finalize once:** In one PostgreSQL transaction, a guarded function validates the authorized delete operation, Publisher identity, matching receipt, tombstone state, and one-time receipt consumption. It marks Media deleted, completes the delete operation, and releases exactly the committed quota amount once. A repeated finalize returns the already-completed result without a second decrement. Preserve the operation, receipt, and Media audit metadata.
7. **Recover conservatively:** If the process crashes after tombstone commit but before unlink, keep bytes and quota; retry the same operation. If it crashes after unlink but before receipt/finalization, retain the tombstone and quota; after re-verifying the expected filesystem and absence, issue matching evidence and finalize. If unlink fails or evidence disagrees, leave the operation unresolved/conflicted and retain quota. If DB commit outcome is ambiguous, query operation state before retrying; never restore or delete the canonical object as compensation.

Required disposable tests include delete-versus-download in both orders, delete-versus-upload/admission, duplicate requests, repeated unlink/finalize, retention and explicit-delete paths, filesystem unmounted/wrong-volume cases, symlink/replacement races, mismatched bytes, failure before and after unlink/fsync/receipt/DB commit, restart reconciliation, and exact single quota release. Until these pass with real Publisher and runtime roles, canonical deletion is not covered by the trust model.

## Filesystem/database crash and recovery protocol

Filesystem publication and PostgreSQL commit are not one atomic transaction. Recovery treats the canonical filesystem and DB ledger as separate evidence; it never infers success from only one side.

| Failure point | Required durable state and recovery |
|---|---|
| Before staging is complete | No PREPARED operation or receipt. Retain the reservation until the verifier can prove the writer stopped; clean partial staging only through a bounded, operation-aware cleanup job. |
| Staging flushed, before PREPARED commit | Keep the staging entry and unresolved operation evidence. Revalidate exact operation and stage bytes before continuing; otherwise mark conflict and retain quota. |
| PREPARED committed, before canonical link | Keep staging and reservation. Retry may publish only after rechecking the operation and stage bytes. |
| Canonical link created, before canonical directory flush | No receipt and no AVAILABLE metadata. Recovery checks the canonical object and re-flushes the directory before proceeding; matching bytes alone are not prior durability proof. |
| Canonical directory flushed and read-back verified, before receipt/finalization transaction | Canonical object may exist while DB remains PREPARED. Recovery reopens and hashes the canonical object and issues a new operation-bound receipt; it does not publish a second object or delete the canonical object. |
| Receipt insert/function call/commit fails | Receipt insertion and finalization roll back together. The canonical object and PREPARED operation remain. Retry re-verifies canonical bytes and starts a new DB transaction. A natural `40P01` is retried only after complete rollback, with bounded retries and no filesystem replay beyond idempotent verification. |
| DB commit succeeds but response is lost | Query operation state. Return the matching FINALIZED result without reapplying quota or reissuing a different operation. |
| DB commit succeeds, staging cleanup fails | Keep canonical object and FINALIZED state. Record/observe cleanup failure and retry staging cleanup later; do not roll back Media or quota. |
| Canonical object absent, mismatched, unsafe, or identity changed | Fail closed. Do not create a receipt, mark AVAILABLE, release quota, or delete ambiguous evidence. Escalate to a controlled conflict/reconciliation path. |

Recovery workers run only in the trusted Storage Publisher boundary. They independently verify current DB operation state and actual canonical/staging bytes. They do not accept a Backend claim that a publish or cleanup succeeded.

## Database permissions and lock-order gates

- Preserve the adversarial and candidate grant profiles as unchanged comparison baselines.
- Create separate PostgreSQL principals for schema migration, Backend runtime, Capability Issuer, and Storage Publisher. No service is table owner or superuser.
- Revoke Backend direct INSERT/UPDATE on operation/reservation/quota and protected Media lifecycle columns before enabling guarded transitions. Do not broaden runtime grants to make the prototype work.
- Give Capability Issuer only the read access and guarded-function execution needed to validate identity/authorization and create scoped grants/operations. Give Storage Publisher only read access needed to revalidate operations, receipt INSERT, and execute its specific transitions. Neither identity service gets broad table DML.
- Keep House trigger functions non-public; grant no sequence privilege unless an isolated test proves it is required.
- Treat the shared Media/ownership locking protocol as a separate prerequisite. The current `MediaOperationLock` is JVM-local; the tested source inventory still has unclosed Scheduler, MQTT, House/Robot/Mission, mapping, quota, cleanup, and FK/trigger edges. The receipt service must not be used to claim E/G closed.
- A database function's `SECURITY DEFINER` owner must be a non-login least-privilege role; pin `search_path`, schema-qualify every object, avoid `pg_temp` resolution, validate all identifiers/state/ownership internally, and revoke PUBLIC execution.

## Rollout, rollback, and data preservation

1. **Inventory and backup:** snapshot schema/grants and account/identity counts; backup Keycloak and its independent DB; verify PostgreSQL 16 restore and application DB restore. No ownership rows are rewritten in place.
2. **Provision dark:** deploy Keycloak, Capability Issuer, and Publisher independently with no canonical volume on Backend. Create roles/tables/functions with no Backend grants and keep all new routes disabled. Do not change production mounts or database before a separately reviewed migration.
3. **Identity rehearsal:** in disposable PostgreSQL/Keycloak, test immutable identity mappings, BCrypt migration compatibility, password reset, explicit Google linking, OTP/MFA re-enrollment, duplicate emails, inactive accounts, and unknown identities. Reconcile all mappings before any cutover.
4. **Protocol rehearsal:** test capability issuance, independent OIDC/signature validation by Issuer and Publisher, authorization changes, token expiry/revocation/key rotation, direct-DML denials, receipt issuance/consumption, and all crash windows.
5. **Shadow validation:** compare authorization outcomes and Media metadata without serving or mutating production files. Differences stop rollout.
6. **Controlled cutover:** enable only after G, ownership protocol, grants, recovery, deployment hardening, and end-to-end gates pass. Keep legacy auth only for the declared transition period; legacy Backend JWTs never authorize verifier actions.
7. **Rollback:** first disable capability issuance and verifier mutations, revoke outstanding capability `jti`s, and freeze new media operations. Restore a previously validated Keycloak/Issuer/Publisher release and database backup or roll forward. Do not restore broad Backend ledger privileges, mount canonical storage into Backend, delete files, or reassign ownership as a rollback shortcut. A legacy Backend release without the verifier cannot serve canonical Media; service recovery must use the previous trusted verifier-compatible release.

## Required disposable acceptance tests

No test in this list has been run as part of this architecture-only change.

### Identity and authorization

- Preserve all `account_id` values and compare counts/ownership links before and after mapping import.
- Reject duplicate `(iss, sub)`, unknown issuer, unknown subject, mismatched audience, invalid signature/algorithm, expired/not-yet-valid token, revoked `jti`, and replayed capability.
- Verify email equality never merges identities; verify exact Google subject linking requires current-account reauthentication and Google proof.
- Exercise password-hash compatibility against actual supported format/cost without logging hashes; test reset for incompatible hashes.
- Test OTP/MFA enrollment and recovery, account inactive/suspended behavior, identity collision remediation, and Keycloak key rotation/outage/restore.

### Backend compromise and database enforcement

- Simulate a Backend process with only the Backend role and no storage mount, Keycloak admin credential, capability-signing key, or verifier DB credential.
- Prove it cannot create authorization grants, insert/alter receipts, directly update operation/reservation/quota/protected Media fields, mark Media AVAILABLE, consume someone else's capability, or read canonical bytes.
- Prove changing Backend-supplied `account_id`, Media ID, object key, SHA, size, MIME, operation state, JWT claims, or database session variables cannot expand authority.
- Verify Capability Issuer and Publisher independently reject forged, replayed, expired, wrong-audience, wrong-operation, wrong-generation, wrong-attempt, and revoked tokens.
- Verify receipt INSERT is accepted only from the dedicated Publisher login and that verifier role cannot directly update quotas, ownership, or operation state.

### Filesystem truth and crash recovery

- Use only a disposable Linux lab filesystem. Record mount type, source, device IDs, owner/mode, and inode evidence.
- Upload deterministic fixture bytes; independently hash the source, staged file, and canonical file and assert exact SHA-256 and size equality.
- Test truncated/oversized streams, wrong content type, symlink/path traversal, replacement races, pre-existing matching/mismatching canonical objects, hard-link publication, cross-device staging, disk-full, inode exhaustion, and fsync errors.
- Inject failures after staging, PREPARED commit, canonical link, directory fsync, canonical read-back, receipt insert, finalization statement, DB commit, and staging cleanup. Verify the table above, no duplicate objects/quota, and recovery after verifier process restart.
- Include a separately constructed `40P01` rollback test and report it distinctly from naturally observed deadlock. Verify retry starts a new transaction only after rollback completes.

### Downloads and operations

- Verify direct client-to-Publisher download with valid and invalid capabilities, membership revocation, expired/replayed token, range requests, content headers, CORS, and no redirect/path leak.
- Confirm packet/application-level evidence that Backend never receives canonical file bytes and container inspection confirms Backend has no media mount or verifier secret.
- Verify Keycloak, Publisher, Capability Issuer, PostgreSQL, and storage restore from backups in a disposable environment.

## Prioritized implementation roadmap

The sequence below turns the trust-model decision into gated work. These are future tasks; none is evidence that the implementation exists. Keep all prototypes and destructive/fault-injection tests in isolated environments, and do not enable production behavior until the final gate passes.

| Priority | Work item | Depends on | Completion evidence |
|---|---|---|---|
| 1 | Review and finalize this trust-model ADR. Resolve authority boundaries among identity, capability issuance, storage verification, database ownership, and business authorization. | None | Security/design review finds no unresolved trust ambiguity; threat model, principals, key custody, ownership rules, and failure behavior are approved. |
| 2 | Design the Keycloak migration. Map exact `(issuer, subject)` identities to existing accounts without changing `account_id`, House membership, Media ownership, or other business relationships. | 1 | Migration and rollback design; disposable import proves mapping uniqueness, no email-based auto-linking, password compatibility/reset path, explicit Google linking, and OTP/MFA re-enrollment. |
| 3 | Prototype Keycloak and the independent Capability Issuer. | 1, 2 | In a disposable environment, Backend cannot mint a valid capability; the issuer validates OIDC independently, resolves current authorization, and rejects forged, expired, wrong-audience, revoked, or replayed capabilities. |
| 4 | Deploy a Storage Publisher on a separate VM or equivalent isolated host. | 1, 3 | Publisher alone has the media volume and signing/verification material it needs; Backend has no media mount or signing key. Publisher validates capabilities independently and proves canonical bytes by read-back hashing. |
| 5 | Implement and test receipt verification in PostgreSQL. | 1, 3, 4 | PostgreSQL accepts only the dedicated Publisher receipt principal; receipts are immutable, operation-bound, one-time consumable, and cannot be forged or replayed by Backend. Guarded finalization is atomic and least-privilege. |
| 6 | Migrate every Java media writer to the approved guarded protocol. | 5 and a separately approved lock/ownership protocol | Inventory demonstrates no Java writer can bypass operation, ownership, reservation, quota, or lifecycle checks; adversarial direct-DML tests pass for each relevant runtime role. |
| 7 | Migrate media downloads to the Publisher. | 3, 4 | Publisher rechecks authorization and streams directly to the client; Backend cannot read/proxy canonical bytes or bypass download policy. |
| 8 | Complete crash recovery and reconciliation. | 4, 5, 6, 7 | Fault injection covers each filesystem/DB boundary; retry, duplicate request, disk/inode failure, process restart, and ambiguous commit do not lose data, double-publish, or misaccount quota. |
| 9 | Run adversarial tests and independent review. | 1–8 | Independent reviewers verify the trust boundaries, direct-SQL enforcement, identity preservation, recovery evidence, and no production side effects. P0.3 closure criteria are explicitly met; unresolved findings block release. |

Do not treat a later item as permission to skip an earlier gate. In particular, receipt verification is not sufficient while Backend retains a storage mount or a direct writer path, and moving writers is blocked until the lock/ownership protocol is independently approved.

## Release gates

These gates are sequential. Passing a gate authorizes only the next isolated phase; it is not approval for production deployment.

1. **Architecture gate:** Complete review of the trust boundaries and ownership/locking protocol before changing the application schema. Resolve who may authenticate users, authorize media actions, issue capabilities and receipts, mutate ownership/quota state, and access canonical bytes. Any unresolved ownership or lock-order path blocks schema changes.
2. **Integration gate:** Demonstrate Keycloak, Capability Issuer, and Storage Publisher operate independently in a disposable environment. Prove Backend cannot mint valid capabilities, access signing keys, mount media, issue receipts, or bypass authorization; preserve and verify all existing `account_id` and ownership relationships.
3. **Production gate:** All writers, downloads, cleanup, and recovery use the approved protocol. Required adversarial and crash-recovery tests pass, direct-DML enforcement is verified, and an independent review has no unresolved blocking findings. Only then may a separately reviewed production rollout be considered.

Failure or missing evidence at any gate means **BLOCKED**; do not infer a pass from design documentation or a prototype.

## G1 review disposition — 2026-11-06

**Decision: G1 BLOCKED; this ADR is not approved as the basis for schema changes or G2.** The independent identity/capability/storage trust boundaries and preservation of existing `account_id` and ownership relationships are accepted as design direction, but the ownership protocol and filesystem deletion lifecycle are not resolved enough to approve the end-to-end authority model.

| Finding | Evidence and why it blocks approval | Required closure evidence |
|---|---|---|
| Ownership and lock protocol is still a candidate, not an approved contract. | `P0.3-ownership-lock-implementation-sequence.md` labels Step 1 in progress and records a characterization where an ownership mutation and admission both commit under stale ownership. The Scheduler test now proves lock retention for one `processDue`/`REQUIRES_NEW` PATROL_ZONE flow under a UTC JVM, but does not prove deferred House triggers, FK locks, Media created in every workflow, direct SQL, or all ownership writers. A capability's authorization at issuance can therefore race with relationship changes unless a shared enforceable protocol defines the linearization point. | Approve one protocol that specifies transaction boundaries, lock acquisition/revalidation, capability/operation admission and finalization semantics, and handling of all relevant Java and SQL ownership writers. Validate it with actual PostgreSQL services, independent connections, blocking/wait evidence, and both race orders before application schema changes. |
| Canonical deletion and retention are outside the receipt/recovery protocol. | The upload receipt protects publication/finalization, while existing delete/retention paths unlink canonical content before database commit and the writer audit explicitly says durable delete receipt/accounting is unresolved. A candidate delete protocol is now documented below, but it has not been approved or tested. | Approve the operation-bound tombstone/delete authorization, idempotent unlink and retry semantics, quota/accounting behavior, crash reconciliation, and protection against concurrent download/upload. Test every failure point on disposable storage and PostgreSQL. |
| Runtime enforcement of the ownership-writer inventory is not proven and direct bypass is reproduced. | Operator-supplied authorized metadata identifies `postgres` on PostgreSQL 17.11 as the Backend login. It owns the Media and quota/operation tables, has effective direct DML, `BYPASSRLS`, `CREATEROLE`, and `CREATEDB`. The schema-only clone and non-superuser SQL probe committed an inconsistent operation/reservation/quota state. Moving media publication to a separate Publisher does not itself prevent a compromised Backend role from changing ownership relationships. | Reduce runtime permissions and separate object ownership; deny direct DML on protected ledger/accounting and ownership tables; remove `BYPASSRLS`, `CREATEROLE`, and `CREATEDB`. Re-test the proposed guarded functions, receipt trust, all required Java writers, and direct-SQL allow/deny behavior against the PG 17.11 clone. Include external writers or explicitly prohibit them. |

Until these findings close, do not start G2 schema/prototype work under the requested sequence. Read-only research and isolated characterization that does not alter application schema or production state may continue, but it does not count as G1 approval. No G2 or G3 work is claimed by this review.

### Evidence collected after the first review

Historical PostgreSQL 16.15 runs used dedicated loopback-only disposable containers; the latest runtime-role test used a PostgreSQL 17.11 clone restored from the operator-supplied schema-only dump. No connection to the source database was made by this task.

- The reproducible [g1-ownership-boundary-probe.py](../../../tools/prototypes/g1-ownership-boundary-probe.py) used two independent PostgreSQL sessions. `pg_blocking_pids` observed the admission waiter blocked by the ownership-writer transaction. After the writer committed, stale admission was rejected; in the reverse order, an unresolved operation blocked the ownership mutation. Direct `UPDATE` was denied to the synthetic writer role. This proves only that a transaction-level advisory boundary plus guarded procedures can express those two race outcomes; the probe roles/functions were synthetic and do not prove application writer integration, configured runtime grants, or a complete lock graph. Reproduction requires a dedicated PostgreSQL 16 Docker container and a disposable database prefixed `g1_`, for example `python tools/prototypes/g1-ownership-boundary-probe.py --container hsmibot-g1-pg16 --database g1_protocol_probe --confirm-disposable`.
- `PostgresMediaLifecycleConcurrencyTest` targeted `explicitDeleteRejectsUnresolvedUpload` and `parentDeleteWaitsForUncommittedForeignKeyThenRejectsCommittedReference`: **2 passed, 0 failed/errors/skipped**. These tests establish existing lifecycle/FK behavior only; they do not prove a deletion tombstone, receipt, filesystem recovery, or exact-once quota-release protocol.
- `PostgresMqttMediaPolicyIntegrationTest.ownershipMutationAfterAdmissionReadCurrentlyCommitsStaleReservation` ran and passed as a characterization of the existing unsafe outcome. It is not a safety pass.
- `PostgresMqttMediaPolicyIntegrationTest.processDueRetainsScheduleLockWhileRequiresNewRuns` passed on the disposable PostgreSQL 16.15 instance with `P03_LONG_LOCK_TIMEOUT=1` and `JAVA_TOOL_OPTIONS=-Duser.timezone=UTC`. It observed distinct outer/inner PostgreSQL PIDs, retained the Schedule lock during `REQUIRES_NEW`, and independent Schedule and House waiters blocked by expected PIDs via `pg_blocking_pids`; it also verified House/Mission/Media locks, the deferred House trigger, `TRIGGERED`, and no deadlock-count increase. A repeat under `Asia/Ho_Chi_Minh` with longer lab lock timeout failed before `processDue`: the new preflight assertion found that Hibernate `ScheduleRepository.lockDue` returned no due row, despite the JDBC predicate finding it due in the earlier run. Explicitly setting Hibernate JDBC timezone to UTC did not change this result. Temporary broad table/sequence grants needed only by the integration fixture were revoked and the lab login no longer has direct INSERT on `account`. The Hibernate/native-query binding or related query behavior remains unresolved; the UTC pass is not timezone-independent evidence or a production-readiness claim.
- The disposable `flyway_guarded_profile_test` database passed `runtime-role-audit-guarded-tests.sql` under the synthetic `hsmibot_runtime_login` role after applying the strict guarded profile. The SQL probes covered rollback, retry, duplicate finalization, missing/mismatched receipts, direct-DML denial, and temporary-relation shadowing. This is prototype evidence only: the role is synthetic, tests switched role inside a disposable administrator session, and no concurrent invocation was exercised. The receipt issuer can insert database receipt fields; neither the function nor these tests authenticate that issuer or verify the canonical filesystem object, so this is not trusted receipt evidence. The baseline candidate membership was restored after the run.
- The operator-supplied PostgreSQL 17.11 catalog export identified `postgres` as the Backend login. Its schema-only dump restored to loopback-only `hsmibot-g1-runtime-role-clone-faithful` on `127.0.0.1:55435/runtime_acl_clone`; the clone contains no application rows. The role was recreated with `rolsuper=false`, `rolinherit=true`, `rolcreaterole=true`, `rolcreatedb=true`, `rolcanlogin=true`, `rolreplication=false`, and `rolbypassrls=true`, the exported membership options, database ACL, and ownership of the restored app objects. In the exported public app schema there are 45 tables, 84 FKs, 13 non-internal triggers, no RLS-enabled tables or policies, and 17 functions with no SECURITY DEFINER definitions. The schema grants CREATE/USAGE on `public` to PUBLIC.
- `runtime-postgres-direct-dml-probe.sql` connected as `session_user=current_user=postgres` (not `SET ROLE`) to the faithful clone. Despite being a non-superuser, the login committed an `ABORTED/PENDING` operation and quota values of published=42/reserved=0 while the linked reservation stayed `HELD` with staging_bytes=100. It then directly changed the reservation and fabricated `AVAILABLE` Media metadata with an arbitrary object key and no trusted receipt. Row-local constraints passed; the cross-table/lifecycle state was inconsistent. The probe removed its synthetic rows. This is a confirmed direct-SQL bypass for the supplied runtime profile, not a production mutation.
- The schema dump did not include Flyway history rows or data, so exact migration checksums and runtime behavior of non-public schemas/external writers still need separate confirmation. The exported actual runtime ACL evidence is no longer synthetic, but effective enforcement remains unapproved because the role currently owns the protected objects and permits the reproduced bypass.

The source inventory covers Media API and legacy upload/download, durable admission/finalization, MQTT and mission cleanup, Face analysis, retention, Scheduler-triggered mission workflows, relevant FK declarations, and deferred House triggers. Effective runtime-role evidence now exists for the supplied public schema and role; external SQL paths, full non-public schemas, complete transitive trigger/cascade behavior, and every ownership writer remain unproven under adversarial tests.

The checked-out Backend's Java and version-controlled SQL writer inventory is now complete in [PR1-C.14-C.1.2-ownership-writer-audit.md](PR1-C.14-C.1.2-ownership-writer-audit.md). The operator-confirmed runtime principal is `postgres`; its current grants/ownership permit direct SQL to violate cross-table accounting invariants. This evidence identifies a remediation target, not a closed enforcement gate.

The G1 disposition remains **BLOCKED**. The actual runtime login is now identified, and the disposable clone proves its current role can directly commit invariant-breaking Media/ledger changes; this is a confirmed enforcement failure, not missing role evidence. The stale-ownership characterization, unresolved Asia-timezone Scheduler query failure, unimplemented canonical deletion/recovery protocol, incomplete all-writer proof, and absent independent second review also remain open. Remediate and close these gates before G2 or the G1 second review.

## Approval gate

This document defines an architecture candidate, not an implementation. The current Backend still has its HS256 identity authority and direct local-storage integration; the current receipt SQL prototype is not a trusted verifier and is not production-approved. Do not migrate users, create production roles/extensions, change mounts, enable routes, or deploy until the separate services, migration/rollback scripts, PostgreSQL 16 role/function tests, Linux filesystem fault tests, and an independent security review are complete.
