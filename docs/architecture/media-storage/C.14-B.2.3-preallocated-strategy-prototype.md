# Preallocated Media ID persistence prototypes

**Status: INCOMPLETE — no production persistence strategy selected.** No runtime code, migration or Scheduler integration was changed.

## Evidence

* On the disposable local PostgreSQL database, a **test-only entity** mapped to `media` and a custom Hibernate generator with `allowAssignedIdentifiers()` persisted a preallocated sequence ID, read it back and rolled the transaction back. This demonstrates one possible mapping, not a change to the real Media entity, and `@GenericGenerator` in this prototype is deprecated/marked for removal in Hibernate 7.4.5.Final. Compatibility with existing generated-ID callers, real relationships, cascades and Spring Data `save` remains unverified.
* Four concurrent PostgreSQL connections allocated 20 sequence values each; 80 unique values were observed in this bounded test. It is not a claim of load testing or proof that manual inserts, sequence resets or unrelated databases cannot collide.
* The existing explicit SQL insert proof uses the actual `media` schema and verifies rollback and MissionEvent/MissionStep IDs. A further assertion reloads the inserted ID through the real JPA Media mapping after flushing/clearing the persistence context; the amended test passed on isolated PostgreSQL. This is an inline JDBC experiment, not an implemented production adapter.
* Earlier tests show the existing IDENTITY mapping rejects `persist`, `merge` and `save` of a new row with a manually assigned ID. Do not infer that changing the real entity's generator is safe from the small prototype.

## Remaining work and boundaries

No durable slot key/uniqueness exists in the prototype; retry/rollback of a logical slot and concurrent duplicate requests therefore have not been proven. Cascade of newly inserted Mission/MissionStep/MissionEvent and real Media, Hibernate first/second-level cache interaction, all Media constraints, native insert conflict behavior and normal generated-ID compatibility require separate tests. A JDBC adapter needs an explicit persistence-context policy and proper locking, authorization and transaction integration.

No Linux Backend process lock test was performed. WSL2 Ubuntu has no Java installed and Docker Desktop's daemon was unavailable in the inspected environment; the earlier two-JVM test ran on Windows. Do not substitute an unrelated OS locking test for actual Backend JVM evidence.

Scheduler discovery/slot identity, mixed-set coordination, cleanup and face integration remain gated by these proofs. No production VPS or database was contacted.
