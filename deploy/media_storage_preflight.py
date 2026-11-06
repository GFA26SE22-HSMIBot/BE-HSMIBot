#!/usr/bin/env python3
"""Read-only preflight for the Backend Local VPS media storage."""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path, PurePosixPath
import posixpath
import re
import stat
import subprocess
import sys
from datetime import datetime, timezone
from typing import Any


SCHEMA_VERSION = "1"
MEDIA_CONFIG_KEYS = {
    "media_storage_host_root",
    "container",
}


class PreflightError(Exception):
    """An input or source file could not be inspected safely."""


class UsageError(Exception):
    """The command line is invalid."""


@dataclass(frozen=True)
class SourceSettings:
    provider: str
    deployment_provider: str
    app_root_default: str
    staging_default: str
    max_upload_bytes: int
    multipart_max_upload_bytes: int
    quota_bytes: int
    free_space_reserve_bytes: int
    max_concurrent_uploads: int
    object_directory: str
    staging_directory: str
    container_workdir: str
    container_mount_target: str
    container_user: str
    hard_link_publication: bool


@dataclass
class Check:
    check_id: str
    status: str
    message: str

    def as_dict(self) -> dict[str, str]:
        return {"id": self.check_id, "status": self.status, "message": self.message}


class Report:
    def __init__(self, mode: str) -> None:
        self.mode = mode
        self.checks: list[Check] = []
        self.inspection_errors = 0

    def add(self, check_id: str, status: str, message: str) -> None:
        if status not in {"PASS", "WARN", "FAIL", "UNKNOWN"}:
            raise ValueError(f"Invalid check status: {status}")
        self.checks.append(Check(check_id, status, message))

    def error(self, check_id: str, message: str) -> None:
        self.inspection_errors += 1
        self.add(check_id, "UNKNOWN", message)

    def as_dict(self) -> dict[str, Any]:
        counts = {status: sum(check.status == status for check in self.checks)
                  for status in ("PASS", "WARN", "FAIL", "UNKNOWN")}
        if counts["FAIL"]:
            overall = "FAIL"
        elif counts["UNKNOWN"]:
            overall = "UNKNOWN"
        elif counts["WARN"]:
            overall = "WARN"
        else:
            overall = "PASS"
        return {
            "schema_version": SCHEMA_VERSION,
            "timestamp_utc": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
            "mode": self.mode,
            "overall": overall,
            "checks": [check.as_dict() for check in self.checks],
            "summary": {
                "counts": counts,
                "inspection_errors": self.inspection_errors,
            },
        }


def _read_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError as exc:
        raise PreflightError(f"Unable to read required source file: {path.name}") from exc


def _property_default(properties: str, key: str, suffix: str = "") -> str:
    matches = re.findall(r"^" + re.escape(key) + r"=(.*)$", properties, re.MULTILINE)
    if len(matches) != 1:
        raise PreflightError(f"Expected exactly one source property: {key}")
    raw = matches[0]
    placeholder = re.fullmatch(r"\$\{[A-Za-z0-9_]+:(.*)\}" + re.escape(suffix), raw)
    if placeholder:
        return placeholder.group(1)
    if suffix and raw.endswith(suffix):
        raw = raw[:-len(suffix)]
    if "${" in raw or "}" in raw:
        raise PreflightError(f"Unsupported source property expression: {key}")
    return raw


def load_source_settings(repository_root: Path) -> SourceSettings:
    properties = _read_text(repository_root / "src" / "main" / "resources" / "application.properties")
    storage = _read_text(repository_root / "src" / "main" / "java" / "com" / "hsmibot" /
                         "media" / "service" / "LocalMediaStorage.java")
    deployment = _read_text(repository_root / "deploy" / "deploy_backend.py")
    dockerfile = _read_text(repository_root / "Dockerfile")

    def number(key: str, suffix: str = "") -> int:
        value = _property_default(properties, key, suffix)
        try:
            return int(value)
        except ValueError as exc:
            raise PreflightError(f"Source property {key} is not an integer") from exc

    object_match = re.search(r"this\.objects\s*=\s*this\.root\.resolve\(\"([^\"]+)\"\)", storage)
    staging_match = re.search(
        r"this\.staging\s*=.*?this\.root\.resolve\(\"([^\"]+)\"\)", storage, re.DOTALL
    )
    target_match = re.search(r'^\s*target\s*=\s*"([^"]+)"', deployment, re.MULTILINE)
    workdirs = re.findall(r"^\s*WORKDIR\s+(\S+)", dockerfile, re.MULTILINE)
    user_match = re.search(r"^\s*USER\s+(\S+)", dockerfile, re.MULTILINE)
    provider_match = re.search(
        r'env\.update\(MEDIA_STORAGE_PROVIDER="([^"]+)"', deployment
    )
    if not all((object_match, staging_match, target_match, workdirs, user_match, provider_match)):
        raise PreflightError("Could not derive the storage layout from tracked source")

    provider = _property_default(properties, "app.media.storage-provider")
    app_root_default = _property_default(properties, "app.media.local.root")
    staging_default = _property_default(properties, "app.media.local.staging")
    container_workdir = workdirs[-1]
    mount_target = PurePosixPath(target_match.group(1))

    object_directory = object_match.group(1)
    staging_directory = staging_match.group(1)
    if staging_default:
        configured_staging = PurePosixPath(staging_default)
        if not configured_staging.is_absolute():
            configured_staging = PurePosixPath(container_workdir, configured_staging)
        configured_staging = PurePosixPath(posixpath.normpath(str(configured_staging)))
        try:
            relative_staging = configured_staging.relative_to(mount_target)
        except ValueError as exc:
            raise PreflightError("Configured staging path is outside the media bind mount") from exc
        staging_directory = str(relative_staging)
    staging_path = PurePosixPath(staging_directory)
    object_path = PurePosixPath(object_directory)
    if (staging_path.is_absolute() or object_path.is_absolute()
            or ".." in staging_path.parts or ".." in object_path.parts
            or staging_path == PurePosixPath(".") or object_path == PurePosixPath(".")
            or staging_path == object_path
            or staging_path.parts[:len(object_path.parts)] == object_path.parts):
        raise PreflightError("Source storage layout is invalid or unsafe")

    return SourceSettings(
        provider=provider,
        deployment_provider=provider_match.group(1),
        app_root_default=app_root_default,
        staging_default=staging_default,
        max_upload_bytes=number("app.media.max-size"),
        multipart_max_upload_bytes=number("spring.servlet.multipart.max-file-size", "B"),
        quota_bytes=number("app.media.max-total-bytes"),
        free_space_reserve_bytes=number("app.media.min-free-bytes"),
        max_concurrent_uploads=number("app.media.max-concurrent-uploads"),
        object_directory=object_directory,
        staging_directory=staging_directory,
        container_workdir=container_workdir,
        container_mount_target=str(mount_target),
        container_user=user_match.group(1),
        hard_link_publication=bool(re.search(
            r"Files\.createLink\s*\(\s*target\s*,\s*temp\s*\)", storage
        )),
    )


def load_deployment_config(config_path: Path) -> dict[str, Any]:
    try:
        with config_path.open("r", encoding="utf-8") as stream:
            value = json.load(stream)
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        raise PreflightError("Unable to read deployment configuration JSON") from exc
    if not isinstance(value, dict):
        raise PreflightError("Deployment configuration must be a JSON object")
    return value


def validate_configuration(config: dict[str, Any], source: SourceSettings, report: Report) -> Path | None:
    missing = MEDIA_CONFIG_KEYS - config.keys()
    if missing:
        report.add("config.required_fields", "FAIL", "Missing media configuration field(s)")
    else:
        report.add("config.required_fields", "PASS", "Required media configuration fields are present")

    report.add(
        "config.provider",
        "PASS" if source.provider.upper() == source.deployment_provider.upper() == "LOCAL_VPS" else "FAIL",
        f"Tracked Spring provider={source.provider}; deployment provider={source.deployment_provider}",
    )
    report.add(
        "config.runtime_overrides",
        "WARN",
        "Environment files and container environment are not inspected; runtime property overrides may differ",
    )
    raw_root = config.get("media_storage_host_root")
    root: Path | None = None
    if isinstance(raw_root, str) and raw_root.strip():
        candidate = Path(raw_root)
        if candidate.is_absolute():
            root = candidate
            report.add("config.host_root", "PASS", "Host media storage root is configured as an absolute path")
        else:
            report.add("config.host_root", "FAIL", "Host media storage root must be absolute")
    else:
        report.add("config.host_root", "FAIL", "Host media storage root is not configured")

    raw_container = config.get("container")
    if isinstance(raw_container, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", raw_container):
        report.add("config.container", "PASS", "Backend container name is configured")
    else:
        report.add("config.container", "FAIL", "Backend container name is missing or invalid")

    layout_ok = (source.object_directory not in ("", ".", "..")
                 and source.staging_directory not in ("", ".", "..")
                 and source.object_directory != source.staging_directory)
    report.add(
        "config.layout",
        "PASS" if layout_ok else "FAIL",
        f"Source layout: {source.object_directory}/ and {source.staging_directory}/ under the host root",
    )
    container_root = PurePosixPath(source.container_workdir, source.app_root_default)
    container_root = PurePosixPath(posixpath.normpath(str(container_root)))
    mapping_ok = container_root == PurePosixPath(source.container_mount_target)
    report.add(
        "config.container_path",
        "PASS" if mapping_ok else "FAIL",
        f"Source container media root {container_root} matches bind target {source.container_mount_target}"
        if mapping_ok else "Spring media root does not match the deployment bind target",
    )

    limits = (
        ("config.max_upload", source.max_upload_bytes > 0, "Maximum upload size must be positive"),
        ("config.upload_size_consistency", source.max_upload_bytes == source.multipart_max_upload_bytes,
         "Media storage and multipart maximum upload sizes must agree"),
        ("config.quota", source.quota_bytes > 0, "Media quota must be positive"),
        ("config.reserve", source.free_space_reserve_bytes >= 0, "Free-space reserve must be non-negative"),
        ("config.concurrent_uploads", source.max_concurrent_uploads > 0,
         "Maximum concurrent upload limit must be positive"),
        ("config.upload_within_quota", source.max_upload_bytes <= source.quota_bytes,
         "Maximum upload size must not exceed the media quota"),
    )
    for check_id, passed, message in limits:
        report.add(check_id, "PASS" if passed else "FAIL", message)
    report.add(
        "config.limits_source",
        "PASS",
        f"Resolved from tracked Spring properties: max upload {source.max_upload_bytes} B; "
        f"quota {source.quota_bytes} B; reserve {source.free_space_reserve_bytes} B; "
        f"concurrent uploads {source.max_concurrent_uploads}",
    )
    return root


def _is_beneath(path: Path, root: Path) -> bool:
    try:
        path.relative_to(root)
        return path != root
    except ValueError:
        return False


def _contains_symlink(path: Path) -> bool:
    absolute = Path(os.path.abspath(path))
    current = Path(absolute.anchor)
    for part in absolute.parts[1:]:
        current = current / part
        try:
            if current.is_symlink():
                return True
        except OSError:
            return False
    return False


def inspect_directories(root: Path, object_name: str, staging_name: str, report: Report) -> tuple[Path, Path]:
    root_absolute = Path(os.path.abspath(root))
    object_path = root_absolute / object_name
    staging_path = root_absolute / staging_name
    try:
        root_resolved = root_absolute.resolve(strict=False)
        object_resolved = object_path.resolve(strict=False)
        staging_resolved = staging_path.resolve(strict=False)
    except (OSError, RuntimeError):
        report.add(
            "paths.containment", "FAIL",
            "An expected storage path could not be resolved safely; inspect for a symlink loop",
        )
        symlink_found = any(_contains_symlink(path) for path in (root_absolute, object_path, staging_path))
        report.add(
            "paths.symlinks",
            "FAIL" if symlink_found else "UNKNOWN",
            "A symlink was found in the configured storage paths"
            if symlink_found else "Symlink safety could not be established while resolving storage paths",
        )
        for check_id, path in (("directories.root", root_absolute),
                               ("directories.objects", object_path),
                               ("directories.staging", staging_path)):
            try:
                if path.is_symlink():
                    report.add(check_id, "FAIL", f"Expected a real directory, not a symlink: {path}")
                elif path.is_dir():
                    report.add(check_id, "PASS", f"Required directory exists: {path}")
                else:
                    report.add(check_id, "FAIL", f"Required directory is missing or not a directory: {path}")
            except (OSError, RuntimeError):
                report.add(check_id, "UNKNOWN", "Directory state could not be inspected safely")
        return object_path, staging_path

    contained = (_is_beneath(object_resolved, root_resolved)
                 and _is_beneath(staging_resolved, root_resolved))
    report.add(
        "paths.containment",
        "PASS" if contained else "FAIL",
        "Expected object and staging paths resolve beneath the configured root"
        if contained else "An expected storage path resolves outside the configured root",
    )
    symlink_found = (_contains_symlink(root_absolute) or _contains_symlink(object_path)
                     or _contains_symlink(staging_path))
    report.add(
        "paths.symlinks",
        "FAIL" if symlink_found else "PASS",
        "Unexpected symlink found in the configured root path or expected storage directories"
        if symlink_found else "No symlinks found in the configured root path or expected storage directories",
    )

    for check_id, path in (("directories.root", root_absolute),
                           ("directories.objects", object_path),
                           ("directories.staging", staging_path)):
        try:
            symlink = path.is_symlink()
            exists = True if symlink else path.exists()
            is_directory = not symlink and path.is_dir()
        except (OSError, RuntimeError):
            exists = False
            is_directory = False
        if not exists:
            report.add(check_id, "FAIL", f"Required directory is missing: {path}")
        elif not is_directory:
            report.add(check_id, "FAIL", f"Expected a real directory, not a symlink or file: {path}")
        else:
            report.add(check_id, "PASS", f"Required directory exists: {path}")
    return object_path, staging_path


def check_host_permissions(paths: tuple[Path, ...], report: Report) -> None:
    details: list[str] = []
    access_ok = True
    for path in paths:
        try:
            info = path.stat(follow_symlinks=False)
        except OSError:
            report.add("permissions.host", "UNKNOWN", "Owner, mode, or effective access could not be inspected")
            return
        mode = stat.S_IMODE(info.st_mode)
        if hasattr(os, "supports_effective_ids") and os.access in os.supports_effective_ids:
            allowed = os.access(path, os.R_OK | os.W_OK | os.X_OK, effective_ids=True)
        else:
            allowed = os.access(path, os.R_OK | os.W_OK | os.X_OK)
        access_ok = access_ok and allowed
        details.append(
            f"{path.name}: uid={info.st_uid}, gid={info.st_gid}, mode={mode:04o}, "
            f"executing-user-rwx={'yes' if allowed else 'no'}"
        )
    report.add(
        "permissions.host",
        "PASS" if access_ok else "FAIL",
        "; ".join(details),
    )


def _decode_mount_field(value: str) -> str:
    return re.sub(r"\\([0-7]{3})", lambda match: chr(int(match.group(1), 8)), value)


def parse_mountinfo(text: str) -> list[dict[str, Any]]:
    mounts: list[dict[str, Any]] = []
    for line in text.splitlines():
        if " - " not in line:
            continue
        left, right = line.split(" - ", 1)
        fields = left.split()
        super_fields = right.split()
        if len(fields) < 6 or len(super_fields) < 3:
            continue
        options = set(fields[5].split(",")) | set(super_fields[2].split(","))
        mounts.append({
            "target": _decode_mount_field(fields[4]),
            "source": _decode_mount_field(super_fields[1]),
            "filesystem": super_fields[0],
            "options": sorted(options),
        })
    return mounts


def _mount_for_path(path: Path, mounts: list[dict[str, Any]]) -> dict[str, Any] | None:
    resolved = Path(os.path.realpath(path))
    candidates: list[tuple[int, dict[str, Any]]] = []
    for mount in mounts:
        target = Path(mount["target"])
        try:
            resolved.relative_to(target)
            candidates.append((len(str(target)), mount))
        except ValueError:
            continue
    return max(candidates, key=lambda candidate: candidate[0])[1] if candidates else None


def inspect_filesystem(root: Path, source: SourceSettings, report: Report) -> None:
    if not hasattr(os, "statvfs"):
        report.error("filesystem.capacity", "Filesystem capacity statistics require a Linux/Unix host")
        report.error("filesystem.mount", "Mount metadata is unavailable on this host")
        return
    try:
        stats = os.statvfs(root)
    except OSError:
        report.error("filesystem.capacity", "Could not read filesystem capacity statistics")
        report.error("filesystem.mount", "Could not inspect filesystem mount metadata")
        return
    total_bytes = stats.f_blocks * stats.f_frsize
    used_bytes = total_bytes - stats.f_bfree * stats.f_frsize
    available_bytes = stats.f_bavail * stats.f_frsize
    total_inodes = stats.f_files
    used_inodes = total_inodes - stats.f_ffree
    available_inodes = getattr(stats, "f_favail", stats.f_ffree)

    required = source.quota_bytes + source.free_space_reserve_bytes
    capacity_status = "PASS" if available_bytes >= required else "FAIL"
    report.add(
        "filesystem.capacity",
        capacity_status,
        f"total={total_bytes} B; used={used_bytes} B; available-to-user={available_bytes} B; "
        f"required quota+reserve={source.quota_bytes}+{source.free_space_reserve_bytes}={required} B",
    )
    report.add(
        "filesystem.inodes",
        "FAIL" if available_inodes == 0 else "PASS",
        f"total={total_inodes}; used={used_inodes}; available={available_inodes}",
    )
    headroom = source.max_concurrent_uploads * source.max_upload_bytes
    report.add(
        "filesystem.staging_headroom",
        "PASS",
        f"Theoretical concurrent staging headroom={headroom} B "
        f"({source.max_concurrent_uploads} x {source.max_upload_bytes} B); not added to quota+reserve",
    )

    try:
        mountinfo = Path("/proc/self/mountinfo").read_text(encoding="utf-8")
        mount = _mount_for_path(root, parse_mountinfo(mountinfo))
    except OSError:
        mount = None
    if mount is None:
        report.error("filesystem.mount", "Could not identify the mount containing the media root")
    else:
        options = ",".join(mount["options"])
        read_only = "ro" in mount["options"]
        report.add(
            "filesystem.mount",
            "FAIL" if read_only else "PASS",
            f"type={mount['filesystem']}; source={mount['source']}; target={mount['target']}; "
            f"options={options}; status={'read-only' if read_only else 'read-write'}",
        )

    object_path = root / source.object_directory
    staging_path = root / source.staging_directory
    try:
        same_device = object_path.stat(follow_symlinks=False).st_dev == staging_path.stat(follow_symlinks=False).st_dev
    except OSError:
        report.add("filesystem.same_device", "UNKNOWN", "Could not compare object and staging device IDs")
    else:
        if source.hard_link_publication:
            report.add(
                "filesystem.same_device",
                "PASS" if same_device else "FAIL",
                "Objects and staging share a device as required for hard-link publication"
                if same_device else "Objects and staging are on different devices; hard-link publication will fail",
            )
        else:
            report.add(
                "filesystem.same_device",
                "WARN",
                "Source does not require hard-link publication; object and staging device equality is informational",
            )


def _docker_inspect(container: str) -> tuple[dict[str, Any] | None, str | None]:
    template = ('{{json .Mounts}}|{{.State.Status}}|{{.Config.User}}|{{.Name}}|'
                '{{index .Config.Labels "com.hsmibot.backend"}}')
    try:
        result = subprocess.run(
            ["docker", "inspect", "--format", template, container],
            check=False, capture_output=True, text=True, timeout=15,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None, "Docker inspection could not be executed"
    if result.returncode != 0:
        return None, "Docker inspection failed or the configured container is unavailable"
    fields = result.stdout.strip().split("|", 4)
    if len(fields) != 5:
        return None, "Docker returned incomplete restricted mount metadata"
    try:
        mounts = json.loads(fields[0])
    except json.JSONDecodeError:
        return None, "Docker returned invalid mount metadata"
    if not isinstance(mounts, list):
        return None, "Docker returned an invalid mount list"
    return {
        "mounts": mounts,
        "state": fields[1],
        "user": fields[2],
        "name": fields[3],
        "backend_label": fields[4],
    }, None


def _check_runtime_access(
    container: str, user: str, paths: tuple[str, ...]
) -> tuple[str, str, bool]:
    access_test = (
        'for path do test -d "$path" && test -r "$path" && '
        'test -w "$path" && test -x "$path" || exit 1; done'
    )
    try:
        result = subprocess.run(
            ["docker", "exec", "--user", user, container, "sh", "-c", access_test, "sh", *paths],
            check=False, capture_output=True, text=True, timeout=15,
        )
    except (OSError, subprocess.TimeoutExpired):
        return "UNKNOWN", "Container access check could not be executed", True
    if result.returncode == 0:
        return "PASS", f"Configured container user {user} can read/write/search all expected media directories", False
    if result.returncode in {126, 127}:
        return "UNKNOWN", "A suitable shell is unavailable for a non-mutating access check", False
    return "FAIL", f"Configured container user {user} cannot read/write/search all expected media directories", False


def inspect_runtime(
    config: dict[str, Any], root: Path | None, source: SourceSettings,
    container_override: str | None, report: Report,
) -> None:
    container = container_override or config.get("container")
    if not isinstance(container, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", container):
        report.add("runtime.container", "FAIL", "No configured Backend container name is available")
        return
    inspected, error = _docker_inspect(container)
    if error:
        report.error("runtime.docker_inspect", error)
        report.add("runtime.bind_mount", "UNKNOWN", "Bind mount metadata is unavailable")
        report.add("runtime.container_state", "UNKNOWN", "Container state is unavailable")
        report.add("runtime.container_user", "UNKNOWN", "Container user is unavailable")
        report.add("runtime.application_access", "UNKNOWN", "Application-user access could not be established")
        return
    assert inspected is not None
    expected_name = "/" + container.lstrip("/")
    actual_name = inspected["name"]
    name_ok = actual_name == expected_name and inspected["backend_label"] == "true"
    report.add(
        "runtime.container",
        "PASS" if name_ok else "FAIL",
        "Configured name and Backend label identify the Backend container"
        if name_ok else "Container name or Backend label does not identify the configured Backend",
    )
    running = inspected["state"] == "running"
    report.add(
        "runtime.container_state",
        "PASS" if running else "FAIL",
        f"Container state={inspected['state'] or 'unknown'}",
    )
    actual_user = inspected["user"]
    user_ok = actual_user == source.container_user
    report.add(
        "runtime.container_user",
        "PASS" if user_ok else "FAIL",
        f"Configured user={actual_user or '<root>'}; Dockerfile user={source.container_user}",
    )

    mount = next((item for item in inspected["mounts"]
                  if isinstance(item, dict) and item.get("Destination") == source.container_mount_target), None)
    if mount is None:
        report.add("runtime.bind_mount", "FAIL", "Expected media destination is not mounted in the container")
    else:
        mount_type_ok = mount.get("Type") == "bind"
        source_ok = bool(root and isinstance(mount.get("Source"), str)
                         and Path(os.path.realpath(mount["Source"])) == Path(os.path.realpath(root)))
        destination_ok = mount.get("Destination") == source.container_mount_target
        read_write = mount.get("RW") is True
        passed = mount_type_ok and source_ok and destination_ok and read_write
        report.add(
            "runtime.bind_mount",
            "PASS" if passed else "FAIL",
            f"type={mount.get('Type', 'unknown')}; source-match={'yes' if source_ok else 'no'}; "
            f"destination={mount.get('Destination', 'unknown')}; "
            f"mode={'read-write' if read_write else 'read-only'}",
        )

    if not running or not user_ok or not name_ok or mount is None:
        report.add("runtime.application_access", "UNKNOWN", "Container access prerequisites were not satisfied")
    else:
        access_paths = (
            source.container_mount_target,
            str(PurePosixPath(source.container_mount_target, source.object_directory)),
            str(PurePosixPath(source.container_mount_target, source.staging_directory)),
        )
        status, message, is_error = _check_runtime_access(container, actual_user, access_paths)
        if is_error:
            report.inspection_errors += 1
        report.add("runtime.application_access", status, message)


def run_preflight(
    config_path: Path, mode: str, container_override: str | None = None,
    repository_root: Path | None = None,
) -> tuple[Report, dict[str, Any] | None]:
    report = Report(mode)
    repository_root = repository_root or Path(__file__).resolve().parents[1]
    try:
        config = load_deployment_config(config_path)
        source = load_source_settings(repository_root)
    except PreflightError as exc:
        report.error("input.configuration", str(exc))
        return report, None

    root = validate_configuration(config, source, report)
    if mode in {"host", "all"} and root is not None:
        objects, staging = inspect_directories(
            root, source.object_directory, source.staging_directory, report
        )
        paths_safe = (
            next(check.status for check in report.checks if check.check_id == "paths.containment") == "PASS"
            and next(check.status for check in report.checks if check.check_id == "paths.symlinks") == "PASS"
        )
        existing_dirs = tuple(
            path for path in (root, objects, staging)
            if not path.is_symlink() and path.is_dir()
        ) if paths_safe else ()
        if paths_safe and len(existing_dirs) == 3:
            check_host_permissions(existing_dirs, report)
        else:
            report.add(
                "permissions.host", "UNKNOWN",
                "Host permissions cannot be checked safely until paths are contained and directories exist",
            )
        report.add(
            "permissions.application_user",
            "UNKNOWN",
            "Host-only checks cannot establish access for the configured container user",
        )
        if paths_safe and root.is_dir() and not root.is_symlink() and not _contains_symlink(root):
            inspect_filesystem(root, source, report)
        else:
            report.add("filesystem.capacity", "UNKNOWN", "Capacity cannot be checked because the storage root is unavailable")
            report.add("filesystem.inodes", "UNKNOWN", "Inodes cannot be checked because the storage root is unavailable")
            report.add("filesystem.mount", "UNKNOWN", "Mount metadata cannot be checked because the storage root is unavailable")
            report.add("filesystem.same_device", "UNKNOWN", "Device IDs cannot be checked because required directories are unavailable")
    if mode in {"runtime", "all"}:
        inspect_runtime(config, root, source, container_override, report)
    return report, config


class _ArgumentParser(argparse.ArgumentParser):
    def error(self, message: str) -> None:
        raise UsageError(message)


def main(argv: list[str] | None = None) -> int:
    parser = _ArgumentParser(description="Read-only Backend Local VPS media storage preflight")
    parser.add_argument("--config", required=True, help="Version-controlled deployment JSON configuration")
    parser.add_argument("--mode", choices=("host", "runtime", "all"), required=True)
    parser.add_argument("--container", help="Override the configured Backend container name")
    parser.add_argument("--format", choices=("human", "json"), default="human")
    try:
        args = parser.parse_args(argv)
    except UsageError as exc:
        print(f"CLI error: {exc}", file=sys.stderr)
        return 3

    report, _ = run_preflight(Path(args.config), args.mode, args.container)
    result = report.as_dict()
    if args.format == "json":
        print(json.dumps(result, indent=2, sort_keys=True))
    else:
        print(f"Media storage preflight: {result['overall']} (mode={args.mode})")
        for check in result["checks"]:
            print(f"{check['status']:<7} {check['id']}: {check['message']}")
        counts = result["summary"]["counts"]
        print("Summary: " + ", ".join(f"{key}={value}" for key, value in counts.items()))

    if result["summary"]["counts"]["FAIL"]:
        return 1
    if report.inspection_errors:
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
