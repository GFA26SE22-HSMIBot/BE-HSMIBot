---
paths:
  - "**/*.java"
---
# Java / Spring Boot — file-scoped rule

- Respect current package boundaries, DTOs, validation and exception-handling conventions.
- Keep controllers thin, business logic in services, and use existing dependency-injection patterns.
- Reuse existing code and tests. Do not introduce new layers/libraries for a one-off fix.
- Update focused tests for behavior changes; report actual outcomes instead of claiming unrun tests pass.
