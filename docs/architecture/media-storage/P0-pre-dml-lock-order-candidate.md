# P0 proposed single lock order and verification status

Date: 2026-11-08. Status: **design candidate only; not yet implemented or
approved as the application protocol**. This specification selects one order to
verify; it does not assert the current writers already obey it.

## Candidate order

A. Discover affected House IDs and existing Media IDs in a short read-only
transaction; end that transaction. Treat discoveries as hypotheses, never as
authorization. If acquiring local per-Media mutexes is necessary, acquire the
complete distinct Media ID set in ascending order before opening the write
transaction. Do not acquire another local Media mutex while a DB transaction is
open; on any changed set roll back, release all locks and rediscover.

B. Begin the write transaction. Acquire a DB serialization boundary for every
old and new House in ascending full-width House ID order **before any ownership
row DML or conflicting ownership row lock**. One possible implementation is a
separately provisioned House-boundary row keyed by bigint. Its row lifecycle,
permissions, creation ordering and how incomplete/null/ambiguous ownership is
handled must be designed and proven. Do not silently omit an unknown House.
Never discover an additional lower House while holding a later boundary; abort
and retry from A. Row triggers invoked after PostgreSQL locks their target are
not a substitute for this step.

C. Re-read the graph after the boundaries are held. Lock existing ownership rows
in this order, sorting IDs within each type: House, Robot, Mission, MissionTask,
MissionStep, Media, MissionEvent, Alert. Re-discover the full affected set and
compare it to A; if it changed, roll back and restart. Resolve INSERT/new Media
under the parent House boundary before the new ID exists. Independently check
all authorization and relationship invariants after re-read.

D. Lock legacy intents, Media operations, quota accounts and reservations in
that order, sorted by stable ID within each type. While holding the boundary,
ownership writers reject/defer every unresolved or unknown operation status;
`CONFLICT` and ambiguous filesystem outcomes fail closed. Admission creates
RECEIVING plus HELD reservation in one transaction. Check compatibility with
existing account-before-reservation order and all implicit FK/index/deferred
trigger locks. Keep locks through commit. Storage effects run only at explicitly
specified transaction boundaries and are never blindly replayed after rollback.

All permitted direct SQL and service mutations must enter an enforced DB
boundary before DML, for example through narrowly granted, schema-qualified
SECURITY DEFINER entry points. Revoke bypass paths from the runtime role after
inventorying role inheritance, ownership, views/functions, column privileges,
cascades and grants. Application authorization remains separate. Admin/owner
and migration principals have a separately controlled maintenance boundary;
no claim is made that PostgreSQL can restrict its superuser.

## Per-writer required adaptation (not current implementation)

| Writer | Entry boundary needed | Status |
| --- | --- | --- |
| Media admission | A then B-C-D, re-read after waiting; atomically create RECEIVING/HELD | Current admission begins with Media lock and has no shared House boundary. |
| Mission/Event and new Media | A then B-C-D before insert/update/delete; include absent/new and both old/new House sets | Not implemented. |
| Robot–House | Lock old and destination House boundaries in B before Robot row DML, then C-D | Not implemented. |
| Alert–House/Event | Lock all old/new related House boundaries before Alert row DML, then C-D | Not implemented. |
| MQTT coordinator | Preserve local mutex-before-transaction rule, then B-C-D and revalidation; do not mix its present order with this order | Not implemented. |
| Scheduler / REQUIRES_NEW | Redesign schedule claim so the outer transaction does not hold a conflicting Schedule row when inner takes B; document and test remaining Schedule/FK edges | Current outer Schedule lock survives REQUIRES_NEW; this candidate cannot simply be inserted inside it. |
| Delete, retention, recovery | A then B-C-D, validate persisted operation and ownership; no release of quota/guard on uncertain outcome | Not implemented. |
| Migration and runtime direct SQL | Restrict to approved entry points and maintenance procedure before DML; no row-trigger-only shortcut | Not implemented or validated on deployment grants. |

C and D are a proposed order to test against actual Hibernate flushes, FK checks,
unique-index locks and V45/V13 deferred triggers. A passing test on a subset is
not proof of a global order. A→D is not safe to call finalized until every entry
path, especially scheduler outer locks, has been adapted and independent tests
prove it. No current code claims this order as an invariant.

## Evidence from this iteration

* The extended `g1-ownership-boundary-probe.py` ran on fresh PostgreSQL 16:
  writer-first, admission-first, direct synthetic UPDATE denial, independent
  synthetic House function keys and role-bypass checks emitted separate PASS
  lines. The two House test is a separate synthetic function: the original
  admission/ownership functions use a single advisory boundary. Role checks are
  limited to tested synthetic ACLs, not the application runtime role.
* On a fresh migrated PostgreSQL 16 schema, five selected existing tests ran,
  0 failed/errors/skipped: the constructed House/Media deadlock, the deferred
  HouseMember trigger wait, scheduler REQUIRES_NEW holding the outer Schedule
  lock, and two characterizations showing Event/Robot ownership changes still
  succeed during admission/RECEIVING. The latter PASS means a defect was
  reproduced. These tests do not apply candidate A→D or prove enforcement.

* `PostgresMediaReassociationCharacterizationTest` ran on another fresh
  migrated PostgreSQL 16 instance: 1 test, 0 failures/errors/skips. An
  independent transaction changed `media.mission_event_id` to another Event
  while an operation remained RECEIVING with a HELD reservation. PASS here
  characterizes the unsafe current behavior; it is not an enforcement test.

Remaining gates: actual candidate-enforced real-schema two-connection tests for
admission-first, writer-first, new Media, reassociation, cross-House transfers,
all unresolved states, FK cascade and deferred triggers, the real restricted
runtime role and privilege bypass attempts; then two Backend processes and
quota/staging/canonical/recovery correctness across rollback/crash. Only after
these pass should an additive migration be considered for rollout.
