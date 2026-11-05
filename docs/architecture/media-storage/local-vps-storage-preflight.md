# Local VPS media storage preflight

## Purpose and limitations

`deploy/media_storage_preflight.py` is a manually run, strictly read-only diagnostic
for the Backend's `LOCAL_VPS` media storage. It checks the checked-in deployment
configuration, source-derived storage layout and limits, host filesystem metadata,
and optionally the configured Docker container's bind mount and access.

The tool does not read `.env`, query or print environment variables, retrieve
container environment values, connect to PostgreSQL, or change application or
production state. It never creates, touches, changes permissions on, removes, or
recursively scans media files. Run it against a disposable directory or a VPS only
with appropriate operator authorization.

Passing preflight does **not** prove quota accounting, crash safety, upload
correctness, ownership safety, backup/restore behavior, or production readiness.
No live VPS runtime inspection is implied by a local run.

## Configuration fields and source mapping

The utility reads the JSON passed using `--config`, and reads only relevant,
version-controlled source files alongside the script:

| Preflight value | Source |
|---|---|
| Host media root | `media_storage_host_root` in `deploy/production.example.json` format |
| Backend container name | `container` in the deployment JSON; optionally overridden by `--container` |
| Provider and limits | `app.media.storage-provider`, `app.media.max-size`, `spring.servlet.multipart.max-file-size`, `app.media.max-total-bytes`, `app.media.min-free-bytes`, and `app.media.max-concurrent-uploads` defaults in `src/main/resources/application.properties` |
| Object and staging directories; hard-link requirement | `LocalMediaStorage` |
| Container mount destination and provider wiring | `deploy/deploy_backend.py` |
| Container working directory and configured user | `Dockerfile` |

Values are extracted from those files at run time; there is no duplicate set of
production limit defaults in the Python utility. The current checked-in source
resolves to `LOCAL_VPS`, 25 MiB maximum upload, 5 GiB quota, 5 GiB free-space
reserve, and three concurrent uploads. `LocalMediaStorage` uses `objects/` and
`.staging/` below the media root and publishes using hard links. The deployment
bind target is derived from `deploy_backend.py`, not independently configured in
the tool. The current Dockerfile declares the `hsmibot` user.

Spring environment overrides are intentionally not inspected. A runtime container
may therefore have application settings that differ from checked-in defaults;
the utility never claims to verify those settings. Runtime mode validates Docker
mount metadata and performs an access check as the inspected configured container
user without exposing environment values.

The free-space policy assumes that the configured reserve must remain available
after the full media quota is consumed:

`available_bytes >= media_quota_bytes + free_space_reserve_bytes`

Staging headroom is reported separately as concurrent uploads multiplied by
maximum upload size. It is not added again to the quota-plus-reserve requirement.

## Usage

Run from the backend repository root on the host that owns the storage:

```sh
python3 deploy/media_storage_preflight.py --config deploy/production.example.json --mode host
python3 deploy/media_storage_preflight.py --config deploy/production.example.json --mode runtime
python3 deploy/media_storage_preflight.py --config deploy/production.example.json --mode all --format json
```

The deployment JSON already names the Backend container. If a separate checked-in
non-secret configuration uses another name, `--container` can explicitly select
it. `runtime` mode expects Docker to be available and the configured container to
exist. Host-only mode does not treat an absent container as a host filesystem
failure.

## Checks and result meanings

- **PASS**: The tested requirement was established.
- **WARN**: A limitation or non-blocking condition was found; review the message.
- **FAIL**: A required configuration or filesystem/runtime condition is not met.
- **UNKNOWN**: The tool could not establish the condition safely. In particular,
  host-only mode cannot prove access for the application's container user.

Host checks include path containment and symlink detection, directory existence and
type, host UID/GID/mode and executing-user access, filesystem type/source/target/
options and read-only state, total/used/available bytes, inode counts, and object/
staging device equality. Device equality is required because `LocalMediaStorage`
uses hard-link publication. No specific filesystem type such as ext4 is imposed.
The capacity check uses `statvfs` and checks available space for the executing
user; it does not calculate usage with `du`.

Runtime checks use a restricted `docker inspect --format` template for mount
metadata, state, configured user, container name, and the deployment's Backend
label only. The command does not request `.Config.Env`. It checks that the expected Backend container is running,
that the mount is a read-write bind from the configured host root to the
source-derived container destination, and (when `sh` is available) that the
configured user can read, write, and search the mount root, `objects`, and
`.staging` directories. The access check uses only `test`; it does not create a
probe file. If the shell is unavailable, application access is `UNKNOWN`.

The JSON report has `schema_version`, `timestamp_utc`, `mode`, `overall`, `checks`,
and `summary`. Each check has a stable `id`, `status`, and concise `message`.

Abbreviated example (paths and live measurements vary; summary counts apply to the
displayed checks):

```json
{
  "schema_version": "1",
  "timestamp_utc": "2026-11-05T07:20:00Z",
  "mode": "host",
  "overall": "WARN",
  "checks": [
    {
      "id": "config.provider",
      "status": "PASS",
      "message": "Tracked application/deployment provider: LOCAL_VPS"
    },
    {
      "id": "filesystem.capacity",
      "status": "PASS",
      "message": "total=... B; used=... B; available-to-user=... B; required quota+reserve=... B"
    },
    {
      "id": "config.runtime_overrides",
      "status": "WARN",
      "message": "Environment files and container environment are not inspected; runtime property overrides may differ"
    }
  ],
  "summary": {
    "counts": {
      "PASS": 2,
      "WARN": 1,
      "FAIL": 0,
      "UNKNOWN": 0
    },
    "inspection_errors": 0
  }
}
```

## Exit codes

- `0`: no required check failed; WARN/UNKNOWN may still require review.
- `1`: one or more required checks failed.
- `2`: source/configuration, environment, or inspection error.
- `3`: invalid CLI usage.

## Remediation

- Missing directories: have the authorized operator provision the configured root,
  `objects`, and `.staging` before running preflight again. This utility will not
  create them.
- Escaping paths or symlinks: review the configured root and expected directory
  entries; use canonical, non-symlink paths.
- Capacity failure: increase available filesystem capacity or review quota/reserve
  policy; do not lower limits merely to make the check pass without approval.
- Inode exhaustion: free or provision inode capacity using an approved operational
  procedure; this utility does not clean files.
- Different object/staging devices: place both directories on the same filesystem
  to support hard-link publication.
- Permission failure/unknown: have an operator verify the intended host ownership,
  mode, and container UID/GID mapping; in runtime mode rerun after remediation.
- Runtime mount failure: compare the checked-in deployment configuration, Docker
  mount metadata, and the intended container before any separately approved
  deployment action.

Do not use this diagnostic as authorization to deploy, restart containers, modify
storage, or change production configuration.
