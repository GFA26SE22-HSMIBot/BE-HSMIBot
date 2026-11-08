# Media API contract

This contract covers Backend-owned `LOCAL_VPS` media. PostgreSQL owns metadata and
accounting; the Backend owns canonical bytes. Clients must not access the VPS
filesystem or treat a storage reference as a URL.

## Identifier and lifecycle

- The Backend allocates a positive signed 64-bit `id` when it creates/reserves
  media metadata. It is returned as `data.id`. A Robot must upload to the exact
  `media_id` supplied by the capture command; it must not allocate or substitute
  an ID. A retry uses the same ID and the same bytes.
- JavaScript clients must reject IDs that are not positive safe integers.
- `PENDING`: metadata exists and bytes have not been accepted.
- `UPLOADING`: an upload operation is in progress; it is not evidence of stored
  bytes.
- `AVAILABLE`: canonical bytes have been published and finalized. Only this
  state can be downloaded.
- `FAILED`: the last upload failed; retry the same reserved ID according to the
  operation response.
- `MISSING`: metadata says bytes were stored, but the canonical object is absent.
- `DELETED`: deletion is finalized. The ID remains a tombstone and must not be
  reused.

Robot upload is synchronous: HTTP success is returned only after finalization,
with `data.uploadStatus == "AVAILABLE"`, the same `data.id`, MIME type, size and
SHA-256 as the submitted file. A non-2xx response is not an upload success.
Frontend clients should display or offer download only when status is
`AVAILABLE`, and should use the stable Backend media ID rather than infer
availability from a filename or storage path.

## Response shapes

- Metadata list, create, pin/unpin, upload-status update, and Robot upload return
  JSON `{ "data": ... }`. Lists have an array in `data`; single metadata results
  have a `MediaResponse` object in `data`.
- Delete returns `204 No Content` only after object deletion and accounting
  finalization.
- Download returns a binary response, not a JSON envelope. `200` is a full
  object; a valid byte range returns `206`. The server streams the object.
- Errors use the raw common error shape
  `{ "code": "...", "message": "...", "fieldErrors": {} }`. `fieldErrors` can
  be omitted by older error producers.

`MediaResponse.id` is the canonical identifier. `fileSize` is bytes and `sha256`
is the lowercase hexadecimal SHA-256 of canonical bytes; both are populated for
an available upload. Timestamp fields are UTC `LocalDateTime` values serialized
without an explicit offset for compatibility.

`filePath` and `objectKey` are retained compatibility references, not paths
clients may open and not public/download URLs. `storageUrl` is null for local
storage. Use `GET /api/media/{id}/content` for private content. For an
`AVAILABLE` local object, the legacy
`GET /api/media/{id}/download-url` route returns `410
LOCAL_MEDIA_REQUIRES_AUTHENTICATED_CONTENT`; missing/deleted IDs return their
normal not-found response. Clients must not fall back to `filePath` or
`objectKey`.

## Robot upload

```text
POST /api/gateway/robots/{robotId}/media/{mediaId}/upload
X-Robot-Gateway-Key: <configured shared key>
Content-Type: multipart/form-data
file: <JPEG, PNG, WebP, MP4, WebM, or QuickTime file>
```

`robotId` is the Backend database ID associated with the reserved media. `file`
is required and non-empty; the default maximum is 25 MiB. On success, the
response is `{ "data": MediaResponse }`. Clients should verify that the returned
ID equals the reserved ID, status is `AVAILABLE`, MIME and size match, and
`sha256` matches the bytes they submitted.

Stable error codes include:

| HTTP | Code | Client action |
|---|---|---|
| 400 | `MEDIA_FILE_INVALID`, `MEDIA_TYPE_MISMATCH`, `INVALID_REQUEST` | Correct the file or request; do not retry unchanged invalid input. |
| 401 | `GATEWAY_UNAUTHORIZED` | Correct gateway authentication; do not retry unchanged credentials. |
| 403 | `MEDIA_ROBOT_MISMATCH`, `MEDIA_ASSOCIATION_INVALID` | Stop; reservation and robot association need correction. |
| 404 | `NOT_FOUND` | Stop; the Backend has no reservation for this ID. |
| 409 | `MEDIA_DELETED`, `MEDIA_CONTENT_CONFLICT`, `MEDIA_OPERATION_PENDING` | Do not allocate a replacement ID automatically; reconcile with Backend state. |
| 413 | `FILE_TOO_LARGE` | Reduce the file below the configured maximum. |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Send multipart form data. |
| 502/503 | `MEDIA_STORAGE_UPLOAD_FAILED`, `MEDIA_UPLOAD_ADMISSION_MISSING` | A retry may be made with the same ID and bytes, subject to the Robot's bounded retry policy. |

Download errors include `MEDIA_NOT_AVAILABLE` (404), `MEDIA_MISSING` (404),
`MEDIA_STORAGE_UNAVAILABLE` (503), and authorization errors (401/403). A 404
does not authorize a client to read a storage reference directly.

## Frontend use

Use the authenticated media-list/create/delete endpoints. For a playable object,
call `GET /api/media/{id}/content` with the user's authentication and create a
browser Blob URL from the response. Do not fetch `/download-url`, use
`filePath`/`objectKey` as `src`, or treat a metadata list entry as proof that
bytes are available. Revoke created Blob URLs when their media view is disposed.

## Guarantees and limits

This contract describes externally observable API behavior; it does not expose
the storage path, quota internals, upload receipts, or a public object URL.
`AVAILABLE` confirms completed Backend publication/finalization, while the
database remains authoritative for quota and lifecycle state. Runtime recovery,
crash safety, concurrent delete/download behavior and filesystem durability
must still be verified by the corresponding integration tests.
