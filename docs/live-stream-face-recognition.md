# Continuous live-stream face recognition

Separate from FACE-04 Mission person-evidence analysis.

**Repos (only these):**

| Repo | Role |
|---|---|
| `AI-service-HSMIBot` | SCRFD + ArcFace R100; optional live MJPEG loop (`LIVE_STREAM_*`) |
| `BE-HSMIBot` | Gallery embeddings, visitors, ingest, STOMP, alerts |
| `HSMIBot` | Pi MJPEG `/stream` (shared JPEG encode) |
| `FE-Web-HSMIBot` | Overlay labels + visitor UI |
| `FE-Mobile-HSMIBot` | (later) |

```
Aurora930 → Pi MJPEG (:8081, Tailscale)
              ├─→ Backend relay → FE live view
              └─→ AI-service-HSMIBot (same process as Face AI)
                    → match MEMBER / VISITOR gallery from Backend
                    → POST /api/gateway/robots/{id}/live-recognition/events
                    → STOMP /topic/houses/{id}/recognition
                    → FE: KNOWN / VISITOR / UNKNOWN / UNVERIFIED
```

Enable on the Face AI container: `LIVE_STREAM_ENABLED=true` plus stream/backend/gateway env (see `AI-service-HSMIBot/.env.example`).  
Backend: `FACE_AI_URL=http://face-ai:8100` + `FACE_AI_TOKEN` (same `SERVICE_TOKEN`).

VPS ~3 vCPU / 6 GB: one `face-ai` container (`mem_limit: 2g`) — do not run a second Face AI image.
