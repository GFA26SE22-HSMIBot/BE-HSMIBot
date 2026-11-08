# C.14-B.2.3-M.3.2.3-B.1 — No-savepoint enforcement design

**Verdict: BLOCKED — capability must not be issued.** This document is a proposed boundary, not an implementation. The current application uses JPA, `JdbcTemplate` in several services, and a Scheduler `REQUIRES_NEW` transaction. The previously observed raw JDBC savepoint path bypasses Spring callbacks.

## Proposed controlled scope

The coordinator must create the physical transaction through a specifically supported transaction manager and datasource, wrap the connection *before* Hibernate or any application code sees it, and register an unforgeable transaction-specific scope before issuing any proof. The scope must be suspended and unavailable in `REQUIRES_NEW`, invalidated on both commit and rollback, and never inherited by an unsupported manager or `NESTED`. Any uncertainty about the manager, connection identity, prior savepoint or instrumentation must fail closed.

The connection wrapper must reject both `setSavepoint` overloads, `rollback(Savepoint)` and savepoint release, and must refuse `unwrap`/`isWrapperFor` for physical/vendor connections. A compatible proxy may expose only explicitly safe interfaces without leaking delegates through statements, metadata, result sets, exception objects, pools or Hibernate APIs. Closing, commit and rollback must remain under the transaction manager's control. Hibernate `Session.doWork` and JDBC templates must receive the same protected connection; pooled or secondary datasources must not offer a route around it.

## SQL path

Intercept every statement path (`Statement`, prepared/callable statements, batches, `execute*`, `addBatch`, and native JPA/Hibernate SQL). Reject transaction-control syntax including `SAVEPOINT`, `ROLLBACK TO [SAVEPOINT]` and `RELEASE [SAVEPOINT]`, regardless of comments, casing or multi-statement formatting. Do not rely on a simple substring or regex: quoted text, comments, procedural/dynamic SQL, `PREPARE`/`EXECUTE`, driver extensions and commands executed inside functions can defeat it. An enforceable allowlist of fixed, reviewed statements and database routines, or a fully verified SQL/connection boundary, is needed; PostgreSQL does not provide an independent savepoint privilege that solves this. If arbitrary SQL, callable procedures, delegate access, secondary connections or driver-specific escapes cannot be excluded, do not create a capability.

## Propagation and proof

`NESTED` is rejected before entry. `REQUIRES_NEW` must not inherit proof; an independently authorized scope would need a separately established boundary, otherwise it gets no capability. Propagation through unknown transaction managers is rejected. No capability is transferable via thread-local state, Media ID, caller claims or detached entities. A creator may register only an actually new row inserted in the current controlled transaction; publication and filesystem mutations remain prohibited until commit. Rollback or completion destroys the proof and a held proof never authorizes an existing row.

## Test matrix and gates

The prior isolated PostgreSQL tests demonstrate that raw JDBC savepoints do not invoke Spring synchronization callbacks, and that JPA can retain an entity whose insert was rolled back to a savepoint. On 2026-11-04 a new integration test passed against the disposable PostgreSQL cluster: the current unprotected `Session.doWork` connection allowed vendor `unwrap`, SQL `SAVEPOINT`, `ROLLBACK TO SAVEPOINT` and release. This is an exposure test for the current stack; it is not a passing enforcement test. The transaction was rolled back and no production database was contacted.

Required future positive/negative tests on the implemented wrapper: capability issuance in a controlled transaction; JDBC `setSavepoint` and `rollback(Savepoint)`; SQL transaction-control variants through each statement and JPA native path; batches, callable/dynamic SQL, comments and multi-statements; propagation `NESTED`, `REQUIRES_NEW`, unsupported managers and nested completion; Hibernate `doWork`/`doReturningWork`; direct datasource and pooled connection access; `unwrap` and all delegate-returning APIs; full rollback/commit and proof absence afterwards. Must also test that a savepoint created before scope entry makes issuance fail. Real PostgreSQL tests must demonstrate each rejection and no database or filesystem effects.

Until the scope, all escape paths and tests are verified, do not integrate the capability into Media cleanup, Scheduler or any filesystem path.
