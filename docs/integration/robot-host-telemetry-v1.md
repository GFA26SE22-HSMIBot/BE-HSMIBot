# Robot host telemetry v1

Optional MQTT v2 `TELEMETRY.host`. Display only: it never grants execution authority.

## Wire

Older Robots omit `host`. A newer Robot always sends the object. Unreadable fields are `null`.

| Field | Meaning |
| --- | --- |
| `hostname` | Pi hostname |
| `model` | Board model, e.g. Raspberry Pi 5 |
| `serial` | Board/CPU serial, lowercase hex; distinct from the House registration serial |
| `cpuCount` | CPU cores |
| `cpuPercent` | CPU usage %; `null` on the first sample |
| `cpuTempC` | CPU temperature °C |
| `memoryPercent` | Used memory % |
| `uptimeSeconds` | Host uptime |

## Backend → FE

`GET /api/robots/{id}/status` and house robot status add `host`. `host` is `null` when the latest telemetry omitted the key, or when the Robot is offline.

House `robotName` / `serialNumber` stay the registration identity and remain visible while offline.

Deploy Backend before Robot: an older Backend rejects unknown TELEMETRY keys.
