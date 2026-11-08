# M1 candidate runtime role profile

Updated 2026-11-07. This is a disposable PostgreSQL 17 candidate profile for M1, not an approved production migration.

## Candidate boundary

| Role | Candidate attributes and authority |
|---|---|
| `hsmibot_owner` | `NOLOGIN`, no elevated role attributes; owns `media`, `media_upload_intent`, `media_storage_operation`, `media_quota_reservation`, `media_quota_account`, and `media_media_id_seq`. |
| `hsmibot_migrator_login` | Login with `NOINHERIT`; can explicitly `SET ROLE hsmibot_owner` for controlled migrations. Must be kept separate from application runtime and used only through an approved migration path. |
| `hsmibot_runtime_login` | Login with no superuser, database/role creation, replication, or RLS-bypass attributes. It is not a member of `hsmibot_owner` or the migrator role. |
| `hsmibot_runtime_guarded` | `NOLOGIN` capability group inherited by runtime with `SET FALSE`; grants EXECUTE only on the current guarded-finalization prototype. |
| `hsmibot_storage_receipt_issuer` | `NOLOGIN` prototype issuer role, separated from runtime. Its current test fixture does not authenticate a Publisher or receipt. |

The runtime can read the protected Media/accounting tables but has no direct `INSERT`, `UPDATE`, `DELETE`, `TRUNCATE`, or sequence privilege. The candidate profile revokes `PUBLIC CREATE` on `public`, revokes `PUBLIC EXECUTE` on current public-schema functions, and sets default privileges for objects created by `hsmibot_owner`. Only specifically allowlisted guarded functions should be granted to the runtime capability group. Trigger functions are not granted to runtime; PostgreSQL invokes a trigger function as part of the triggering statement without requiring the caller to have direct EXECUTE on that function.

This is deliberately a restrictive prototype. It does not grant the broad application-table privileges current Java workflows may require. Existing direct Java writers are expected to fail until their mutation paths are migrated to completed guarded APIs and then tested again. Do not copy the candidate grant set into a deployment without first inventorying and validating every required reader/writer.

## Clone setup and test

Evidence was collected in container `hsmibot-g1-runtime-role-clone-faithful` (PostgreSQL 17.11, loopback port 55435). The candidate database `runtime_acl_m1_candidate` was copied from the schema-only `runtime_acl_clone`; it contains no application rows. The original baseline database and its `postgres` role were left unchanged.

On a dedicated, disposable PostgreSQL 17 cluster, create a candidate database from a verified schema-only clone, then copy `runtime-role-audit-m1-profile.sql` and `runtime-role-audit-strict-profiles.sql` into the same directory in the container. Run only against the database named in the guard:

```text
CREATE DATABASE runtime_acl_m1_candidate TEMPLATE runtime_acl_clone;
psql -X -U <clone-admin> -d runtime_acl_m1_candidate -v ON_ERROR_STOP=1 -v confirm_m1_clone=1 -f /tmp/m1-profile/runtime-role-audit-m1-profile.sql
psql -X -U <clone-admin> -d runtime_acl_m1_candidate -v ON_ERROR_STOP=1 -v confirm_m1_clone=1 -f /tmp/m1-profile/runtime-role-audit-m1-tests.sql
psql -X -U <clone-admin> -d runtime_acl_m1_candidate -v ON_ERROR_STOP=1 -v confirm_m1_clone=1 -f /tmp/m1-profile/runtime-role-audit-guarded-tests.sql
```

The profile script creates cluster-level roles and changes ownership/ACLs in that candidate database. Do not run it against a shared, application, or production cluster. The protected database-name and explicit confirmation guards reduce accidental use; they do not make an untrusted target safe.

The candidate login had no password configured; the disposable container's local authentication allowed the direct-login check. This did not test a production authentication policy or provide a reusable credential configuration.

## Evidence

All three scripts completed successfully on the fresh candidate database:

- Role checks confirmed the owner is `NOLOGIN`; the migrator can `SET ROLE` to the owner; runtime cannot `SET ROLE` to the owner; runtime inherits the guarded capability without being allowed to `SET ROLE` to it; and runtime has no `CREATEDB`, `CREATEROLE`, `BYPASSRLS`, `public CREATE`, or Media-sequence `USAGE`/`UPDATE`.
- The five protected tables are owned by `hsmibot_owner`. The runtime has SELECT but direct `INSERT`, `UPDATE`, `DELETE`, and `TRUNCATE` were denied on each.
- The runtime had EXECUTE only on `public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)` among public-schema functions. A direct connection as `hsmibot_runtime_login` confirmed `UPDATE public.media` was denied and `SET ROLE hsmibot_owner` was denied.
- Existing guarded-function tests passed rollback, retry in a new transaction, duplicate-finalization idempotency, missing/mismatched receipt rejection, direct-DML denial, and temporary-relation shadowing. Synthetic rows were removed.

## Limits and disposition

This closes only a **candidate ACL-profile experiment**, not M1 integration or G1. The source role `postgres` remains over-privileged in the baseline clone; no actual Backend or production role was altered. The PostgreSQL clone was restored from a schema-only dump, so it does not prove migration history/checksums or deployed schema drift. Test setup for guarded lifecycle fixtures used a privileged clone administrator to switch roles; a production-like authenticated Publisher/runtime deployment was not tested.

The guarded function and receipt table are non-production prototypes. The receipt issuer can currently supply receipt fields; there is no Ed25519 signature verification, trusted issuer authentication, canonical-object byte verification, or proof against forged/replayed receipts. Admission, quota reservation, staging/PREPARED transitions, upload recovery, timeout/crash handling, concurrency, Java writer integration, download capabilities, deletion/tombstones, and exact-once delete accounting remain open.

Do not treat this evidence as production readiness or as authorization to change production. M2 through M6 require separate implementation and disposable integration/adversarial tests before any production proposal.
