# BE-HSMIBot — Spring Boot Backend

- Scope: edit this repository only when authorized. Other repos may be read for cross-repo compatibility but remain read-only unless separately authorized.
- Java 21 + Spring Boot + PostgreSQL/Flyway. Follow actual source structure and existing Controller/Service/Repository/DTO patterns; do not assume a path, method, or API exists.
- Backend owns workflows, command lifecycle, authorization and notifications. Robot communication flows through MQTT Broker/Gateway, not direct ROS or motor control.
- Preserve existing MQTT contracts, IDs, ACK/result semantics, retry/idempotency and cancellation; coordinate incompatible wire changes with Robot rather than inventing a unilateral contract.
- Never rewrite already-applied Flyway migrations or reset an existing database without separate approval.
- Prefer minimal implementation and focused tests; no real MQTT command publishing or robot-facing live integration without approval.
- `AGENTS.md` contains detailed Backend conventions. Before modifying relevant behavior, search its headings and read task-relevant portions. Do not automatically import its entire content on unrelated tasks.
- Do not modify, commit, or publish credentials, production configuration or unrelated user changes.
