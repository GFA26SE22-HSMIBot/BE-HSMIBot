---
name: backend-mqtt
description: Use for BE-HSMIBot Spring Boot MQTT contract, command publishing, result handling, workflow execution, idempotency, cancellation or broker integration tasks; not for unrelated Java changes.
---
# Backend MQTT integration

1. Identify the exact Backend code and existing MQTT v1 contracts involved; inspect Robot code read-only if necessary.
2. Confirm command ownership, persistence/ACK, duplicate handling, expiry, cancellation and StepResult mapping for the requested change.
3. Change only the authorized repository. Do not silently change topics/payloads or introduce a second control authority.
4. Test with mocks/isolated infrastructure when appropriate and approved. **Never publish live robot commands** or connect to a live broker as a routine code test.
5. Report the specific contract behavior verified and anything still unverified end-to-end.
