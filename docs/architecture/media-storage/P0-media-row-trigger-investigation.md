# Media ownership: Media-row trigger investigation

Date: 2026-11-08. Status: **P0 OPEN; no production protocol or migration applied**.
This records tests on new disposable PostgreSQL 16 containers with a synthetic
schema. It does not establish behavior of the deployed database or every writer.

## Candidate investigated

Admission locks a Media row, validates its associations and inserts RECEIVING
in the same transaction. Ownership UPDATE/DELETE uses a row trigger that finds
and locks affected Media rows and rejects any unresolved operation. A row trigger
is invoked after PostgreSQL has acquired the target row for UPDATE. The proposed
pattern needs the affected Media set to be complete, including concurrently
created or reassociated Media, and needs writers to observe a shared order.

## Results: executable counterexamples

`tools/prototypes/media-row-trigger-order-probe.py` creates only a temporary
synthetic schema in a caller-named disposable Docker container and removes it.
The test used independent psql processes and a newly initialized PostgreSQL 16:

1. **Deadlock, SQLSTATE 40P01.** Transaction A locks Media then requests Event;
   transaction B updates Event and its BEFORE ROW trigger requests Media. B was
   observed waiting on a lock before A requested Event; PostgreSQL chose a
   deadlock victim. Which transaction is aborted is not predetermined. This is
   a constructed lock-order counterexample, not a claim that every application
   execution follows that precise interleaving.
2. **Lock timeout, SQLSTATE 55P03.** A holds a Media row; a competing statement
   has a 200 ms lock timeout, receives 55P03 and rollback releases A's lock.
3. **Serialization failure, SQLSTATE 40001.** Two SERIALIZABLE transactions
   read the same Event and attempt conflicting writes. The second aborts and the
   final value is the first transaction's committed value. This demonstrates a
   PostgreSQL primitive, not application retry correctness.
4. **Concurrent creation/phantom.** With no Media initially attached to Event 2,
   the writer's trigger captures an empty affected-Media set and waits at a
   test-only advisory barrier. Another transaction creates Media + RECEIVING
   operation and commits; the Event writer then commits its changed robot ID.
   The new Media is absent from the writer's captured set. The artificial
   barrier makes the order deterministic and is not part of a proposal.

5. **Independent advisory-lock keys.** Separate psql sessions held different
   two-integer keys concurrently; another session requesting the first key
   received 55P03. This tests only the PostgreSQL lock primitive, not actual
   Houses, application writers or shared quota contention.

Actual result: five PASS assertions, meaning the counterexamples and distinct
SQLSTATEs were observed. A row trigger that locks currently discoverable Media
rows therefore cannot by itself demonstrate either complete coverage or a
consistent Media-first lock order. Different implementation details may alter
these interleavings and must be tested separately.

## Pre-DML boundary comparison

The extended `tools/prototypes/g1-ownership-boundary-probe.py` was rerun on
a fresh PostgreSQL 16 container. Separate PASS lines cover writer-first,
admission-first, denied direct UPDATE, Backend role denied access to the
ownership function, independent synthetic House fixture functions, selected
role-bypass checks and final state. In the House fixture, a guarded function for
House 2 committed while House 1 was held; a second House 1 writer hit 55P03.
The House test uses a separate function and per-House keys: the original
admission/ownership functions still use one global synthetic boundary.

Role checks cover synthetic owner membership, schema CREATE, ledger UPDATE,
view UPDATE, PUBLIC function EXECUTE and tested SET ROLE denial under restricted
session authorization. They do not establish every possible bypass, application
runtime privileges, scheduler, recovery or actual House isolation. The first
extended run failed because the role-switch check retained superuser session
authority; it was corrected and the complete rerun emitted all seven PASS lines.

## Protocol requirements to resolve before implementation

* A boundary must precede the first ownership-row DML for every allowed writer.
  Direct runtime DML, alternate functions/views, cascades, elevated roles and
  migrations must not bypass it. A BEFORE ROW trigger begins too late to impose
  a Media-first order if PostgreSQL already locked the target ownership row.
* A stable parent boundary must cover Media creation and reassociation, including
  discovery/re-discovery when associations or affected House sets change.
  A row for Media that does not yet exist cannot be locked. A House-scoped
  boundary is a candidate, but cross-House transfers and unresolved/null
  relationships require a defined sorted lock order and fail-closed behavior.
* The boundary must check persisted unresolved operation state on every allowed
  ownership mutation even after admission transaction commit. RELEASED quota,
  aborted operations, ambiguous publish/delete, CONFLICT and recovery need
  explicit invariants; an advisory transaction lock alone ends at COMMIT.
* MQTT, scheduler (`REQUIRES_NEW` while an outer transaction holds locks),
  retention, delete, recovery and all repository/service/direct SQL paths must
  be adapted or denied access; test implicit foreign-key and deferred-trigger
  lock edges and all actual runtime grants. Privileged owner/superuser access is
  outside any restricted runtime role boundary and must be governed separately.
* Demonstrate independent Houses do not block each other except for documented
  shared resources; force genuine 40P01, 55P03 and 40001 with rollback and
  verify bounded whole-transaction retry, no replay of filesystem side effects,
  operation/reservation/quota consistency, and two Backend processes.

Until these are implemented and verified against the actual schema and runtime
role, neither the suggested Media-row trigger nor the synthetic boundary closes
P0. Existing migrations and working-tree P0.3 changes were not reset or deployed.
