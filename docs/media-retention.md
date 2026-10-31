# Evidence retention in Supabase Storage (FACE-04-STORAGE) — 2026-10-31

Offline implementation. The job is **disabled by default** and, once enabled, a **dry run** until explicitly switched.
Nothing was run against live Supabase or a project database.

## What may be deleted

Only `media_source = ROBOT_EVENT`: evidence the Robot captured by itself for a detection event. The source is
written where the Media row is reserved, never inferred from capture mode, MIME type or file name:

| Created by | `media_source` | Auto-delete |
| --- | --- | --- |
| `ANALYZE_VISION` + `onDetect` reservation (person detection evidence) | `ROBOT_EVENT` | yes, by class |
| `CAPTURE_MEDIA` step (SNAPSHOT/VIDEO the user configured) | `USER_REQUEST` | never |
| `POST /api/media` metadata | `USER_REQUEST` | never |
| Face registration (`face_image`, private filesystem — not Media/Supabase) | `FACE_REGISTRATION` reserved | never; that storage is not touched |
| Rows created before V50 (incl. V47 seed) | `NULL` (unknown) | never |

## Retention (from `uploaded_at`, the successful upload)

| `retention_class` | Days | Set by |
| --- | --- | --- |
| `KNOWN` | 3 | Backend face recognition result |
| `UNKNOWN` | 14 | Backend face recognition result |
| `UNVERIFIED` | 7 | Backend face recognition result (incl. AI unavailable/no face) |
| `FIRE` | 14 | reserved: no fire evidence producer exists yet |
| `MOTION` | 3 | reserved: no motion evidence producer exists yet |
| none (ROBOT_EVENT not classified, e.g. analysis skipped after cancel) | 7 | upload completion |

`expires_at` is set at upload and recomputed when the class is recorded (`MediaRetentionPolicy`, the only place with
these numbers). A DB constraint forbids `expires_at` on anything but ROBOT_EVENT. Pinned media (`pinned=true`) is never
deleted; `PUT /api/media/{id}/pin` and `DELETE /api/media/{id}/pin` (House OWNER) keep or release it. After unpinning,
ROBOT_EVENT evidence resumes its original expiry.

## Cleanup job (`MediaRetentionCleanup`)

- Cron `0 30 3 * * *` (Asia/Ho_Chi_Minh) on its own single-thread scheduler (never the MQTT outbox scheduler).
- One batch (default 50) of due rows, never-tried first so a failing object cannot starve the rest.
- Per media, one transaction holding the Media row lock across the Storage call (same rule as uploads); a concurrent
  pin or upload waits. Under the lock it re-checks: ROBOT_EVENT, not pinned, `AVAILABLE` with an object key, stored and
  policy expiry both passed, its Mission ended (COMPLETED/FAILED/CANCELLED) and its step done. So uploading, PENDING,
  awaiting face analysis or in-use (running, cancel-requested, reconciling) evidence is skipped.
- `DELETE /storage/v1/object/{bucket}/{objectKey}` with the service-role key. Only a 2xx, or Storage reporting the
  object missing (404, or 400 with `"statusCode":"404"`), marks the row `upload_status=DELETED`, `deleted_at`, and clears
  `storage_url`; the metadata row and object key remain for audit. Any other answer only records
  `cleanup_attempted_at` and the next run retries. Repeating a run is a no-op for deleted rows.
- Download/signed URL of a deleted media answers 404; a late Robot retry to a deleted media gets 409 `MEDIA_DELETED`.
- Logs carry media IDs and classes only (no keys, URLs or credentials).

## Configuration

| Variable | Default |
| --- | --- |
| `MEDIA_RETENTION_ENABLED` | `false` (job does nothing) |
| `MEDIA_RETENTION_DRY_RUN` | `true` (counts eligible media, deletes and writes nothing) |
| `MEDIA_RETENTION_CRON` | `0 30 3 * * *` |
| `MEDIA_RETENTION_ZONE` | `Asia/Ho_Chi_Minh` |
| `MEDIA_RETENTION_BATCH_SIZE` | `50` (1..500) |

## Migration V50 (additive, not applied anywhere)

`media`: `media_source`, `retention_class`, `pinned` (NOT NULL DEFAULT false), `expires_at`, `deleted_at`,
`cleanup_attempted_at`, three CHECK constraints and a partial index for due evidence. Existing rows keep NULL source.
V48 (manual config sync, on main) and V49 (`face_embedding`) must be applied first. `ddl-auto=validate` requires all three before this Backend starts.

## Before deploying

1. Review backup; apply V48, V49 then V50 on a staging clone; run Hibernate validate.
2. Confirm on staging that pre-V50 rows have `media_source IS NULL` and no `expires_at`.
3. Verify the Storage delete answer shape of the project's Supabase version on a throwaway object in a test bucket.
4. Enable with `MEDIA_RETENTION_ENABLED=true`, keep `MEDIA_RETENTION_DRY_RUN=true` for at least one run; review the
   logged count against `select ... where media_source='ROBOT_EVENT' and expires_at<=now()`.
5. Only then set `MEDIA_RETENTION_DRY_RUN=false`. Inform the House owners that unpinned person evidence expires.
