"""Unit and disposable-filesystem tests for media_storage_preflight."""

from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from types import SimpleNamespace
from io import StringIO
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "media_storage_preflight.py"
SPEC = importlib.util.spec_from_file_location("media_storage_preflight", SCRIPT)
preflight = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
sys.modules[SPEC.name] = preflight
SPEC.loader.exec_module(preflight)


class MediaStoragePreflightTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "media"
        self.root.mkdir()
        (self.root / "objects").mkdir()
        (self.root / ".staging").mkdir()
        self.settings = preflight.SourceSettings(
            provider="LOCAL_VPS",
            deployment_provider="LOCAL_VPS",
            app_root_default="./var/media",
            staging_default="",
            max_upload_bytes=25 * 1024 * 1024,
            multipart_max_upload_bytes=25 * 1024 * 1024,
            quota_bytes=5 * 1024 * 1024 * 1024,
            free_space_reserve_bytes=5 * 1024 * 1024 * 1024,
            max_concurrent_uploads=3,
            object_directory="objects",
            staging_directory=".staging",
            container_workdir="/app",
            container_mount_target="/app/var/media",
            container_user="hsmibot",
            hard_link_publication=True,
        )
        self.config = {
            "media_storage_host_root": str(self.root),
            "container": "hsmibot-be",
        }

    def test_valid_configuration_uses_source_values(self) -> None:
        report = preflight.Report("host")
        root = preflight.validate_configuration(self.config, self.settings, report)
        self.assertEqual(root, self.root)
        self.assertTrue(all(check.status == "PASS" for check in report.checks
                            if check.check_id != "config.runtime_overrides"))
        self.assertEqual(
            "WARN",
            next(check.status for check in report.checks if check.check_id == "config.runtime_overrides"),
        )

    def test_wrong_provider_fails(self) -> None:
        report = preflight.Report("host")
        wrong = self.settings.__class__(**{**self.settings.__dict__, "provider": "S3"})
        preflight.validate_configuration(self.config, wrong, report)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "config.provider"))

    def test_missing_storage_root_fails_and_is_not_created(self) -> None:
        missing = self.root / "not-created"
        config = {**self.config, "media_storage_host_root": str(missing)}
        report = preflight.Report("host")
        root = preflight.validate_configuration(config, self.settings, report)
        self.assertEqual(missing, root)
        preflight.inspect_directories(root, "objects", ".staging", report)
        self.assertFalse(missing.exists())
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "directories.root"))

    def test_missing_objects_and_staging_fail_without_creation(self) -> None:
        (self.root / "objects").rmdir()
        (self.root / ".staging").rmdir()
        report = preflight.Report("host")
        preflight.inspect_directories(self.root, "objects", ".staging", report)
        self.assertFalse((self.root / "objects").exists())
        self.assertFalse((self.root / ".staging").exists())
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "directories.objects"))
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "directories.staging"))

    def test_unexpected_symlink_fails(self) -> None:
        (self.root / ".staging").rmdir()
        target = Path(self.temp.name) / "elsewhere"
        target.mkdir()
        (self.root / ".staging").symlink_to(target, target_is_directory=True)
        report = preflight.Report("host")
        preflight.inspect_directories(self.root, "objects", ".staging", report)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "paths.symlinks"))

    def test_symlink_loop_is_reported_without_crashing(self) -> None:
        (self.root / ".staging").rmdir()
        staging = self.root / ".staging"
        staging.symlink_to(staging, target_is_directory=True)
        report = preflight.Report("host")
        resolve = Path.resolve

        def resolve_with_loop(path: Path, *args, **kwargs):
            if path == staging:
                raise RuntimeError("symlink loop")
            return resolve(path, *args, **kwargs)

        with patch.object(preflight.Path, "resolve", resolve_with_loop):
            preflight.inspect_directories(self.root, "objects", ".staging", report)
        statuses = {check.check_id: check.status for check in report.checks}
        self.assertEqual("FAIL", statuses["paths.containment"])
        self.assertEqual("FAIL", statuses["paths.symlinks"])
        self.assertEqual("FAIL", statuses["directories.staging"])

    def test_path_escape_fails(self) -> None:
        report = preflight.Report("host")
        preflight.inspect_directories(self.root, "../outside", ".staging", report)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "paths.containment"))

    def test_same_device_and_different_device(self) -> None:
        report = preflight.Report("host")
        with patch.object(preflight.os, "statvfs", create=True, return_value=self.fake_statvfs()):
            with patch.object(preflight.Path, "read_text", return_value=self.mountinfo()):
                preflight.inspect_filesystem(self.root, self.settings, report)
        self.assertEqual("PASS", next(c.status for c in report.checks if c.check_id == "filesystem.same_device"))

        real_stat = Path.stat

        def fake_stat(path: Path, *args, **kwargs):
            if path == self.root / "objects":
                return SimpleNamespace(st_dev=1)
            if path == self.root / ".staging":
                return SimpleNamespace(st_dev=2)
            return real_stat(path, *args, **kwargs)

        report = preflight.Report("host")
        with patch.object(preflight.Path, "stat", fake_stat):
            with patch.object(preflight.os, "statvfs", create=True, return_value=self.fake_statvfs()):
                with patch.object(preflight.Path, "read_text", return_value=self.mountinfo()):
                    preflight.inspect_filesystem(self.root, self.settings, report)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "filesystem.same_device"))

    def fake_statvfs(self, *, available_bytes: int = 20 * 1024**3, free_inodes: int = 100):
        block_size = 4096
        total_bytes = 40 * 1024**3
        return SimpleNamespace(
            f_bsize=block_size,
            f_frsize=block_size,
            f_blocks=total_bytes // block_size,
            f_bfree=(total_bytes - available_bytes) // block_size,
            f_bavail=available_bytes // block_size,
            f_files=100000,
            f_ffree=free_inodes,
            f_favail=free_inodes,
        )

    def mountinfo(self, readonly: bool = False) -> str:
        options = "ro" if readonly else "rw"
        return f"36 25 8:1 / {self.root} {options},relatime - ext4 /dev/vda1 {options}\n"

    def filesystem_checks(self, available_bytes: int, free_inodes: int = 100, readonly: bool = False):
        report = preflight.Report("host")
        with patch.object(preflight.os, "statvfs", create=True,
                          return_value=self.fake_statvfs(available_bytes=available_bytes, free_inodes=free_inodes)):
            with patch.object(preflight.Path, "read_text", return_value=self.mountinfo(readonly)):
                preflight.inspect_filesystem(self.root, self.settings, report)
        return report

    def test_available_bytes_below_quota_plus_reserve_fails(self) -> None:
        report = self.filesystem_checks(9 * 1024**3)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "filesystem.capacity"))

    def test_sufficient_available_bytes_pass(self) -> None:
        report = self.filesystem_checks(11 * 1024**3)
        self.assertEqual("PASS", next(c.status for c in report.checks if c.check_id == "filesystem.capacity"))

    def test_zero_available_inodes_fails(self) -> None:
        report = self.filesystem_checks(11 * 1024**3, free_inodes=0)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "filesystem.inodes"))

    def test_read_only_filesystem_mount_fails(self) -> None:
        report = self.filesystem_checks(11 * 1024**3, readonly=True)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "filesystem.mount"))

    def test_wrong_docker_source_fails(self) -> None:
        self.assert_docker_mount_failure(source="/unexpected/media", destination="/app/var/media", rw=True)

    def test_wrong_docker_destination_fails(self) -> None:
        self.assert_docker_mount_failure(source=str(self.root), destination="/wrong", rw=True)

    def test_read_only_docker_bind_fails(self) -> None:
        self.assert_docker_mount_failure(source=str(self.root), destination="/app/var/media", rw=False)

    def test_runtime_bind_and_application_access_pass(self) -> None:
        inspected = {
            "mounts": [{"Type": "bind", "Source": str(self.root),
                        "Destination": "/app/var/media", "RW": True}],
            "state": "running", "user": "hsmibot", "name": "/hsmibot-be", "backend_label": "true",
        }
        with patch.object(preflight, "_docker_inspect", return_value=(inspected, None)):
            with patch.object(preflight, "_check_runtime_access",
                              return_value=("PASS", "access confirmed", False)):
                report = preflight.Report("runtime")
                preflight.inspect_runtime(self.config, self.root, self.settings, None, report)
        statuses = {check.check_id: check.status for check in report.checks}
        self.assertEqual("PASS", statuses["runtime.container"])
        self.assertEqual("PASS", statuses["runtime.bind_mount"])
        self.assertEqual("PASS", statuses["runtime.application_access"])

    def test_runtime_access_checks_all_directories_without_mutation(self) -> None:
        paths = ("/app/var/media", "/app/var/media/objects", "/app/var/media/.staging")
        result = SimpleNamespace(returncode=0)
        with patch.object(preflight.subprocess, "run", return_value=result) as run:
            status, _, is_error = preflight._check_runtime_access("test-container", "hsmibot", paths)
        self.assertEqual("PASS", status)
        self.assertFalse(is_error)
        command = run.call_args.args[0]
        self.assertEqual(list(paths), command[-len(paths):])
        self.assertIn('test -d "$path"', command[7])
        self.assertIn('test -r "$path"', command[7])
        self.assertIn('test -w "$path"', command[7])
        self.assertIn('test -x "$path"', command[7])
        self.assertNotIn("touch", command[7])
        self.assertNotIn("mkdir", command[7])

    def test_runtime_access_failure_and_missing_shell_statuses(self) -> None:
        paths = ("/app/var/media", "/app/var/media/objects", "/app/var/media/.staging")
        for returncode, expected in ((1, "FAIL"), (126, "UNKNOWN"), (127, "UNKNOWN")):
            with self.subTest(returncode=returncode):
                with patch.object(preflight.subprocess, "run",
                                  return_value=SimpleNamespace(returncode=returncode)):
                    status, _, _ = preflight._check_runtime_access("test-container", "hsmibot", paths)
                self.assertEqual(expected, status)

    def assert_docker_mount_failure(self, source: str, destination: str, rw: bool) -> None:
        inspected = {
            "mounts": [{"Type": "bind", "Source": source, "Destination": destination, "RW": rw}],
            "state": "running", "user": "hsmibot", "name": "/hsmibot-be", "backend_label": "true",
        }
        with patch.object(preflight, "_docker_inspect", return_value=(inspected, None)):
            with patch.object(preflight, "_check_runtime_access", return_value=("PASS", "ok", False)):
                report = preflight.Report("runtime")
                preflight.inspect_runtime(self.config, self.root, self.settings, None, report)
        self.assertEqual("FAIL", next(c.status for c in report.checks if c.check_id == "runtime.bind_mount"))

    def test_json_result_formatting_and_exit_codes(self) -> None:
        report = preflight.Report("host")
        report.add("test.pass", "PASS", "safe")
        parsed = json.loads(json.dumps(report.as_dict()))
        self.assertEqual({"schema_version", "timestamp_utc", "mode", "overall", "checks", "summary"}, set(parsed))
        self.assertEqual({"id", "status", "message"}, set(parsed["checks"][0]))
        output = StringIO()
        with patch.object(preflight, "run_preflight", return_value=(report, {})):
            with redirect_stdout(output):
                self.assertEqual(
                    0,
                    preflight.main(["--config", "unused.json", "--mode", "host", "--format", "json"]),
                )
        self.assertIn('"schema_version": "1"', output.getvalue())

        report.add("test.fail", "FAIL", "expected failure")
        with patch.object(preflight, "run_preflight", return_value=(report, {})):
            with redirect_stdout(StringIO()):
                self.assertEqual(1, preflight.main(["--config", "unused.json", "--mode", "host"]))

        report.inspection_errors = 1
        report.checks.pop()
        with patch.object(preflight, "run_preflight", return_value=(report, {})):
            with redirect_stdout(StringIO()):
                self.assertEqual(2, preflight.main(["--config", "unused.json", "--mode", "host"]))

        with redirect_stderr(StringIO()):
            self.assertEqual(3, preflight.main(["--mode", "host"]))

    def test_no_secret_leakage_and_no_real_path_mutation(self) -> None:
        secret = "sample-secret-never-print"
        config_path = Path(self.temp.name) / "config.json"
        config_path.write_text(json.dumps({**self.config, "password": secret}), encoding="utf-8")
        repo_root = Path(__file__).resolve().parents[2]
        with patch.object(preflight, "load_source_settings", return_value=self.settings):
            report, _ = preflight.run_preflight(config_path, "host", repository_root=repo_root)
        output = json.dumps(report.as_dict())
        self.assertNotIn(secret, output)
        self.assertTrue((self.root / "objects").is_dir())
        self.assertTrue((self.root / ".staging").is_dir())
        self.assertEqual([], list(self.root.iterdir())[2:])

    def test_source_configuration_is_derived_from_repository(self) -> None:
        repository_root = Path(__file__).resolve().parents[2]
        source = preflight.load_source_settings(repository_root)
        self.assertEqual("LOCAL_VPS", source.provider)
        self.assertEqual(25 * 1024 * 1024, source.max_upload_bytes)
        self.assertEqual(source.max_upload_bytes, source.multipart_max_upload_bytes)
        self.assertEqual(5 * 1024**3, source.quota_bytes)
        self.assertEqual(5 * 1024**3, source.free_space_reserve_bytes)
        self.assertEqual(3, source.max_concurrent_uploads)
        self.assertEqual("objects", source.object_directory)
        self.assertEqual(".staging", source.staging_directory)
        self.assertTrue(source.hard_link_publication)

    def test_docker_inspection_uses_restricted_format(self) -> None:
        mounts = [{"Type": "bind", "Source": str(self.root),
                   "Destination": "/app/var/media", "RW": True}]
        response = json.dumps(mounts) + "|running|hsmibot|/hsmibot-be|true\n"
        with patch.object(preflight.subprocess, "run", return_value=type(
                "Result", (), {"returncode": 0, "stdout": response})()) as run:
            inspected, error = preflight._docker_inspect("hsmibot-be")
        self.assertIsNone(error)
        self.assertEqual(mounts, inspected["mounts"])
        command = run.call_args.args[0]
        self.assertEqual(["docker", "inspect"], command[:2])
        self.assertNotIn(".Config.Env", command[3])

    @unittest.skipUnless(sys.platform == "linux", "Linux mount/statvfs integration test")
    def test_linux_disposable_filesystem_integration(self) -> None:
        config_path = Path(self.temp.name) / "preflight.json"
        config_path.write_text(json.dumps({
            "media_storage_host_root": str(self.root),
            "container": "hsmibot-be",
        }), encoding="utf-8")
        repository_root = Path(__file__).resolve().parents[2]
        report, _ = preflight.run_preflight(config_path, "host", repository_root=repository_root)
        checks = {check.check_id: check for check in report.checks}
        self.assertIn(checks["filesystem.mount"].status, {"PASS", "FAIL"})
        self.assertIn(checks["filesystem.capacity"].status, {"PASS", "FAIL"})
        self.assertIn("type=", checks["filesystem.mount"].message)
        self.assertTrue(self.root.is_dir())


if __name__ == "__main__":
    unittest.main()
