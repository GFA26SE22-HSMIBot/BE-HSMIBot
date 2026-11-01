---
paths:
  - "**/db/migration/*.sql"
  - "**/db/migration/**/*.sql"
---
# PostgreSQL / Flyway — file-scoped rule

- Read existing migration conventions before adding a new numbered migration.
- Never edit or reorder a migration already applied to a database.
- Preserve data; no destructive DDL, reset, or production database operations without explicit approval.
- Verify schema compatibility using the smallest safe, approved offline or isolated test.
