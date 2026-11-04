# C.14-B.2.3-M.3.2.3-C.1.1 — JDBC adapter proof

**Verdict: INCOMPLETE.** The JDBC prototype is test-only and is not selected as the production strategy. Scheduler integration remains gated.

## Prototype and results

`PreallocatedMediaJdbcPrototype` lives under test sources. It requires an active transaction and a managed MissionEvent, flushes pending JPA changes, inserts one preallocated ID using JDBC and reads the row back as the real `Media` entity. It has no production retry, slot mapping, authorization or idempotency behavior.

On 2026-11-04, two tests passed on the isolated PostgreSQL database: (1) explicitly persist a new MissionStep and MissionEvent, use the prototype to insert a new Media, update the returned managed Media and verify SQL state; rolling back removes all three new rows; (2) insert the same preallocated ID in two successive transactions that each roll back, observing exactly one row inside each transaction and none afterwards. The first test creates the relationships explicitly; it is not proof of automatic JPA cascading. The second tests retry of a known ID after rollback, not durable slot idempotency.

The earlier inline JDBC proof and custom-generator prototype are separate evidence. No native JDBC production adapter, migration or source integration was added. Tests use a disposable loopback PostgreSQL database, not Supabase.

## Not verified

* Concurrent attempts using different preallocated IDs for the same logical slot. The schema and prototype do not define durable slot uniqueness or the rule that returns the same identity; neither primary-key uniqueness nor the same-ID rollback test proves it.
* General cache correctness, transaction synchronization, collision and exception handling across all real Media callers and all columns. The proof uses one managed entity and flush ordering; it is not a comprehensive adapter contract.
* Full Scheduler discovery of existing IDs and new slots, stable occurrence/slot identity, snapshot revalidation or mixed-set coordination.
* Two Backend JVMs on Linux/ext4. The earlier Windows two-process test is not Linux evidence; WSL Java and Docker daemon were unavailable during the prior environment inspection.

Do not choose this as the official persistence strategy or proceed to Scheduler integration until the missing gates and the relevant concurrency tests pass.
