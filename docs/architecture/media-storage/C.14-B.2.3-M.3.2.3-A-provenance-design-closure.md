# C.14-B.2.3-M.3.2.3-A — Transaction provenance design review

## Alternatives and proposed choice

The task did not define options A/B, so the following labels are explicit proposals:

* **A — savepoint-aware capability:** install instrumentation at the beginning of each real transaction and account for every nested transaction and JDBC savepoint, with durable ordering of proof invalidation.
* **B — bounded capability with no savepoints:** admit provenance only in a controlled transaction started by a dedicated coordinator; prohibit both Spring nested propagation and direct JDBC savepoint operations throughout its scope, and fail closed if that guarantee cannot be enforced.

**Recommend B**, conditional on enforceable transaction and connection controls, not merely a coding convention or the JPA manager's default setting. Raw JDBC can create savepoints without Spring callbacks. Until controls and the requested integration tests exist, this is a proposed design, not an implemented or approved capability; the existing mutex guard remains unchanged.

## Transaction-bound capability contract

The coordinator starts the writable physical transaction and registers a private capability before executing any business operation. The capability belongs to that physical transaction and persistence context; it records an actual transient entity inserted by an internal creation service, not an ID or caller claim. An existing or detached entity cannot be registered. A worker must verify the active capability, persisted entity identity, ownership and lack of publication, and must not perform filesystem operations for uncommitted Media. Existing Media always require pre-acquired sorted mutexes. Completion or rollback invalidates the capability; suspension removes it from visibility to `REQUIRES_NEW` and restores it only to the original transaction. Unknown provenance fails closed.

Direct JDBC savepoint creation/rollback and nested transactions must be technically prevented or cause the capability to be invalidated before any cleanup decision. If instrumentation cannot prove the absence of an earlier savepoint, no new-Media exception is permitted. Savepoint instrumentation and ORM state after rollback cannot be inferred from `EntityManager.contains` alone. Mixed sets require both proofs and a stable discovery snapshot; no lock may be newly acquired inside the transaction.

## Evidence and remaining tests

The project declares Spring Boot 4.1.1, whose dependency management specifies Spring Framework 7.0.9. On 2026-11-04, four isolated PostgreSQL tests passed: raw JDBC savepoint creation/rollback did not trigger Spring synchronization callbacks; a flushed Media row disappeared after rollback to a raw JDBC savepoint while the JPA entity remained managed; and existing uncommitted-visibility and `REQUIRES_NEW` tests passed. Two further isolated tests passed: the application test context uses `JpaTransactionManager` with nested transactions disabled, and a separately constructed `DataSourceTransactionManager` invokes registered synchronization callbacks for Spring-managed nested savepoints. The latter is not proof of JPA nested-savepoint behavior or a production capability. An intermediate attempt selected zero tests; it is not counted as a pass.

Before PASS, prove the actual transaction manager and its configuration, enforce the chosen no-savepoint boundary including raw JDBC, and test new Media with a real capability across begin, `REQUIRES_NEW`, outer rollback, pre/post-registration savepoints, nested commit/rollback and rollback after creation. The capability does not exist yet. Scheduler discovery, mixed-set integration and the three handler tests remain gated.

**Verdict: BLOCKED — PROVENANCE NOT IMPLEMENTED OR VERIFIED.**
