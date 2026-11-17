"""Offline failure paths: no real Docker, PostgreSQL, Flyway, curl, Git or MQTT.

The stateful fake fails if two command-owning Backend containers ever run. Pure
checks exercise the production plan, admission, configuration cloning and lock.
"""
import contextlib
import copy
import fcntl
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
from types import SimpleNamespace
import unittest
import subprocess
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("deploy_backend", Path(__file__).parents[1] / "deploy_backend.py")
deploy = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(deploy)
SHA = "a" * 40
PIN_FILE = Path(__file__).parents[1] / "mqtt-broker.conf"
BROKER = deploy.broker_pin(PIN_FILE)
PIN = BROKER["host"] + ":" + BROKER["ip"]
SECRET = "fictitious-password-do-not-print"


IMAGE_CONFIG = {"Env": ["PATH=/opt/java/openjdk/bin:/usr/bin", "JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=60"],
                "Entrypoint": ["java", "-jar", "/app/app.jar"], "WorkingDir": "/app", "User": "hsmibot",
                "Labels": {"org.opencontainers.image.ref.name": "ubuntu"}}


def container(identifier="old", image="hsmibot-be:previous", labels=None):
    return {"Id": identifier, "Name": "/hsmibot-be", "RestartCount": 0, "Image": "sha256:" + identifier,
            "State": {"Status": "running", "Running": True, "Restarting": False, "StartedAt": "2026-11-03T00:00:00Z"},
            "Config": {"Image": image, "Hostname": identifier[:12], "Entrypoint": ["java", "-jar", "/app/app.jar"],
                       "Env": [*IMAGE_CONFIG["Env"], "MAIL_PASSWORD=" + SECRET, "MQTT_ENABLED=true"],
                       "WorkingDir": "/app", "User": "hsmibot",
                       "Labels": {"org.opencontainers.image.ref.name": "ubuntu",
                                  **({"com.hsmibot.readiness": "v1"} if labels is None else labels)}},
            "HostConfig": {"RestartPolicy": {"Name": "unless-stopped", "MaximumRetryCount": 0},
                           "Binds": ["faces:/app/faces", "/private/ca:/app/ca:ro"],
                           "PortBindings": {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "8080"}]},
                           "ExtraHosts": ["other.example:10.0.0.1", PIN], "Memory": 1073741824,
                           "NetworkMode": "bridge", "AutoRemove": False},
            "NetworkSettings": {"Networks": {"bridge": {"IPAddress": "172.17.0.2", "EndpointID": "old-endpoint"}}}}


class FakeDeployment(deploy.Deployment):
    def __init__(self, root, failure=None, compatible=True, restorable=True):
        env_path = root / "app.env"
        env_path.write_text("MAIL_PASSWORD=" + SECRET + "\n")
        env_path.chmod(0o600)
        c = {"state_dir": str(root), "backup_dir": str(root / "backups"), "env_file": str(env_path),
             "backup_keep": 2, "allowed_config_sync_requests": [], "stability_seconds": 0,
             # Host-wide BuildKit lock, kept inside the fixture so the suite never touches
             # /var/lock and never serialises against a real deployment.
             "buildkit_lock_path": str(root / "buildkit.lock"),
             "buildkit_lock_build_seconds": 0, "buildkit_lock_cache_seconds": 0}
        super().__init__(c, SHA)
        self.calls = []
        self.failure = failure
        self.compatible = compatible
        self.restorable = restorable
        self.secrets = [SECRET]
        self.containers = {"old": container()}
        self.images = {}
        self.history = [{"installed_rank": 1, "version": "53", "checksum": 10, "success": True}]
        self.runtime = {"active_executions": 0, "pending_commands": 0, "enabled_schedules": 0,
                        "awaiting_analysis": 0, "sync_requests": []}

    def inspect(self, name):
        if name in self.containers:
            return copy.deepcopy(self.containers[name])
        return copy.deepcopy(next(c for c in self.containers.values() if c["Name"] == "/" + name))

    def preflight(self):
        self.calls.append(("preflight",))
        if self.failure == "preflight":
            raise deploy.DeployError("preflight failed " + SECRET)
        if self.failure == "old_stopped":
            self.containers["old"]["State"]["Running"] = False
        deploy.require(self.containers["old"]["State"]["Running"], "Old Backend is stopped")
        self.old = self.inspect("old")
        self.old_image = copy.deepcopy(IMAGE_CONFIG)
        self.schema = "public"
        self.broker = dict(BROKER)
        self.release = self.state_dir / "release"
        self.release.mkdir()
        self.migrations = {"53": {}, "54": {}}
        self.expected_version = "54"
        self.pending = ["54"]
        self.rollback_safe = self.compatible
        if not self.restorable:  # recreated by hand: verified bootstrap image/schema, no broker pin
            self.containers["old"]["HostConfig"]["ExtraHosts"] = ["other.example:10.0.0.1"]
            self.old = self.inspect("old")
        self.previous_restorable = self.restorable
        self.history_before = copy.deepcopy(self.history)
        self.env = {"MQTT_ENABLED": "true", "MAIL_PASSWORD": SECRET}
        import hashlib
        self.env_hash = hashlib.sha256(Path(self.c["env_file"]).read_bytes()).hexdigest()
        self.admission()
        self.flyway("info")
        self.flyway("validate", pending=True)
        self.log("DEPLOY_PREFLIGHT=PASS")

    def docker(self, *args, **kwargs):
        self.calls.append(tuple(args))
        op = args[0]
        if args[:2] == ("buildx", "build"):
            if self.failure == "build":
                raise deploy.DeployError("fake build failure")
            return "#8 CACHED\nbuild pass"
        if op == "update":
            self.containers[args[-1]]["HostConfig"]["RestartPolicy"]["Name"] = args[1].split("=", 1)[1]
        elif op == "stop":
            if self.failure == "stop_candidate" and args[-1] == "new":
                raise deploy.DeployError("cannot stop candidate")
            self.containers[args[-1]]["State"].update(Running=False, Status="exited")
        elif op == "start":
            self.containers[args[-1]]["State"].update(Running=True, Status="running")
            if sum(c["State"]["Running"] for c in self.containers.values() if c["Config"]["Image"].startswith("hsmibot-be:")) > 1:
                raise AssertionError("DUPLICATE MQTT CONSUMERS")
        elif op == "ps":
            return "\n".join(self.containers)
        elif op == "rm":
            return self.fake_remove(self.containers, args[-1], lambda c: c["State"]["Running"])
        elif args[:2] == ("image", "ls"):
            return "\n".join(self.images)
        elif args[:2] == ("image", "inspect"):
            if args[-1] not in self.images:
                raise deploy.DeployError("No such image")
            return json.dumps([self.images[args[-1]]])
        elif args[:2] == ("image", "rm"):
            return self.fake_remove(self.images, args[-1], lambda i: len(i["RepoTags"]) > 1 or any(
                c["Image"] == args[-1] for c in self.containers.values()))
        elif args[:2] == ("system", "df"):
            if self.failure == "system_df":
                raise deploy.DeployError("Command failed: docker exit=1")
            return "TYPE\tTOTAL\tACTIVE\tSIZE\tRECLAIMABLE\nImages\t4\t2\t900MB\t300MB\nBuild Cache\t12\t0\t1.5GB\t1.5GB\n"
        elif args[:2] == ("buildx", "prune"):
            if self.failure == "build_cache":
                raise deploy.DeployError("Command failed: docker exit=1")
            # Only the age pass fails, to prove the two passes succeed and fail independently.
            if self.failure == "build_cache_age" and "--filter" in args:
                raise deploy.DeployError("Command failed: docker exit=1")
            if self.failure == "build_cache_ceiling" and any(a.startswith("--max-used-space=") for a in args):
                raise deploy.DeployError("Command failed: docker exit=1")
            return "ID\tRECLAIMABLE\tSIZE\nTotal:\t1.5GB\n"
        elif op == "rename":
            self.containers[args[1]]["Name"] = "/" + args[2]
        elif op == "logs":
            return "fake startup error password=" + SECRET + " Bearer hidden-token-value"
        return ""

    def fake_remove(self, objects, identifier, refused):
        # Docker without --force: a running container, or an image in use or with several tags, is refused.
        if self.failure == "lock_probe":
            with (self.state_dir / "deploy.lock").open("a") as other:
                try:
                    fcntl.flock(other, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    self.lock_held_during_cleanup = False
                except BlockingIOError:
                    self.lock_held_during_cleanup = True
        if self.failure == "cleanup":
            raise deploy.DeployError("Command failed: docker exit=1")
        if self.failure == "vanish":
            objects.pop(identifier, None)  # deleted by someone else just before our call
        if identifier not in objects or refused(objects[identifier]):
            raise deploy.DeployError("Command failed: docker exit=1")
        del objects[identifier]
        return ""

    def pg(self, program, args=(), *, sql=None, output_file=None):
        self.calls.append((program,))
        if self.failure == "backup":
            raise deploy.DeployError("fake dump failure")
        output_file.write(b"fake-pg-custom-archive")

    def tool(self, image, arguments, variables, **kwargs):
        self.calls.append(tuple(arguments))
        if self.failure == "toc":
            raise deploy.DeployError("corrupt TOC")
        return "fake archive TOC"

    def db_state(self):
        result = {**copy.deepcopy(self.runtime), "history": copy.deepcopy(self.history)}
        if self.failure == "race" and self.old_stopped:
            result["pending_commands"] = 1
        if self.failure == "busy_after_build" and any(call[:2] == ("buildx", "build") for call in self.calls):
            result["active_executions"] = 1
        if self.failure == "busy_at_cutover" and ("flyway", "migrate") in self.calls:
            result["pending_commands"] = 1
        if self.failure == "candidate_accepted_work" and self.new_id:
            result["active_executions"] = 1
        return result

    def flyway(self, goal, *, pending=False):
        self.calls.append(("flyway", goal))
        if self.failure == "validate" and goal == "validate" and pending:
            raise deploy.DeployError("checksum mismatch")
        if goal == "migrate":
            if self.failure != "post_verify":
                self.history.append({"installed_rank": 2, "version": "54", "checksum": 20, "success": True})
            if self.failure in ("migration", "partial_migration"):
                raise deploy.DeployError("migration failed after a committed migration")

    def create(self, spec):
        self.calls.append(("create",))
        if self.failure == "create":
            raise deploy.DeployError("create failed")
        self.created_spec = spec
        self.containers["new"] = container("new", self.image)
        self.containers["new"]["Config"] = {k: v for k, v in spec.items() if k not in ("HostConfig", "NetworkingConfig")}
        self.containers["new"]["HostConfig"] = copy.deepcopy(spec["HostConfig"])
        self.containers["new"]["State"].update(Running=False, Status="created")
        return "new"

    def health(self, identifier, image, *, legacy=False, fresh=True, verify_mqtt=True):
        self.calls.append(("health", identifier))
        if not verify_mqtt and identifier == "new" or not verify_mqtt and self.cutover:
            raise AssertionError("candidate and rollback health must include MQTT")
        if identifier == "new" and self.failure in ("http", "mqtt", "auth", "rollback", "stop_candidate", "candidate_accepted_work"):
            if self.failure in ("mqtt", "auth"):
                self.log("BACKEND_HTTP=PASS")
            raise deploy.DeployError("HTTP failed" if self.failure == "http" else "MQTT authentication/subscription failed")
        if identifier == "old" and self.failure == "rollback":
            raise deploy.DeployError("rollback health failed")
        self.log("BACKEND_HTTP=PASS")
        self.log("BACKEND_MQTT=PASS")


class LifecycleTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def execute(self, failure=None, compatible=True, restorable=True):
        runner = FakeDeployment(self.root, failure, compatible, restorable)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = runner.execute()
        return runner, code, out.getvalue()

    def test_preflight_failure_does_not_modify_service_or_prior_journal(self):
        path = self.root / "active.json"
        path.write_text('{"outcome":"needs_review"}')
        runner, code, output = self.execute("preflight")
        self.assertEqual(code, 1)
        self.assertEqual(path.read_text(), '{"outcome":"needs_review"}')
        self.assertTrue(runner.containers["old"]["State"]["Running"])
        self.assertEqual(runner.calls, [("preflight",)])
        self.assertNotIn(SECRET, output)

    def test_build_failure_leaves_old_running(self):
        r, code, _ = self.execute("build")
        self.assertEqual(code, 1)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertNotIn(("pg_dump",), r.calls)

    def test_backup_failure_never_migrates_or_cuts_over(self):
        r, code, _ = self.execute("backup")
        self.assertEqual(code, 1)
        self.assertNotIn(("flyway", "migrate"), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])

    def test_unreadable_backup_never_migrates(self):
        r, code, _ = self.execute("toc")
        self.assertEqual(code, 1)
        self.assertNotIn(("flyway", "migrate"), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])

    def test_checksum_failure_prevents_build_backup_and_cutover(self):
        r, code, _ = self.execute("validate")
        self.assertEqual(code, 1)
        self.assertNotIn(("pg_dump",), r.calls)
        self.assertNotIn(("flyway", "migrate"), r.calls)
        self.assertEqual(len(r.containers), 1)

    def test_partial_migration_stops_without_cutover_or_automatic_database_rollback(self):
        r, code, output = self.execute("partial_migration")
        self.assertEqual(code, 1)
        self.assertNotIn(("create",), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertEqual(r.history[-1]["version"], "54")
        self.assertEqual(json.loads((self.root / "active.json").read_text())["outcome"], "needs_review")
        self.assertIn("FLYWAY_MIGRATION=FAIL", output)

    def test_wrong_post_migration_version_prevents_cutover(self):
        r, code, _ = self.execute("post_verify")
        self.assertEqual(code, 1)
        self.assertNotIn(("create",), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])

    def test_http_failure_restores_previous_container_only_after_stopping_candidate(self):
        r, code, output = self.execute("http")
        self.assertEqual(code, 1)
        self.assertIn("ROLLBACK=PASS", output)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertFalse(r.containers["new"]["State"]["Running"])
        self.assertLess(r.calls.index(("stop", "--time", "30", "new")), r.calls.index(("start", "old")))

    def test_http_pass_mqtt_fail_is_failed_even_if_rollback_passes(self):
        _, code, output = self.execute("mqtt")
        self.assertEqual(code, 1)
        self.assertIn("BACKEND_HTTP=PASS", output)
        self.assertNotIn("DEPLOY_SUCCESS", output)

    def test_authentication_failure_is_failed(self):
        _, code, output = self.execute("auth")
        self.assertEqual(code, 1)
        self.assertIn("MQTT authentication", output)

    def test_incompatible_schema_never_auto_rolls_back(self):
        r, code, output = self.execute("http", compatible=False)
        self.assertEqual(code, 1)
        self.assertIn("ROLLBACK=NO-GO", output)
        self.assertFalse(any(c["State"]["Running"] for c in r.containers.values()))
        self.assertNotIn(("start", "old"), r.calls)

    def test_incompatible_partial_migration_leaves_old_stopped(self):
        r, code, _ = self.execute("migration", compatible=False)
        self.assertEqual(code, 1)
        self.assertFalse(r.containers["old"]["State"]["Running"])
        self.assertNotIn(("start", "old"), r.calls)

    def test_rollback_failure_is_stopped_and_not_retried(self):
        r, code, output = self.execute("rollback")
        self.assertEqual(code, 1)
        self.assertFalse(any(c["State"]["Running"] for c in r.containers.values()))
        self.assertEqual(r.calls.count(("start", "old")), 1)
        self.assertIn("ROLLBACK=NO-GO", output)

    def test_candidate_stop_failure_never_starts_previous_backend(self):
        r, code, output = self.execute("stop_candidate")
        self.assertEqual(code, 1)
        self.assertNotIn(("start", "old"), r.calls)
        self.assertIn("ROLLBACK=NO-GO", output)

    def test_old_already_stopped_is_not_resumed(self):
        r, code, _ = self.execute("old_stopped")
        self.assertEqual(code, 1)
        self.assertNotIn(("start", "old"), r.calls)
        self.assertEqual(len(r.containers), 1)

    def test_admission_race_after_old_stop_resumes_previous_backend_without_candidate(self):
        # Work that appeared just before the stop belongs to the previous Backend: it resumes it, alone.
        r, code, output = self.execute("race")
        self.assertEqual(code, 1)
        self.assertNotIn(("create",), r.calls)
        self.assertNotIn("new", r.containers)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertEqual(r.containers["old"]["HostConfig"]["RestartPolicy"]["Name"], "unless-stopped")
        self.assertIn("ROLLBACK=PASS", output)
        self.assertEqual(json.loads((self.root / "active.json").read_text())["outcome"], "rolled_back")

    def test_work_accepted_by_failed_candidate_blocks_rollback(self):
        r, code, output = self.execute("candidate_accepted_work")
        self.assertEqual(code, 1)
        self.assertIn("ROLLBACK=NO-GO", output)
        self.assertFalse(any(c["State"]["Running"] for c in r.containers.values()))
        self.assertNotIn(("start", "old"), r.calls)
        self.assertEqual(json.loads((self.root / "active.json").read_text())["outcome"], "needs_review")

    def test_work_started_during_build_holds_before_migration_and_is_retryable(self):
        r, code, output = self.execute("busy_after_build")
        self.assertEqual(code, 1)
        self.assertIn("NO-GO runtime admission: active_executions", output)
        self.assertNotIn(("flyway", "migrate"), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertEqual(r.history[-1]["version"], "53")
        self.assertIn(json.loads((self.root / "active.json").read_text())["outcome"], deploy.RETRYABLE)

    def test_work_started_after_migration_keeps_untouched_backend_and_is_retryable(self):
        r, code, output = self.execute("busy_at_cutover")
        self.assertEqual(code, 1)
        self.assertIn("ROLLBACK=NOT_ATTEMPTED", output)
        self.assertNotIn(("stop", "--time", "30", "old"), r.calls)
        self.assertTrue(r.containers["old"]["State"]["Running"])
        outcome = json.loads((self.root / "active.json").read_text())["outcome"]
        self.assertEqual(outcome, "old_retained")
        self.assertIn(outcome, deploy.RETRYABLE)

    def test_success_orders_backup_migration_cutover_and_restart_policy(self):
        r, code, output = self.execute()
        self.assertEqual(code, 0, output)
        for marker in ("DEPLOY_PREFLIGHT=PASS", "DB_BACKUP=PASS", "FLYWAY_MIGRATION=PASS", "BACKEND_HTTP=PASS", "BACKEND_MQTT=PASS", "DEPLOY_SUCCESS"):
            self.assertIn(marker, output)
        self.assertLess(r.calls.index(("pg_dump",)), r.calls.index(("flyway", "migrate")))
        self.assertLess(r.calls.index(("flyway", "migrate")), r.calls.index(("stop", "--time", "30", "old")))
        self.assertLess(r.calls.index(("health", "new")), r.calls.index(("update", "--restart=unless-stopped", "new")))
        self.assertTrue(r.containers["new"]["State"]["Running"])
        self.assertFalse(r.containers["old"]["State"]["Running"])
        self.assertFalse(any(call[0] in ("rm", "rmi", "prune") for call in r.calls))
        self.assertEqual(r.backup_path.stat().st_mode & 0o777, 0o600)

    def test_upgrade_from_hand_recreated_unpinned_backend_gives_the_candidate_the_pin(self):
        r, code, output = self.execute(restorable=False)
        self.assertEqual(code, 0, output)
        self.assertIn("DEPLOY_SUCCESS", output)
        self.assertEqual(r.created_spec["HostConfig"]["ExtraHosts"], ["other.example:10.0.0.1", PIN])
        self.assertIn(("health", "new"), r.calls)  # the fake refuses a candidate check without MQTT
        self.assertTrue(r.containers["new"]["State"]["Running"])
        self.assertNotIn(("start", "old"), r.calls)

    def test_failed_candidate_never_restarts_an_unpinned_previous_backend(self):
        for failure in ("http", "mqtt", "auth"):
            with self.subTest(failure=failure):
                root = Path(tempfile.mkdtemp(dir=self.root))
                r = FakeDeployment(root, failure, restorable=False)
                with contextlib.redirect_stdout(io.StringIO()) as out:
                    code = r.execute()
                output = out.getvalue()
                self.assertEqual(code, 1)
                self.assertIn("ROLLBACK=NO-GO reason=NO-GO rollback: previous Backend lacks the MQTT DNS pin", output)
                self.assertNotIn("ROLLBACK=PASS", output)
                self.assertNotIn("DEPLOY_SUCCESS", output)
                self.assertNotIn(("start", "old"), r.calls)
                self.assertFalse(any(c["State"]["Running"] for c in r.containers.values()))
                self.assertEqual(json.loads((root / "active.json").read_text())["outcome"], "needs_review")
                self.assertTrue(next(root.glob("failure-*.log")).exists())  # candidate evidence kept

    def test_admission_race_never_restarts_an_unpinned_previous_backend(self):
        r, code, output = self.execute("race", restorable=False)
        self.assertEqual(code, 1)
        self.assertIn("previous Backend lacks the MQTT DNS pin", output)
        self.assertNotIn(("start", "old"), r.calls)
        self.assertFalse(r.containers["old"]["State"]["Running"])
        self.assertEqual(json.loads((self.root / "active.json").read_text())["outcome"], "needs_review")

    def test_failures_before_cutover_leave_an_unpinned_previous_backend_serving(self):
        for failure in ("build", "backup", "busy_after_build", "partial_migration", "busy_at_cutover"):
            with self.subTest(failure=failure):
                root = Path(tempfile.mkdtemp(dir=self.root))
                r = FakeDeployment(root, failure, restorable=False)
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(r.execute(), 1)
                self.assertTrue(r.containers["old"]["State"]["Running"])
                self.assertNotIn(("stop", "--time", "30", "old"), r.calls)

    def test_secret_values_are_redacted_from_output_and_failure_evidence(self):
        _, code, output = self.execute("http")
        self.assertEqual(code, 1)
        evidence = next(self.root.glob("failure-*.log")).read_text()
        self.assertNotIn(SECRET, output + evidence)
        self.assertNotIn("hidden-token-value", output + evidence)
        self.assertIn("[REDACTED]", evidence)

    def test_preflight_only_mode_changes_nothing(self):
        with patch.dict(os.environ, {"DEPLOY_PREFLIGHT_ONLY": "1"}):
            r, code, output = self.execute()
        self.assertEqual(code, 0)
        self.assertIn("DEPLOY_PREFLIGHT_ONLY=PASS", output)
        self.assertEqual([c for c in r.calls
                          if c[:2] == ("buildx", "build") or c == ("flyway", "migrate")
                          or c[0] in ("pg_dump", "stop", "create", "start", "update")], [])
        self.assertFalse((self.root / "active.json").exists())

    def test_duplicate_commit_does_no_build_backup_migrate_or_cutover(self):
        r = FakeDeployment(self.root)
        r.already_current = True
        with contextlib.redirect_stdout(io.StringIO()):
            code = r.execute()
        self.assertEqual(code, 0)
        self.assertNotIn(("pg_dump",), r.calls)
        self.assertNotIn(("flyway", "migrate"), r.calls)
        self.assertEqual(len(r.containers), 1)

    def test_concurrent_entrypoint_is_rejected_by_real_nonblocking_flock(self):
        r = FakeDeployment(self.root)
        config = self.root / "config.json"
        config.write_text("{}")
        with (self.root / "deploy.lock").open("a") as held:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with patch.dict(os.environ, {"DEPLOY_CONFIG": str(config), "DEPLOY_GIT_SHA": SHA}), \
                    patch.object(deploy, "Deployment", return_value=r), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(deploy.main(), 1)
        self.assertEqual(r.calls, [])


REV1, REV2, REV3, REV4 = "1" * 40, "2" * 40, "3" * 40, "4" * 40


def generation(identifier, stamp, revision):
    """A Backend generation as cutover retires it: clone_spec labels, `.previous-<UTC>`, stopped, restart=no."""
    c = container(identifier, "hsmibot-be:" + revision, labels={
        "com.hsmibot.backend": "true", "com.hsmibot.readiness": "v1", "com.hsmibot.schema": "53",
        "org.opencontainers.image.revision": revision})
    c["Name"] = "/hsmibot-be.previous-" + stamp
    c["State"].update(Running=False, Status="exited")
    c["HostConfig"]["RestartPolicy"]["Name"] = "no"
    return c


def image(identifier, *tags, revision=None):
    return {"Id": identifier, "RepoTags": list(tags),
            "Config": {"Labels": {"org.opencontainers.image.revision": revision or tags[0].rpartition(":")[2]}}}


class CleanupHarness:
    """Shared fixture for the cleanup and retention suites: a stateful fake Docker plus the
    invariant that no deployment ever issues a broad or forced destructive command."""
    FORBIDDEN = {"prune", "-f", "--force", "-v", "--volumes", "volume", "system"}
    # The only pruning calls the deployment may make: `buildx prune` against the BuildKit cache
    # store, carrying exactly one of the two bounds and nothing else, after DEPLOY_SUCCESS. Each
    # bound is a separate call because a single call carrying both cannot enforce the ceiling.
    # Anything else -- a third argument, `--all`, an unbounded prune, a non-numeric bound -- stays
    # banned by FORBIDDEN, which contains both "prune" and "--force".
    CACHE_PRUNE = ("buildx", "prune", "--force")
    CACHE_BOUNDS = (r"--filter\x00until=[0-9]+h", r"--max-used-space=[0-9]+")

    def runner(self, failure=None, compatible=True, **config):
        root = Path(tempfile.mkdtemp(dir=self.tmp.name))
        r = FakeDeployment(root, failure, compatible)
        r.c.update(config)
        r.stamp = "20261103T120000Z"
        r.containers.update(g1=generation("g1", "20261101T000000Z", REV1),
                            g2=generation("g2", "20261102T000000Z", REV2))
        r.images = {"sha256:old": image("sha256:old", "hsmibot-be:previous", revision="previous"),
                    "sha256:new": image("sha256:new", r.image),
                    "sha256:g1": image("sha256:g1", "hsmibot-be:" + REV1),
                    "sha256:g2": image("sha256:g2", "hsmibot-be:" + REV2)}
        return r

    def run_deployment(self, r):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = r.execute()
        self.assert_safe(r)
        return code, out.getvalue()

    def assert_safe(self, r):
        for call in r.calls:
            if tuple(call) == ("system", "df"):
                continue  # read-only report; it cannot reclaim anything
            if tuple(call[:3]) == self.CACHE_PRUNE:
                bound = "\x00".join(call[3:])
                self.assertTrue(any(re.fullmatch(shape, bound) for shape in self.CACHE_BOUNDS), call)
                continue
            self.assertFalse(self.FORBIDDEN & set(call), call)

    def clean_after_success(self, r):
        """cleanup() alone, on the state a successful cutover leaves: `new` serves, `prev` is the rollback point."""
        r.new_id, r.old = "new", r.inspect("prev")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            r.cleanup()
        self.assert_safe(r)
        return out.getvalue()

    def removals(self, r):
        return [c for c in r.calls if c[0] == "rm" or c[:2] == ("image", "rm")]

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)

class CleanupTests(CleanupHarness, unittest.TestCase):
    """Automatic cleanup through the real execute()/cleanup() against the stateful fake Docker."""

    def test_success_removes_obsolete_generations_and_their_images(self):
        r = self.runner()
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertNotIn("g1", r.containers)
        self.assertNotIn("g2", r.containers)
        self.assertEqual(set(r.images), {"sha256:old", "sha256:new"})
        self.assertIn("BE_CLEANUP=PASS removed_containers=2 removed_images=2", output)
        self.assertLess(output.index("DEPLOY_SUCCESS"), output.index("BE_CLEANUP=PASS"))
        self.assertEqual(json.loads((r.state_dir / "active.json").read_text())["outcome"], "success")

    def test_current_production_container_and_image_preserved(self):
        r = self.runner()
        self.assertEqual(self.run_deployment(r)[0], 0)
        current = r.containers["new"]
        self.assertTrue(current["State"]["Running"])
        self.assertEqual((current["Name"], current["Config"]["Image"]), ("/hsmibot-be", r.image))
        self.assertIn(current["Image"], r.images)
        self.assertNotIn(("rm", "new"), r.calls)

    def test_immediate_rollback_container_and_image_preserved(self):
        r = self.runner()
        self.assertEqual(self.run_deployment(r)[0], 0)
        previous = r.containers["old"]
        self.assertEqual(previous["Name"], "/hsmibot-be.previous-" + r.stamp)
        self.assertFalse(previous["State"]["Running"])
        self.assertIn("sha256:old", r.images)
        self.assertNotIn(("rm", "old"), r.calls)

    def test_rollback_and_current_image_ids_are_kept_by_identity_whatever_their_tags(self):
        # The previous generation carries every ownership mark, and an obsolete one shares its image ID
        # under a second tag: identity alone keeps both the rollback container and that image.
        r = self.runner()
        r.containers = {"new": container("new", r.image), "prev": generation("prev", "20261102T000000Z", REV2),
                        "g1": generation("g1", "20261101T000000Z", REV1), "g3": generation("g3", "20261031T000000Z", REV3)}
        r.containers["g1"]["Image"] = "sha256:prev"
        r.containers["g3"]["Image"] = "sha256:new"
        r.images = {"sha256:prev": image("sha256:prev", "hsmibot-be:" + REV2, "hsmibot-be:" + REV1, revision=REV2),
                    "sha256:new": image("sha256:new", r.image, "hsmibot-be:" + REV3, revision=SHA)}
        out = self.clean_after_success(r)
        self.assertEqual(set(r.containers), {"new", "prev"})
        self.assertEqual(set(r.images), {"sha256:prev", "sha256:new"})
        self.assertIn("BE_CLEANUP=PASS removed_containers=2 removed_images=0", out)
        self.assertIn("retained_image=hsmibot-be:" + REV1 + " reason=in_use_or_rollback", out)

    def test_failed_deployment_does_not_clean_up(self):
        for failure in ("build", "backup", "http", "mqtt", "auth", "rollback", "candidate_accepted_work", "busy_at_cutover"):
            with self.subTest(failure=failure):
                r = self.runner(failure)
                code, output = self.run_deployment(r)
                self.assertEqual(code, 1)
                self.assertEqual(self.removals(r), [])
                self.assertTrue({"g1", "g2"} <= set(r.containers))
                self.assertEqual(len(r.images), 4)
                self.assertIn("BE_CLEANUP=SKIPPED reason=deployment_failed", output)
                self.assertNotIn("BE_CLEANUP=PASS", output)

    def test_preflight_only_and_preflight_failure_do_not_clean_up(self):
        for failure, mode in ((None, "1"), ("preflight", "")):
            with self.subTest(failure=failure), patch.dict(os.environ, {"DEPLOY_PREFLIGHT_ONLY": mode}):
                r = self.runner(failure)
                code, output = self.run_deployment(r)
                self.assertEqual(self.removals(r), [])
                self.assertEqual(len(r.containers), 3)
                self.assertNotIn("BE_CLEANUP=PASS", output)
                self.assertIn("BE_CLEANUP=SKIPPED reason=" + ("preflight_only" if mode else "deployment_failed"), output)

    def test_migration_failure_does_not_clean_up(self):
        for failure, compatible in (("migration", True), ("partial_migration", True), ("post_verify", True),
                                    ("migration", False)):
            with self.subTest(failure=failure, compatible=compatible):
                r = self.runner(failure, compatible)
                code, output = self.run_deployment(r)
                self.assertEqual(code, 1)
                self.assertIn("FLYWAY_MIGRATION=FAIL", output)
                self.assertEqual(self.removals(r), [])
                self.assertTrue({"g1", "g2"} <= set(r.containers))

    def test_already_current_and_disabled_cleanup_remove_nothing(self):
        r = self.runner()
        r.already_current = True
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0)
        self.assertIn("BE_CLEANUP=SKIPPED reason=already_current", output)
        for value in (False, "false", None):
            with self.subTest(cleanup_enabled=value):
                r = self.runner(cleanup_enabled=value)
                code, output = self.run_deployment(r)
                self.assertEqual(code, 0, output)
                self.assertIn("BE_CLEANUP=SKIPPED reason=disabled", output)
                self.assertEqual(self.removals(r), [])
                self.assertTrue({"g1", "g2"} <= set(r.containers))

    def test_unrelated_containers_images_and_never_deployed_backend_images_preserved(self):
        r = self.runner()
        postgres = container("pg", "postgres:17-alpine", labels={})
        postgres["Name"] = "/hsmibot-postgres"
        broker = container("mosquitto", "eclipse-mosquitto:2", labels={})
        broker["Name"] = "/mosquitto"
        broker["State"].update(Running=False, Status="exited")
        broker["HostConfig"]["RestartPolicy"]["Name"] = "no"
        r.containers.update(pg=postgres, mosquitto=broker)
        r.images.update({"sha256:pg": image("sha256:pg", "postgres:17-alpine", revision="x"),
                         "sha256:mosquitto": image("sha256:mosquitto", "eclipse-mosquitto:2", revision="x"),
                         "sha256:built": image("sha256:built", "hsmibot-be:" + REV3)})
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertEqual(set(r.containers), {"old", "new", "pg", "mosquitto"})
        self.assertEqual(set(r.images), {"sha256:old", "sha256:new", "sha256:pg", "sha256:mosquitto", "sha256:built"})
        self.assertNotIn("mosquitto", output)
        self.assertNotIn("postgres", output)

    def test_image_still_used_by_another_container_is_preserved(self):
        r = self.runner()
        debug = container("debug", "hsmibot-be:" + REV1, labels={})
        debug["Name"], debug["Image"] = "/hsmibot-be-debug", "sha256:g1"
        debug["State"].update(Running=False, Status="exited")
        r.containers["debug"] = debug
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertNotIn("g1", r.containers)
        self.assertIn("debug", r.containers)
        self.assertIn("sha256:g1", r.images)
        self.assertIn("BE_CLEANUP=PASS removed_containers=2 removed_images=1", output)
        self.assertIn("retained=hsmibot-be-debug reason=not_a_retired_generation", output)
        self.assertIn("retained_image=hsmibot-be:" + REV1 + " reason=in_use_or_rollback", output)

    def test_cleanup_failure_keeps_the_successful_deployment_and_never_rolls_back(self):
        r = self.runner("cleanup")
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("DEPLOY_SUCCESS", output)
        self.assertIn("BE_CLEANUP_WARNING reason=", output)
        self.assertNotIn("ROLLBACK", output)
        self.assertNotIn("BE_CLEANUP=PASS", output)
        self.assertEqual(json.loads((r.state_dir / "active.json").read_text())["outcome"], "success")
        self.assertTrue(r.containers["new"]["State"]["Running"])
        self.assertNotIn(("start", "old"), r.calls)
        self.assertTrue({"g1", "g2"} <= set(r.containers))
        self.assertNotIn(SECRET, output)

    def test_unverified_current_or_running_rollback_backend_fails_closed(self):
        for change in ("current_stopped", "current_renamed", "current_other_image", "previous_running"):
            with self.subTest(change=change):
                r = self.runner()
                r.containers = {"new": container("new", r.image), "prev": generation("prev", "20261102T000000Z", REV2),
                                "g1": generation("g1", "20261101T000000Z", REV1)}
                current, previous = r.containers["new"], r.containers["prev"]
                {"current_stopped": lambda: current["State"].update(Running=False, Status="exited"),
                 "current_renamed": lambda: current.update(Name="/hsmibot-be-debug"),
                 "current_other_image": lambda: current["Config"].update(Image="hsmibot-be:" + REV3),
                 "previous_running": lambda: previous["State"].update(Running=True, Status="running")}[change]()
                with self.assertRaises(deploy.DeployError):
                    self.clean_after_success(r)
                self.assertEqual(self.removals(r), [])
                self.assertIn("g1", r.containers)

    def test_successful_cleanup_reports_docker_disk_space_before_and_after(self):
        r = self.runner()
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        before = int(re.search(r"BE_CLEANUP_STORAGE before_free_bytes=(\d+)", output).group(1))
        after, reclaimed = re.search(r"BE_CLEANUP_STORAGE after_free_bytes=(\d+) reclaimed_bytes=(\d+)", output).groups()
        self.assertGreater(before, 0)
        self.assertEqual(int(reclaimed), max(0, int(after) - before))
        self.assertLess(output.index("before_free_bytes"), output.index("after_free_bytes"))
        self.assertLess(output.index("after_free_bytes"), output.index("BE_CLEANUP=PASS"))

    def test_failed_deployment_reports_no_storage_numbers(self):
        r = self.runner("build")
        self.assertEqual(self.run_deployment(r)[1].count("BE_CLEANUP_STORAGE"), 0)

    def test_repeated_cleanup_is_idempotent(self):
        r = self.runner()
        self.assertEqual(self.run_deployment(r)[0], 0)
        state = (copy.deepcopy(r.containers), copy.deepcopy(r.images))
        r.calls.clear()
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            r.cleanup()
        self.assertIn("BE_CLEANUP=PASS removed_containers=0 removed_images=0", out.getvalue())
        self.assertEqual(self.removals(r), [])
        self.assertEqual((r.containers, r.images), state)

    def test_objects_deleted_meanwhile_are_skipped_without_warning(self):
        r = self.runner("vanish")
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("BE_CLEANUP=PASS removed_containers=0 removed_images=0", output)
        self.assertNotIn("BE_CLEANUP_WARNING", output)
        self.assertEqual(set(r.images), {"sha256:old", "sha256:new"})

    def test_cleanup_runs_under_the_deployment_lock(self):
        r = self.runner("lock_probe")
        config = r.state_dir / "config.json"
        config.write_text("{}")
        with patch.dict(os.environ, {"DEPLOY_CONFIG": str(config), "DEPLOY_GIT_SHA": SHA}), \
                patch.object(deploy, "Deployment", return_value=r), contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(deploy.main(), 0, out.getvalue())
        self.assertTrue(r.lock_held_during_cleanup)
        self.assertIn("BE_CLEANUP=PASS removed_containers=2", out.getvalue())

    def test_only_managed_generations_are_eligible(self):
        r = self.runner()
        r.containers = {"new": container("new", r.image), "prev": generation("prev", "20261102T000000Z", REV2),
                        "g1": generation("g1", "20261101T000000Z", REV1)}
        decoys = {key: generation(key, "202610%02dT000000Z" % day, REV3) for day, key in enumerate(
            ("manual", "staging", "running", "restarting", "created", "failed", "retagged", "future", "odd"), 1)}
        decoys["manual"]["Config"]["Labels"] = {"org.opencontainers.image.revision": REV3}  # plain `docker run`
        decoys["staging"]["Name"] = "/hsmibot-be-staging"
        decoys["running"]["State"].update(Running=True, Status="running")
        decoys["restarting"]["HostConfig"]["RestartPolicy"]["Name"] = "unless-stopped"
        decoys["created"]["State"]["Status"] = "created"
        decoys["failed"]["Name"] = "/hsmibot-be.failed-20261006T000000Z"
        decoys["retagged"]["Config"]["Image"] = "hsmibot-be:latest"
        decoys["future"]["Name"] = "/hsmibot-be.previous-29991231T000000Z"
        decoys["odd"]["Name"] = "/hsmibot-be.previous-manual-copy"
        r.containers.update(decoys)
        # Retired generations whose images were retagged by hand: the containers go, the images stay.
        r.containers["g4"] = generation("g4", "20261031T000000Z", REV4)
        r.images["sha256:g1"]["RepoTags"].append("hsmibot-be:keep-me")
        r.images["sha256:g4"] = image("sha256:g4", "hsmibot-be:" + REV4, revision="development")
        output = self.clean_after_success(r)
        self.assertEqual(set(r.containers), {"new", "prev", *decoys})
        self.assertEqual(self.removals(r), [("rm", "g1"), ("rm", "g4")])
        self.assertIn("BE_CLEANUP=PASS removed_containers=2 removed_images=0", output)
        for revision in (REV1, REV4):
            self.assertIn("retained_image=hsmibot-be:" + revision + " reason=unexpected_tags_or_revision", output)
        for name, reason in (("hsmibot-be.previous-20261001T000000Z", "missing_deployment_labels"),
                             ("hsmibot-be-staging", "not_a_retired_generation"),
                             ("hsmibot-be.previous-20261003T000000Z", "not_stopped_by_deployment"),
                             ("hsmibot-be.previous-20261004T000000Z", "not_stopped_by_deployment"),
                             ("hsmibot-be.previous-20261005T000000Z", "not_stopped_by_deployment"),
                             ("hsmibot-be.failed-20261006T000000Z", "not_a_retired_generation"),
                             ("hsmibot-be.previous-20261007T000000Z", "image_not_a_deployed_revision"),
                             ("hsmibot-be.previous-29991231T000000Z", "not_a_retired_generation"),
                             ("hsmibot-be.previous-manual-copy", "not_a_retired_generation")):
            self.assertIn("retained=" + name + " reason=" + reason, output)


class ContractTests(unittest.TestCase):
    def test_flyway_retries_connections_without_weakening_readonly_or_sql_guards(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "db": {"url": "jdbc:postgresql://db.test:5432/postgres?sslmode=require"}}, SHA)
            r.release, r.schema, r.expected_version = Path(tmp), "public", "61"
            r.db_user, r.password = "fixture-user", SECRET
            with patch.object(r, "tool", return_value="") as tool, contextlib.redirect_stdout(io.StringIO()):
                for goal in ("info", "validate", "migrate"):
                    r.flyway(goal)
                    arguments, variables = tool.call_args.args[1:3]
                    self.assertIn("-Dflyway.connectRetries=3", arguments)
                    self.assertIn("-Dflyway.connectRetriesInterval=5", arguments)
                    self.assertIn("-Dflyway.lockRetryCount=0", arguments)
                    self.assertIn("-Dflyway.cleanDisabled=true", arguments)
                    self.assertIn("-Dflyway.baselineOnMigrate=false", arguments)
                    self.assertIn("-Dflyway.outOfOrder=false", arguments)
                    self.assertEqual(variables["FLYWAY_PASSWORD"], SECRET)
                    self.assertNotIn(SECRET, " ".join(arguments))
                    if goal == "migrate":
                        self.assertIn("-Dflyway.initSql=SET lock_timeout='5s'; SET statement_timeout='120s'", arguments)
                    else:
                        self.assertIn("-Dflyway.initSql=SET default_transaction_read_only=on", arguments)
                self.assertEqual(tool.call_count, 3)

    def test_flyway_failure_does_not_replay_migrate(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "db": {"url": "jdbc:postgresql://db.test:5432/postgres?sslmode=require"}}, SHA)
            r.release, r.schema, r.expected_version = Path(tmp), "public", "61"
            r.db_user, r.password = "fixture-user", SECRET
            with patch.object(r, "tool", side_effect=deploy.DeployError("connection unavailable")) as tool:
                with self.assertRaises(deploy.DeployError):
                    r.flyway("migrate")
                tool.assert_called_once()

    def test_real_health_requires_http_db_boot_and_mqtt(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "http_url": "http://127.0.0.1/actuator/health/readiness",
                                   "stability_seconds": 0,
                                   "startup_timeout": 0}, SHA)
            r.release, r.broker = Path(tmp), dict(BROKER)
            current = container("new", r.image)
            r.inspect = lambda _: copy.deepcopy(current)
            r.docker = lambda *args, **kwargs: "Started HsmibotApplication\nInitialized JPA EntityManagerFactory\nHikariPool-1 - Start completed."
            calls = []
            r.run = lambda args, **kwargs: calls.append(args) or "MQTT_HEALTH=PASS"
            with patch.object(deploy.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, b'{"status":"UP"}', b'')), contextlib.redirect_stdout(io.StringIO()):
                r.health("new", r.image)
            self.assertEqual(len(calls), 1)
            with patch.object(deploy.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, b'{"status":"DOWN"}', b'')), self.assertRaises(deploy.DeployError):
                r.health("new", r.image)
            r.docker = lambda *args, **kwargs: "Started HsmibotApplication only"
            with patch.object(deploy.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, b'{"status":"UP"}', b'')), self.assertRaises(deploy.DeployError):
                r.health("new", r.image)

    def test_real_health_of_long_running_backend_needs_no_startup_lines(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "http_url": "http://127.0.0.1/actuator/health/readiness",
                                   "stability_seconds": 0,
                                   "startup_timeout": 0}, SHA)
            r.release, r.broker = Path(tmp), dict(BROKER)
            current = container("old", r.image)
            r.inspect = lambda _: copy.deepcopy(current)
            r.docker = lambda *args, **kwargs: "only recent MQTT telemetry lines; startup was rotated away"
            r.run = lambda args, **kwargs: "MQTT_HEALTH=PASS"
            up = subprocess.CompletedProcess([], 0, b'{"status":"UP"}', b'')
            with patch.object(deploy.subprocess, "run", return_value=up), contextlib.redirect_stdout(io.StringIO()):
                r.health("old", r.image, fresh=False)
                with self.assertRaises(deploy.DeployError):
                    r.health("old", r.image)

    def test_real_backup_dumps_application_schema_and_verifies_archive(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "backup_dir": tmp + "/backups"}, SHA)
            r.password, r.sslmode, r.db_host, r.db_user, r.db_name, r.schema = SECRET, "require", "db.test", "u", "postgres", "public"
            calls = []

            def tool(image, arguments, variables, *, output_file=None, input_file=None, **_):
                calls.append(arguments)
                if output_file:
                    output_file.write(b"PGDMP")
                return "TOC"
            r.tool = tool
            with contextlib.redirect_stdout(io.StringIO()):
                r.backup()
            dump, listing = calls
            self.assertEqual(dump[0], "pg_dump")
            self.assertEqual([a for a in dump if a.startswith("--schema=")], ["--schema=public", "--schema=public_legacy_*"])
            self.assertNotIn(SECRET, " ".join(dump))
            self.assertEqual(listing, ["pg_restore", "--list"])
            self.assertEqual(r.backup_path.stat().st_mode & 0o777, 0o600)

    def test_closed_config_gate_touches_nothing(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"enabled": False, "state_dir": tmp}, SHA)
            out = io.StringIO()
            with patch.object(deploy.subprocess, "run", side_effect=AssertionError("no command may run")), \
                    patch.object(deploy.subprocess, "Popen", side_effect=AssertionError("no command may run")), \
                    contextlib.redirect_stdout(out):
                self.assertEqual(r.execute(), 1)
            self.assertIn("rollout gate is closed", out.getvalue())
            self.assertFalse((Path(tmp) / "active.json").exists())

    def test_missing_vps_configuration_fails_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = subprocess.run([sys.executable, "-B", str(Path(deploy.__file__))], capture_output=True, text=True,
                               env={**os.environ, "DEPLOY_CONFIG": tmp + "/absent.json", "DEPLOY_GIT_SHA": SHA}, timeout=30)
            self.assertEqual(p.returncode, 1)
            self.assertIn("DEPLOY_PREFLIGHT=FAIL", p.stdout)

    def test_real_health_rejects_restarting_container_before_http(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp, "http_url": "http://127.0.0.1/actuator/health/readiness"}, SHA)
            first = container("new", r.image)
            changed = copy.deepcopy(first)
            changed["RestartCount"] = 1
            r.inspect = unittest.mock.Mock(side_effect=[first, changed])
            with patch.object(deploy.subprocess, "run") as http, self.assertRaises(deploy.DeployError):
                r.health("new", r.image)
            http.assert_not_called()

    def test_clone_preserves_ports_volumes_tls_dns_resources_and_disables_restart(self):
        old = container()
        new = deploy.clone_spec(old, IMAGE_CONFIG, "hsmibot-be:" + SHA, SHA, {"MAIL_PASSWORD": SECRET}, BROKER)
        for field in ("Binds", "PortBindings", "Memory", "NetworkMode"):
            self.assertEqual(new["HostConfig"][field], old["HostConfig"][field])
        self.assertEqual(new["HostConfig"]["RestartPolicy"]["Name"], "no")
        self.assertNotIn("IPAddress", new["NetworkingConfig"]["EndpointsConfig"]["bridge"])
        self.assertIn("SPRING_FLYWAY_ENABLED=false", new["Env"])
        self.assertEqual(old["HostConfig"]["RestartPolicy"]["Name"], "unless-stopped")

    def test_a_container_this_deployer_created_is_recognised_as_already_current(self):
        """clone_spec and runtime_config_matches must not drift: the cutover result is already_current."""
        root, image_id = Path("/var/lib/hsmibot/media"), "sha256:" + "b" * 64
        env = {"MAIL_PASSWORD": SECRET, "MQTT_ENABLED": "true"}
        spec = deploy.clone_spec(container(), IMAGE_CONFIG, "hsmibot-be:" + SHA, SHA, env, BROKER, "53", root)
        # Docker merges the image defaults under the requested environment, and `cut_over` promotes the
        # restart policy to unless-stopped once the candidate is healthy.
        effective = {**deploy.environment_map(IMAGE_CONFIG["Env"]), **deploy.environment_map(spec["Env"])}
        current = {"Id": "new", "Image": image_id,
                   "Config": {**{k: v for k, v in spec.items() if k not in ("HostConfig", "NetworkingConfig")},
                              "Env": [k + "=" + v for k, v in effective.items()]},
                   "HostConfig": {**spec["HostConfig"],
                                  "RestartPolicy": {"Name": "unless-stopped", "MaximumRetryCount": 0}}}
        self.assertTrue(deploy.runtime_config_matches(
            current, IMAGE_CONFIG, "hsmibot-be:" + SHA, image_id, SHA, env, BROKER, "53", root))
        for key, value in (("MQTT_ENABLED", "false"), ("APP_NEW_KEY", "x")):
            with self.subTest(key=key):
                self.assertFalse(deploy.runtime_config_matches(
                    current, IMAGE_CONFIG, "hsmibot-be:" + SHA, image_id, SHA, {**env, key: value},
                    BROKER, "53", root))
        self.assertFalse(deploy.runtime_config_matches(
            current, IMAGE_CONFIG, "hsmibot-be:" + SHA, image_id, SHA, {"MQTT_ENABLED": "true"},
            BROKER, "53", root))

    def test_media_bind_is_explicit_and_rejects_conflicting_mounts(self):
        old = container()
        old["HostConfig"]["Binds"].extend(
            ["faces:/app/var/private-faces", "maps:/app/var/private-maps"])
        new = deploy.clone_spec(old, IMAGE_CONFIG, "new", SHA, {}, BROKER, media_root=Path("/var/lib/hsmibot/media"))
        self.assertIn("faces:/app/var/private-faces", new["HostConfig"]["Binds"])
        self.assertIn("maps:/app/var/private-maps", new["HostConfig"]["Binds"])
        self.assertIn("/var/lib/hsmibot/media:/app/var/media", new["HostConfig"]["Binds"])
        self.assertIn("MEDIA_STORAGE_REQUIRE_MOUNT=true", new["Env"])
        self.assertIn("MEDIA_STORAGE_ROOT=/app/var/media", new["Env"])
        self.assertNotIn("/var/lib/hsmibot/media:/app/var/media", old["HostConfig"]["Binds"])
        old["HostConfig"]["Binds"].append("other:/app/var/media")
        with self.assertRaises(deploy.DeployError):
            deploy.clone_spec(old, IMAGE_CONFIG, "new", SHA, {}, BROKER, media_root=Path("/var/lib/hsmibot/media"))

    def test_media_root_must_exist_and_not_use_symlinks(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "media"
            with self.assertRaises(deploy.DeployError): deploy.validate_media_root(str(root))
            root.mkdir()
            self.assertEqual(deploy.validate_media_root(str(root)), root)
            link = Path(tmp) / "link"
            link.symlink_to(root, target_is_directory=True)
            with self.assertRaises(deploy.DeployError): deploy.validate_media_root(str(link))

    def test_media_preflight_rejects_other_overlapping_container_mounts(self):
        root = Path("/var/lib/hsmibot/media").resolve()
        def mounted(source, identifier="other"):
            return {"Id": identifier, "Mounts": [{"Source": source}]}
        deploy.validate_no_other_media_mount(root, mounted(str(root), "current"), "current")
        deploy.validate_no_other_media_mount(root, mounted("/var/lib/hsmibot/media-other"), "current")
        for source in (str(root), str(root / "objects"), "/var/lib/hsmibot"):
            with self.subTest(source=source), self.assertRaises(deploy.DeployError):
                deploy.validate_no_other_media_mount(root, mounted(source, "other"), "current")

    def test_clone_takes_image_defaults_from_new_image_and_env_only_from_env_file(self):
        old = container()
        old["Config"]["User"] = "1001"  # explicit `docker run --user` override is retained
        old["Config"]["Env"].append("MQTT_NAVIGATION_ENABLED=true")  # since removed from the env file
        new = deploy.clone_spec(old, IMAGE_CONFIG, "hsmibot-be:" + SHA, SHA, {"MQTT_ENABLED": "true"}, BROKER)
        self.assertEqual(new["Env"], ["MQTT_ENABLED=true", "FLYWAY_ENABLED=false", "SPRING_FLYWAY_ENABLED=false"])
        for key in ("Entrypoint", "WorkingDir", "Hostname"):
            self.assertNotIn(key, new)
        self.assertEqual(new["User"], "1001")
        self.assertNotIn("org.opencontainers.image.ref.name", new["Labels"])
        self.assertEqual(new["Labels"]["org.opencontainers.image.revision"], SHA)

    def test_clone_always_sets_the_release_broker_pin_whatever_the_previous_container_had(self):
        for previous in ([], None, [BROKER["host"] + ":103.48.81.200"],
                         [BROKER["host"].upper() + "=10.9.9.9", "other.example:10.0.0.1"], ["other.example:10.0.0.1", PIN]):
            with self.subTest(previous=previous):
                old = container()
                old["HostConfig"]["ExtraHosts"] = previous
                hosts = deploy.clone_spec(old, IMAGE_CONFIG, "new", SHA, {}, BROKER)["HostConfig"]["ExtraHosts"]
                self.assertEqual(hosts, [h for h in previous or [] if h.startswith("other.")] + [PIN])
                self.assertEqual(old["HostConfig"]["ExtraHosts"], previous)  # rollback target untouched

    def test_auto_remove_cannot_be_preserved(self):
        old = container()
        old["HostConfig"]["AutoRemove"] = True
        with self.assertRaises(deploy.DeployError):
            deploy.clone_spec(old, IMAGE_CONFIG, "new", SHA, {}, BROKER)

    def test_active_definitions_and_queued_executions_are_not_admission_blockers(self):
        deploy.check_admission({"active_executions": 0, "pending_commands": 0,
                                "enabled_schedules": 0, "awaiting_analysis": 0, "sync_requests": []}, [])

    def test_runtime_and_unapproved_sync_block_without_changing_records(self):
        for key in ("active_executions", "pending_commands", "enabled_schedules", "awaiting_analysis"):
            state = {k: 0 for k in ("active_executions", "pending_commands", "enabled_schedules", "awaiting_analysis")}
            state.update(sync_requests=[], **{key: 1})
            original = copy.deepcopy(state)
            with self.assertRaises(deploy.DeployError):
                deploy.check_admission(state, [])
            self.assertEqual(state, original)
        state.update({key: 0, "sync_requests": ["approved-id", "other-id"]})
        with self.assertRaises(deploy.DeployError):
            deploy.check_admission(state, ["approved-id"])
        state["sync_requests"] = ["approved-id"]
        deploy.check_admission(state, ["approved-id"])

    def test_future_versions_are_discovered_without_v53_target(self):
        history = [{"version": "53", "success": True}]
        migrations = {"53": {}, "54": {"file": "V54__next.sql", "sha256": "digest"}}
        policy = {"V54__next.sql": {"sha256": "digest", "backward_compatible": True, "compatible_from": ["53"]}}
        self.assertEqual(deploy.migration_plan(history, migrations, policy, "53"), (["54"], True))
        with self.assertRaises(deploy.DeployError):
            deploy.migration_plan(history, migrations, policy, "52")
        policy["V54__next.sql"]["backward_compatible"] = False
        self.assertEqual(deploy.migration_plan(history, migrations, policy, "53"), (["54"], False))

    def test_policy_reviews_every_migration_since_its_first_entry_with_current_checksums(self):
        # Fails at pull-request time instead of at deployment: a new V*.sql needs a reviewed entry.
        root = Path(deploy.__file__).parents[1]
        migrations = deploy.release_migrations(root)
        policy = json.loads((root / "deploy/migration-policy.json").read_text())
        files = {m["file"]: number for number, m in migrations.items()}
        self.assertTrue(set(policy) <= set(files), "policy names a missing migration")
        first = min((files[name] for name in policy), key=deploy.version)
        for number, migration in migrations.items():
            if deploy.version(number) >= deploy.version(first):
                entry = policy.get(migration["file"])
                self.assertIsNotNone(entry, migration["file"] + " needs a deploy/migration-policy.json entry")
                self.assertEqual(entry["sha256"], migration["sha256"], migration["file"] + " changed after review")
                self.assertIs(type(entry["backward_compatible"]), bool)

    def test_unknown_changed_failed_or_out_of_order_migrations_are_refused(self):
        source = {"53": {}, "54": {"file": "V54__next.sql", "sha256": "digest"}}
        for history, policy in [
            ([{"version": "53", "success": False}], {}),
            ([{"version": "55", "success": True}], {}),
            ([{"version": "53", "success": True}], {}),
            ([{"version": "53", "success": True}], {"V54__next.sql": {"sha256": "wrong", "backward_compatible": True}}),
            ([{"version": "54", "success": True}], {})]:
            with self.subTest(history=history, policy=policy), self.assertRaises(deploy.DeployError):
                deploy.migration_plan(history, source, policy, "53")

    def test_retention_only_removes_owned_future_automatic_backups(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = FakeDeployment(Path(tmp))
            root = Path(r.c["backup_dir"])
            root.mkdir()
            protected = root / "before-v51-v53-20261102T170730Z.dump"
            protected.write_bytes(b"recovery")
            paths = []
            for number in range(4):
                p = root / (f"auto-2026110{number+1}T000000Z-" + SHA + ".dump")
                p.write_bytes(b"backup")
                paths.append(p)
            r.backup_path = paths[-1]
            r.retain_backups()
            self.assertTrue(protected.exists())
            self.assertTrue(paths[-1].exists())
            self.assertEqual(len(list(root.glob("auto-*.dump"))), 2)

    def test_real_runner_never_places_database_password_in_tool_arguments(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = deploy.Deployment({"state_dir": tmp}, SHA)
            calls = []
            r.docker = lambda *args, **kwargs: calls.append((args, kwargs)) or ""
            r.tool("fake:1", ["pg_dump"], {"PGPASSWORD": SECRET})
            argv, kw = calls[0]
            self.assertNotIn(SECRET, " ".join(argv))
            self.assertEqual(kw["env"]["PGPASSWORD"], SECRET)
            self.assertIn("PGPASSWORD", argv)


FAKE_DOCKER = r"""#!/usr/bin/env bash
# Answers only what verify-backend-mqtt.sh asks; ExtraHosts doubles as the container's /etc/hosts.
case "$1" in
  inspect) case "$3" in
      *State.Running*) echo true ;;
      *State.StartedAt*) echo 2026-11-03T00:00:00Z ;;
      *Config.Image*) echo "$FAKE_IMAGE" ;;
      *ExtraHosts*) printf '%s\n' "$FAKE_EXTRA_HOSTS" ;;
    esac ;;
  exec) shift 2
    case "$1" in
      getent) printf '%s\n' "$FAKE_EXTRA_HOSTS" | awk -F'[:=]' -v h="$3" '$1 == h { print $2 "  " h; f = 1; exit } END { exit !f }' ;;
      cat) printf '%s\n' "$FAKE_TCP" ;;
    esac ;;
  logs) echo 'INFO 1 --- [MQTT Call] c.h.workflow.mqtt.PahoMqttWire : MQTT command subscriptions granted' ;;
esac
"""


class DnsPinHealthTests(unittest.TestCase):
    """Real Deployment.health() and the real verify-backend-mqtt.sh; only docker and curl are fake binaries."""

    def health(self, extra_hosts, curl="echo '{\"status\":\"UP\"}'", **kwargs):
        with tempfile.TemporaryDirectory() as tmp:
            bin_dir = Path(tmp)
            (bin_dir / "docker").write_text(FAKE_DOCKER)
            (bin_dir / "curl").write_text("#!/usr/bin/env bash\n" + curl + "\n")
            for tool in ("docker", "curl"):
                (bin_dir / tool).chmod(0o755)
            a, b, c, d = (int(n) for n in BROKER["ip"].split("."))
            tcp = "   0: 0200A8C0:A1B2 %02X%02X%02X%02X:%04X 01 00000000:00000000" % (d, c, b, a, BROKER["port"])
            r = deploy.Deployment({"state_dir": tmp, "http_url": "http://127.0.0.1/actuator/health/readiness",
                                   "stability_seconds": 0, "startup_timeout": 0}, SHA)
            r.release, r.broker = Path(__file__).parents[2], dict(BROKER)
            r.inspect = lambda _: container("new", r.image)
            r.docker = lambda *args, **kwargs: "Started HsmibotApplication\nInitialized JPA EntityManagerFactory\nHikariPool-1 - Start completed."
            out = io.StringIO()
            env = {"PATH": str(bin_dir) + os.pathsep + os.environ["PATH"], "FAKE_IMAGE": r.image, "FAKE_TCP": tcp,
                   "FAKE_EXTRA_HOSTS": "\n".join(extra_hosts), "MQTT_VERIFY_TIMEOUT_SECONDS": "0"}
            with patch.dict(os.environ, env), contextlib.redirect_stdout(out):
                try:
                    r.health("new", r.image, **kwargs)
                    return True, out.getvalue()
                except deploy.DeployError:
                    return False, out.getvalue()

    def test_candidate_cloned_from_unpinned_backend_passes_with_the_release_pin(self):
        old = container()
        old["HostConfig"]["ExtraHosts"] = ["other.example:10.0.0.1"]
        spec = deploy.clone_spec(old, IMAGE_CONFIG, "new", SHA, {}, BROKER)
        ok, output = self.health(spec["HostConfig"]["ExtraHosts"])
        self.assertTrue(ok, output)
        self.assertIn("dns_pin=OK " + PIN, output)
        self.assertIn("BACKEND_MQTT=PASS", output)

    def test_http_only_check_of_unpinned_previous_backend_reports_mqtt_unverified(self):
        ok, output = self.health(["other.example:10.0.0.1"], fresh=False, verify_mqtt=False)
        self.assertTrue(ok, output)
        self.assertIn("BACKEND_HTTP=PASS", output)
        self.assertIn("BACKEND_MQTT=UNVERIFIED", output)
        self.assertNotIn("MQTT_HEALTH", output)
        self.assertNotIn("BACKEND_MQTT=PASS", output)
        for curl in ("exit 22", "echo '{\"status\":\"DOWN\"}'"):
            with self.subTest(curl=curl):
                ok, output = self.health(["other.example:10.0.0.1"], curl=curl, fresh=False, verify_mqtt=False)
                self.assertFalse(ok, output)
                self.assertNotIn("BACKEND_HTTP=PASS", output)

    def test_missing_or_wrong_pin_fails_deployment_health(self):
        for hosts, reason in ((["other.example:10.0.0.1"], "DNS_PIN=MISSING"),
                              ([BROKER["host"] + ":103.48.81.200"], "DNS_PIN=MISSING")):
            with self.subTest(hosts=hosts):
                ok, output = self.health(hosts)
                self.assertFalse(ok)
                self.assertIn(reason, output)
                self.assertNotIn("BACKEND_MQTT=PASS", output)


PROJECT = "abcdefghijklmnopqrst"
E5BD = "e5bd00d113ada5e41ccd31148e73124d64587e7b"
POOLER = "aws-0-ap-southeast-1.pooler.supabase.com"


class PreflightHarness(deploy.Deployment):
    """The real preflight; only Docker, Git, psql, Flyway and HTTP/MQTT probes are answered offline."""

    def __init__(self, config, containers, history, runtime):
        super().__init__(config, SHA)
        self.containers, self.history, self.runtime, self.calls = containers, history, runtime, []
        self.pin_text = PIN_FILE.read_text()  # the tracked release pin unless a test replaces it
        self.files, self.policy, self.http_ok = ("V1__base.sql", "V53__endpoint_zone_order.sql"), {}, True
        # Where `<image>:<sha>` resolves. None means the running Backend's own image, which is the
        # normal case; a test sets it to model a tag re-pointed by a rebuild of the same commit.
        self.tag_image_id = None

    def docker(self, *args, **kwargs):
        self.calls.append(args)
        if args[:2] == ("info", "--format"):
            return "/" if "DockerRootDir" in args[2] else "27.0"
        if args[0] == "ps":
            return "\n".join(c["Id"] for c in self.containers.values() if c["State"]["Running"])
        if args[:2] == ("image", "inspect"):
            current = next(c for c in self.containers.values() if c["Name"] == "/hsmibot-be")
            return json.dumps([{"Id": self.tag_image_id or current["Image"], "Config": IMAGE_CONFIG}])
        raise AssertionError("preflight must not change Docker state: " + " ".join(args))

    def inspect(self, name):
        return copy.deepcopy(next(c for c in self.containers.values() if name in (c["Id"], c["Name"][1:])))

    def run(self, args, **kwargs):
        self.calls.append(tuple(args))
        return SHA + "\n" if "rev-parse" in args else ""

    def extract_release(self, repo):
        migrations = self.release / "src/main/resources/db/migration"
        migrations.mkdir(parents=True)
        for name in self.files:
            (migrations / name).write_text("SELECT 1;")
        (self.release / "deploy").mkdir()
        (self.release / "deploy/migration-policy.json").write_text(json.dumps(self.policy))
        if self.pin_text is not None:
            (self.release / "deploy/mqtt-broker.conf").write_text(self.pin_text)

    def pg(self, program, args=(), *, sql=None, output_file=None):
        self.calls.append((program, sql))
        return json.dumps({"database": "postgres", "schema": "public", "history": self.history, **self.runtime})

    def flyway(self, goal, *, pending=False):
        self.calls.append(("flyway", goal))

    def health(self, container, image, *, legacy=False, fresh=True, verify_mqtt=True):
        self.calls.append(("health", container, image, legacy, fresh, verify_mqtt))
        self.log("BACKEND_HTTP=PASS" if self.http_ok else "BACKEND_HTTP=FAIL")
        deploy.require(self.http_ok, "HTTP readiness timeout")
        # verify-backend-mqtt.sh step 2: the container's ExtraHosts must hold the release pin.
        hosts = self.inspect(container)["HostConfig"].get("ExtraHosts") or []
        deploy.require(not verify_mqtt or self.broker["host"] + ":" + self.broker["ip"] in hosts,
                       "Command failed: bash exit=1 (MQTT_HEALTH=FAIL DNS_PIN=MISSING)")


class RealPreflightTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        # Resolved: validate_media_root refuses a symlinked Media root, and the platform temporary
        # directory is reached through one on macOS. A no-op where /tmp is already a real path.
        self.root = Path(self.tmp.name).resolve()
        (self.root / "repo").mkdir()
        (self.root / "media").mkdir()
        self.env = {"MQTT_ENABLED": "true", "MQTT_ROBOT_DATABASE_ID": "1",
                    "SUPABASE_URL": "https://" + PROJECT + ".supabase.co",
                    "SUPABASE_RUNTIME_DB_URL": "jdbc:postgresql://" + POOLER + ":6543/postgres?prepareThreshold=0",
                    "SUPABASE_DB_PASSWORD": SECRET,
                    "MQTT_URI": "ssl://" + BROKER["host"] + ":" + str(BROKER["port"])}
        self.pin_text = PIN_FILE.read_text()
        self.config = {"enabled": True, "environment": "production", "expected_hostname": "vps-test",
                       "media_storage_host_root": str(self.root / "media"),
                       "repo_dir": str(self.root / "repo"), "env_file": str(self.root / "app.env"),
                       "state_dir": str(self.root / "state"), "backup_dir": str(self.root / "backups"),
                       "http_url": "http://127.0.0.1:8080/actuator/health/readiness",
                       "bootstrap_old_image": "hsmibot-be:ba45991", "bootstrap_old_schema": "53",
                       "bootstrap_http_url": "http://127.0.0.1:8080/swagger-ui/index.html",
                       "db": {"url": "jdbc:postgresql://" + POOLER + ":5432/postgres?sslmode=require",
                              "user": "postgres." + PROJECT, "password_env": "SUPABASE_DB_PASSWORD",
                              "expected_database": "postgres"}}
        old = container("0123456789abcdef", "hsmibot-be:ba45991", labels={})
        self.containers = {"old": old}
        self.history = [{"installed_rank": 1, "version": "1", "checksum": 1, "success": True},
                        {"installed_rank": 2, "version": "53", "checksum": 2, "success": True}]
        self.runtime = {"active_executions": 0, "pending_commands": 0, "enabled_schedules": 0,
                        "awaiting_analysis": 0, "sync_requests": []}
        self.files, self.policy, self.http_ok = ("V1__base.sql", "V53__endpoint_zone_order.sql"), {}, True
        self.tag_image_id = None

    def deployed_current(self):
        current = container("current", "hsmibot-be:" + SHA,
                            labels={"com.hsmibot.backend": "true", "com.hsmibot.readiness": "v1",
                                    "com.hsmibot.schema": "53", "org.opencontainers.image.revision": SHA})
        effective_env = {**deploy.environment_map(IMAGE_CONFIG["Env"]),
                         **deploy.desired_environment(self.env, self.root / "media")}
        current["Config"]["Env"] = [key + "=" + value for key, value in effective_env.items()]
        current["HostConfig"]["Binds"].append(str(self.root / "media") + ":/app/var/media")
        self.containers = {"current": current}
        state = Path(self.config["state_dir"])
        state.mkdir(exist_ok=True)
        (state / "active.json").write_text(json.dumps(
            {"outcome": "success", "sha": SHA, "candidate_id": current["Id"]}))
        return current

    def preflight(self, mode=0o600):
        env_path = Path(self.config["env_file"])
        env_path.write_text("".join(k + "=" + v + "\n" for k, v in self.env.items()))
        env_path.chmod(mode)
        Path(self.config["state_dir"]).mkdir(exist_ok=True)
        r = PreflightHarness(self.config, self.containers, self.history, self.runtime)
        r.pin_text, r.files, r.policy, r.http_ok = self.pin_text, self.files, self.policy, self.http_ok
        r.tag_image_id = self.tag_image_id
        out = io.StringIO()
        with patch.object(deploy.socket, "gethostname", return_value="vps-test"), \
                patch.object(deploy.shutil, "which", return_value="/usr/bin/tool"), \
                patch.object(deploy.shutil, "disk_usage", return_value=SimpleNamespace(free=10**12)), \
                contextlib.redirect_stdout(out):
            try:
                r.preflight()
            finally:
                r.output = out.getvalue()
        return r

    def hand_recreated_e5bd00d(self):
        """Production on 2026-11-03: hsmibot-be recreated by hand from e5bd00d (no labels, no broker pin),
        operator-verified bootstrap image/schema 54, V55 pending."""
        old = container("0123456789abcdef", "hsmibot-be:" + E5BD, labels={})
        old["HostConfig"]["ExtraHosts"] = ["other.example:10.0.0.1"]
        self.containers["old"] = old
        self.config.update(bootstrap_old_image="hsmibot-be:" + E5BD, bootstrap_old_schema="54")
        self.history.append({"installed_rank": 3, "version": "54", "checksum": 3, "success": True})
        self.files = ("V1__base.sql", "V53__endpoint_zone_order.sql", "V54__safety_evaluation.sql", "V55__map_key_sequences.sql")
        digest = hashlib.sha256(b"SELECT 1;").hexdigest()
        self.policy = {"V54__safety_evaluation.sql": {"sha256": digest, "backward_compatible": True,
                                                      "compatible_from": ["50", "51", "52", "53"]},
                       "V55__map_key_sequences.sql": {"sha256": digest, "backward_compatible": True,
                                                      "compatible_from": ["50", "51", "52", "53", "54"]}}

    def refused(self, message, **kwargs):
        with self.assertRaises(deploy.DeployError) as error:
            self.preflight(**kwargs)
        self.assertIn(message, str(error.exception))

    def test_bootstrap_previous_release_over_session_pooler_passes_read_only(self):
        r = self.preflight()
        self.assertEqual((r.expected_version, r.pending, r.rollback_safe, r.previous_schema), ("53", [], True, "53"))
        self.assertEqual(r.broker, BROKER)
        self.assertTrue(r.previous_restorable)  # pinned bootstrap Backend: full MQTT check, rollback target
        self.assertIn(("health", "0123456789abcdef", "hsmibot-be:ba45991", True, False, True), r.calls)
        self.assertEqual([c[1] for c in r.calls if c[0] == "flyway"], ["info", "validate"])
        self.assertIn(SECRET, r.secrets)
        self.assertFalse(any(SECRET in json.dumps(c) for c in r.calls))

    def test_same_sha_and_unchanged_runtime_config_is_already_current(self):
        self.deployed_current()
        r = self.preflight()
        self.assertTrue(r.already_current)
        self.assertNotIn(SECRET, r.output)

    def test_same_sha_env_add_edit_and_delete_require_official_redeployment(self):
        scenarios = ("add", "edit", "delete")
        for scenario in scenarios:
            with self.subTest(scenario=scenario):
                self.setUp()
                if scenario in ("edit", "delete"):
                    self.env["APP_RUNTIME_MARKER"] = "old"
                self.deployed_current()
                if scenario == "add":
                    self.env["APP_RUNTIME_MARKER"] = "new"
                elif scenario == "edit":
                    self.env["APP_RUNTIME_MARKER"] = "new"
                else:
                    del self.env["APP_RUNTIME_MARKER"]
                r = self.preflight()
                self.assertFalse(r.already_current)
                self.assertNotIn(SECRET, r.output)

    def test_a_rebuilt_tag_resolving_elsewhere_is_not_already_current(self):
        """BuildKit re-exports the image on every build, so rebuilding one commit produces a new
        image ID under the same `<image>:<sha>` tag. If a build landed without a cutover, that tag
        resolves to the new ID while the Backend still runs the old one. already_current compares
        image IDs rather than tags, so it must answer no and let the full deployment run."""
        self.deployed_current()
        self.tag_image_id = "sha256:" + "b" * 64
        r = self.preflight()
        self.assertFalse(r.already_current)
        self.assertNotIn(SECRET, r.output)

    def test_same_sha_ambiguous_runtime_metadata_fails_closed(self):
        current = self.deployed_current()
        current["Config"]["Env"].append("MQTT_ENABLED=false")
        r = self.preflight()
        self.assertFalse(r.already_current)
        self.assertNotIn(SECRET, r.output)

    def test_missing_media_directory_blocks_preflight(self):
        (self.root / "media").rmdir()
        self.refused("Media storage directory missing")

    def test_transaction_pooler_and_other_project_are_refused(self):
        self.config["db"]["url"] = "jdbc:postgresql://" + POOLER + ":6543/postgres?sslmode=require"
        self.refused("port 5432")
        self.config["db"]["url"] = "jdbc:postgresql://" + POOLER + ":5432/postgres?sslmode=require"
        self.config["db"]["user"] = "postgres.otherproject"
        self.refused("Session pooler differs")
        self.config["db"]["user"] = "postgres." + PROJECT
        self.config["db"]["url"] = "jdbc:postgresql://pgbouncer.internal:5432/postgres?sslmode=require"
        self.refused("PgBouncer")

    def test_mqtt_uri_must_be_tls_to_the_pinned_broker(self):
        for uri in ("tcp://" + BROKER["host"] + ":1883", "ssl://broker.other:" + str(BROKER["port"]),
                    "ssl://" + BROKER["host"] + ":1884", "ssl://" + BROKER["ip"] + ":" + str(BROKER["port"]), ""):
            with self.subTest(uri=uri):
                self.env["MQTT_URI"] = uri
                self.refused("MQTT_URI must be TLS ssl://")

    def test_missing_or_invalid_release_pin_is_refused(self):
        for text in (None, "MQTT_BROKER_HOST=" + BROKER["host"] + "\nMQTT_BROKER_IP=not-an-ip\nMQTT_BROKER_PORT=8883\n"):
            with self.subTest(text=text):
                self.pin_text = text
                self.refused("MQTT broker pin")

    def test_database_tls_is_required(self):
        self.config["db"]["url"] = "jdbc:postgresql://" + POOLER + ":5432/postgres"
        self.refused("TLS")

    def test_readable_env_file_is_refused(self):
        self.refused("private (0600)", mode=0o644)

    def test_second_backend_consumer_is_refused(self):
        other = container("fedcba9876543210", "hsmibot-be:other", labels={})
        other["Name"] = "/hsmibot-be-staging"
        self.containers["other"] = other
        self.refused("Another Backend consumer is running")

    def test_stopped_or_unknown_previous_backend_is_refused(self):
        self.containers["old"]["State"]["Running"] = False
        self.refused("must not start it")
        self.containers["old"] = container("0123456789abcdef", "hsmibot-be:unknown", labels={})
        self.refused("Previous image schema is unknown")

    def test_incomplete_or_migration_failed_journal_is_refused(self):
        state = Path(self.config["state_dir"])
        state.mkdir()
        for outcome in ("in_progress", "needs_review"):
            (state / "active.json").write_text(json.dumps({"outcome": outcome}))
            self.refused("requires operator review")

    def test_retry_after_retryable_failure_replaces_stale_release(self):
        state = Path(self.config["state_dir"])
        stale = state / "releases" / SHA
        stale.mkdir(parents=True)
        (stale / "leftover").write_text("from the failed run")
        (state / "active.json").write_text(json.dumps({"outcome": "failed_before_migration", "sha": SHA}))
        r = self.preflight()
        self.assertFalse((stale / "leftover").exists())
        self.assertFalse(r.already_current)

    def test_busy_runtime_holds_deployment_before_any_change(self):
        self.runtime["active_executions"] = 1
        self.refused("NO-GO runtime admission: active_executions")

    def test_hand_recreated_bootstrap_backend_without_pin_passes_with_http_only_and_no_rollback_target(self):
        self.hand_recreated_e5bd00d()
        r = self.preflight()
        self.assertEqual((r.previous_schema, r.expected_version, r.pending, r.rollback_safe), ("54", "55", ["55"], True))
        self.assertFalse(r.previous_restorable)
        self.assertIn(("health", "0123456789abcdef", "hsmibot-be:" + E5BD, True, False, False), r.calls)
        self.assertIn("PREVIOUS_MQTT=UNVERIFIED reason=dns_pin_missing", r.output)
        self.assertEqual([c[1] for c in r.calls if c[0] == "flyway"], ["info", "validate"])
        self.assertTrue(any(c[0] == "psql" for c in r.calls))  # runtime admission still read
        spec = deploy.clone_spec(r.old, IMAGE_CONFIG, r.image, SHA, r.env, r.broker, r.expected_version)
        self.assertIn(PIN, spec["HostConfig"]["ExtraHosts"])  # the candidate always gets the pin

    def test_unpinned_backend_of_another_image_is_refused_before_any_check(self):
        self.hand_recreated_e5bd00d()
        self.containers["old"]["Config"]["Image"] = "hsmibot-be:" + "f" * 40
        self.refused("Previous image schema is unknown")

    def test_unpinned_backend_created_by_this_deployer_still_fails_mqtt_health(self):
        # Only the bootstrap path is relaxed: a labelled deployment generation must keep its pin.
        self.hand_recreated_e5bd00d()
        self.containers["old"]["Config"]["Labels"].update({"com.hsmibot.schema": "54", "com.hsmibot.readiness": "v1"})
        self.refused("DNS_PIN=MISSING")

    def test_unpinned_bootstrap_backend_keeps_http_admission_and_migration_gates(self):
        for change, message in (("http", "HTTP readiness timeout"),
                                ("busy", "NO-GO runtime admission: active_executions"),
                                ("unreviewed", "lacks checksum-bound compatibility review: V55__map_key_sequences.sql"),
                                ("schema", "Migration not reviewed against previous image schema 53")):
            with self.subTest(change=change):
                self.setUp()
                self.hand_recreated_e5bd00d()
                if change == "http":
                    self.http_ok = False
                elif change == "busy":
                    self.runtime["active_executions"] = 1
                elif change == "unreviewed":
                    del self.policy["V55__map_key_sequences.sql"]
                else:  # bootstrap schema older than V55's reviewed range would need V54 pending
                    self.history.pop()
                    self.config["bootstrap_old_schema"] = "53"
                    self.policy["V54__safety_evaluation.sql"]["compatible_from"] = ["52"]
                self.refused(message)

    def test_pending_migration_needs_checksum_bound_review(self):
        self.history.pop()
        self.refused("lacks checksum-bound compatibility review: V53__endpoint_zone_order.sql")


if __name__ == "__main__":
    unittest.main()


class RetentionReportTests(CleanupHarness, unittest.TestCase):
    """Build-cache retention and the post-cleanup storage report (deploy/README.md section 8).

    These run through the real execute(), so they also prove the reports are advisory: they
    cannot turn a successful deployment into a failure, and a failure in one does not
    suppress the others.
    """

    def prunes(self, r):
        return [c for c in r.calls if c[:2] == ("buildx", "prune")]

    def successful(self, r):
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("DEPLOY_SUCCESS", output)
        return output

    # --- build cache -------------------------------------------------------
    def test_the_cache_is_bounded_by_default_without_any_configuration(self):
        r = self.runner()
        self.output = self.successful(r)
        self.assertEqual(self.prunes(r), [("buildx", "prune", "--force", "--filter", "until=168h"),
                                          ("buildx", "prune", "--force", "--max-used-space=8589934592")])
        self.assertIn("BE_BUILD_CACHE=PASS max_age_hours=168 max_used_bytes=8589934592"
                      " age=PASS ceiling=PASS", self.output)

    def test_the_vps_can_switch_the_policy_off(self):
        r = self.runner(build_cache={"enabled": False})
        output = self.successful(r)
        self.assertIn("BE_BUILD_CACHE=SKIPPED reason=disabled", output)
        self.assertEqual(self.prunes(r), [])

    def test_each_bound_is_applied_as_its_own_call_so_the_ceiling_is_enforceable(self):
        """Buildx turns `until=` into BuildKit's KeepDuration, which restricts *which* records may be
        deleted. A cache the next deployment reuses is never older than the cut-off, so a single call
        carrying both bounds would delete nothing and leave the ceiling unenforced however far over
        it the store is. The ceiling therefore has to travel on its own."""
        r = self.runner(build_cache={"enabled": True, "max_age_hours": 72, "max_used_bytes": 2 * 1024**3})
        output = self.successful(r)
        self.assertEqual(self.prunes(r), [("buildx", "prune", "--force", "--filter", "until=72h"),
                                          ("buildx", "prune", "--force", "--max-used-space=2147483648")])
        for call in self.prunes(r):
            self.assertNotIn("--all", call)
            self.assertNotIn("-a", call)
            self.assertEqual(len([a for a in call if a.startswith("--max-used-space=") or a == "--filter"]), 1, call)
        # Each pass reports its own status and its own reclaimed bytes.
        for name in ("age", "ceiling"):
            self.assertIn("BE_BUILD_CACHE_PASS pass=" + name + " status=PASS exit=0"
                          " reclaimed=1.5GB reclaimed_bytes=1500000000", output)
        self.assertIn("BE_BUILD_CACHE=PASS max_age_hours=72 max_used_bytes=2147483648"
                      " age=PASS ceiling=PASS", output)

    def test_the_age_pass_runs_before_the_ceiling_pass(self):
        """Cheap first: evicting what is genuinely stale may already bring the store under the
        ceiling, so the least-recently-used eviction has less to do."""
        r = self.runner()
        self.successful(r)
        self.assertEqual(["--filter" in c for c in self.prunes(r)], [True, False])

    def test_an_unbounded_or_tiny_policy_is_refused_and_prunes_nothing(self):
        for policy in ({"max_age_hours": 0},
                       {"max_age_hours": 99999},
                       {"max_used_bytes": 1024},
                       {"max_age_hours": "forever"},
                       {"max_used_bytes": None}):
            with self.subTest(policy=policy):
                r = self.runner(build_cache=policy)
                output = self.successful(r)
                self.assertIn("BE_BUILD_CACHE_WARNING", output)
                self.assertEqual(self.prunes(r), [])

    def test_a_cache_prune_failure_leaves_the_deployment_successful(self):
        r = self.runner(failure="build_cache", build_cache={"enabled": True})
        output = self.successful(r)
        self.assertIn("BE_BUILD_CACHE_WARNING", output)
        # The report after it still runs, so one advisory failure never hides the rest.
        self.assertIn("BE_RETAINED reason=current", output)
        self.assertIn("BE_STORAGE_FS which=root", output)

    def test_a_failed_deployment_never_touches_the_build_cache(self):
        for failure in ("preflight", "build", "backup", "migration"):
            with self.subTest(failure=failure):
                r = self.runner(failure=failure, build_cache={"enabled": True})
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    code = r.execute()
                self.assert_safe(r)
                self.assertEqual(code, 1)
                self.assertEqual(self.prunes(r), [])
                self.assertNotIn("BE_BUILD_CACHE=PASS", out.getvalue())

    # --- storage report ----------------------------------------------------
    def test_the_report_names_the_retained_current_and_previous_generation(self):
        r = self.runner()
        output = self.successful(r)
        self.assertIn("BE_RETAINED reason=current container=hsmibot-be", output)
        self.assertIn("BE_RETAINED reason=previous_rollback", output)
        self.assertIn("image=sha256:new", output)

    def test_the_report_covers_every_filesystem_the_deployment_uses(self):
        r = self.runner()
        output = self.successful(r)
        for which in ("root", "docker", "state"):
            self.assertIn("BE_STORAGE_FS which=" + which, output)
        self.assertIn("free_bytes=", output)

    def test_a_cleanup_failure_still_produces_the_storage_report(self):
        r = self.runner(failure="cleanup")
        output = self.successful(r)
        self.assertIn("BE_CLEANUP_WARNING", output)
        self.assertIn("BE_RETAINED reason=current", output)
        self.assertIn("BE_STORAGE_FS which=docker", output)

    def test_reports_never_remove_anything(self):
        r = self.runner(build_cache={"enabled": True})
        before = len(self.removals(r))
        self.successful(r)
        removals = self.removals(r)
        # Only cleanup() removes, and only retired generations: g1 and g2 here.
        self.assertEqual(len(removals) - before, 4, removals)
        for call in removals:
            self.assertNotIn("sha256:new", call)
            self.assertNotIn("sha256:old", call)

    def test_the_report_includes_dockers_own_storage_breakdown(self):
        r = self.runner()
        output = self.successful(r)
        self.assertIn("BE_STORAGE_DOCKER Images 4 2 900MB 300MB", output)
        self.assertIn("BE_STORAGE_DOCKER Build Cache 12 0 1.5GB 1.5GB", output)

    def test_the_only_system_call_is_the_read_only_report(self):
        r = self.runner(build_cache={"enabled": True})
        self.successful(r)
        self.assertEqual([c for c in r.calls if c and c[0] == "system"], [("system", "df")])

    def test_an_unavailable_storage_report_leaves_the_deployment_successful(self):
        r = self.runner(failure="system_df")
        output = self.successful(r)
        self.assertIn("BE_STORAGE_DOCKER=UNKNOWN", output)
        self.assertIn("BE_STORAGE_FS which=root", output)


class BuildxTests(CleanupHarness, unittest.TestCase):
    """The build invocation itself: which builder runs, where the image lands, and what it is called."""

    def builds(self, r):
        return [c for c in r.calls if c[:2] == ("buildx", "build")]

    def test_the_release_is_built_with_buildx_and_loaded_into_the_local_image_store(self):
        r = self.runner()
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertEqual(self.builds(r), [(
            "buildx", "build", "--progress", "plain", "--platform", "linux/amd64",
            "--build-arg", "GIT_SHA=" + SHA, "--tag", r.image, "--load", str(r.release))])

    def test_the_image_tag_stays_the_immutable_commit_tag(self):
        r = self.runner()
        self.run_deployment(r)
        tag = self.builds(r)[0][self.builds(r)[0].index("--tag") + 1]
        self.assertEqual(tag, "hsmibot-be:" + SHA)
        self.assertNotIn("latest", tag)
        # GIT_SHA is what the Dockerfile turns into org.opencontainers.image.revision, the label
        # cleanup and rollback identify a deployed revision by.
        self.assertIn("GIT_SHA=" + SHA, self.builds(r)[0])

    def test_the_platform_is_explicit_and_only_a_linux_platform_is_accepted(self):
        r = self.runner(build_platform="linux/arm64")
        self.run_deployment(r)
        self.assertIn("linux/arm64", self.builds(r)[0])
        for invalid in ("", "windows/amd64", "linux/amd64; rm -rf /", "../../etc"):
            with self.subTest(platform=invalid):
                r = self.runner(build_platform=invalid)
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    code = r.execute()
                self.assertEqual(code, 1)
                self.assertIn("Invalid build_platform", out.getvalue())
                self.assertEqual(self.builds(r), [])

    def test_a_build_failure_leaves_the_running_backend_and_skips_every_later_stage(self):
        r = self.runner(failure="build")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = r.execute()
        output = out.getvalue()
        self.assertEqual(code, 1)
        self.assertIn("DEPLOY_FAILED stage=build", output)
        self.assertIn("ROLLBACK=NOT_ATTEMPTED", output)
        journal = json.loads((r.state_dir / "active.json").read_text())
        self.assertEqual(journal["outcome"], "failed_before_migration")
        self.assertTrue(r.containers["old"]["State"]["Running"])
        self.assertEqual([c for c in r.calls if c[0] == "pg_dump" or c == ("flyway", "migrate")], [])
        self.assertEqual(self.prunes_of(r), [])

    def prunes_of(self, r):
        return [c for c in r.calls if c[:2] == ("buildx", "prune")]

    def test_the_build_never_prunes_and_the_prune_never_builds(self):
        """Ordering invariant: nothing is reclaimed before the image, backup, migration and cutover."""
        r = self.runner()
        self.run_deployment(r)
        order = [c[:2] for c in r.calls if c[:2] in (("buildx", "build"), ("buildx", "prune"))
                 or c[0] == "pg_dump" or c == ("flyway", "migrate")]
        self.assertEqual(order[0], ("buildx", "build"))
        self.assertEqual(order[-1], ("buildx", "prune"))
        self.assertIn(("pg_dump",), [(c,) for c in [o[0] for o in order]])

    def test_a_digest_pinned_infrastructure_image_is_never_removed(self):
        """The broker and database images are pinned by digest and carry no deployment labels."""
        r = self.runner()
        pinned = "sha256:" + "e" * 64
        broker = container("broker", "eclipse-mosquitto@" + pinned, labels={})
        broker["Name"] = "/hsmibot-c6-broker-broker-1"
        r.containers["broker"] = broker
        r.images[pinned] = {"Id": pinned, "RepoTags": ["eclipse-mosquitto@" + pinned],
                            "Config": {"Labels": {}}}
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("broker", r.containers)
        self.assertIn(pinned, r.images)
        for call in self.removals(r):
            self.assertNotIn(pinned, call)
            self.assertNotIn("broker", call)


class RebuiltImageTests(CleanupHarness, unittest.TestCase):
    """Rebuilding one commit yields a new image ID under the same tag, which leaves the image the
    Backend is actually running with no tags at all. Observed on the VPS on 2026-11-16: two builds
    of the identical source produced different image IDs. Retention, already_current and rollback
    must all key off identity, never off a tag still resolving to what a container runs."""

    def rebuilt(self, r):
        """`hsmibot-be:<sha>` and the previous generation's tag re-pointed at fresh rebuilds, so the
        images the running and rollback containers use keep their IDs but lose their tags."""
        r.images["sha256:new"]["RepoTags"] = []
        r.images["sha256:prev"]["RepoTags"] = []
        r.images["sha256:rebuild-current"] = image("sha256:rebuild-current", r.image, revision=SHA)
        r.images["sha256:rebuild-prev"] = image("sha256:rebuild-prev", "hsmibot-be:" + REV2, revision=REV2)

    def after_cutover(self, r):
        r.containers = {"new": container("new", r.image), "prev": generation("prev", "20261102T000000Z", REV2),
                        "g1": generation("g1", "20261101T000000Z", REV1)}
        r.images = {"sha256:new": image("sha256:new", r.image, revision=SHA),
                    "sha256:prev": image("sha256:prev", "hsmibot-be:" + REV2, revision=REV2),
                    "sha256:g1": image("sha256:g1", "hsmibot-be:" + REV1, revision=REV1)}
        return r

    def test_an_untagged_image_a_container_still_uses_is_never_removed(self):
        """The `<none>`-tagged image is the one in production: on the VPS the running broker's image
        carries no tag. Cleanup must retain by image ID, and never reason from the absent tag."""
        r = self.after_cutover(self.runner())
        self.rebuilt(r)
        output = self.clean_after_success(r)
        for kept in ("sha256:new", "sha256:prev"):
            self.assertIn(kept, r.images, output)
            self.assertNotIn(("image", "rm", kept), r.calls)
        self.assertEqual(set(r.containers), {"new", "prev"})
        self.assertIn("BE_CLEANUP=PASS", output)

    def test_the_rebuilt_tags_themselves_are_left_alone(self):
        """Those rebuilds belong to no retired container, so cleanup has no claim on them. It only
        removes an image a generation it just retired owned, proven by its revision label."""
        r = self.after_cutover(self.runner())
        self.rebuilt(r)
        self.clean_after_success(r)
        for untouched in ("sha256:rebuild-current", "sha256:rebuild-prev"):
            self.assertIn(untouched, r.images)
        self.assertEqual(self.removals(r), [("rm", "g1"), ("image", "rm", "sha256:g1")])

    def test_a_retired_generation_image_is_removed_on_its_label_not_on_having_a_tag(self):
        """The obsolete generation's own tag is gone too, so the only evidence left is the ownership
        chain: a stopped, labelled generation this deployer retired, whose image carries the
        revision label matching the tag that container ran. That is what authorises the removal --
        the missing tag neither authorises nor blocks it."""
        r = self.after_cutover(self.runner())
        self.rebuilt(r)
        r.images["sha256:g1"]["RepoTags"] = []
        self.clean_after_success(r)
        self.assertNotIn("sha256:g1", r.images)
        # Same untagged image, wrong revision label: ownership is unproven, so it stays.
        r = self.after_cutover(self.runner())
        self.rebuilt(r)
        r.images["sha256:g1"] = image("sha256:g1", "hsmibot-be:" + REV1, revision="development")
        r.images["sha256:g1"]["RepoTags"] = []
        output = self.clean_after_success(r)
        self.assertIn("sha256:g1", r.images)
        self.assertIn("retained_image=hsmibot-be:" + REV1 + " reason=unexpected_tags_or_revision", output)

    def test_rollback_restarts_the_previous_container_and_resolves_no_tag(self):
        """The rollback target is a stopped container, so a re-pointed tag cannot redirect it. The
        rollback path must never turn a tag into an image ID."""
        r = self.runner(failure="http")
        before = len(r.calls)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = r.execute()
        output = out.getvalue()
        self.assertEqual(code, 1)
        self.assertIn("ROLLBACK=PASS", output)
        rollback_calls = r.calls[before:]
        self.assertIn(("start", r.old["Id"]), rollback_calls)
        self.assertEqual([c for c in rollback_calls if c[:2] == ("image", "inspect")], [])
        self.assertTrue(r.containers[r.old["Id"]]["State"]["Running"])


class BuildKitLockTests(CleanupHarness, unittest.TestCase):
    """The host-wide lock guarding the shared BuildKit store.

    Backend and Frontend hold separate deployment locks, so without this one they could build and
    prune the same cache store at once. The build refuses to run unserialised; the prune, which only
    ever runs after a deployment has already succeeded, gives way instead."""

    def held_elsewhere(self, r):
        """Another deployment (in practice the Frontend) holding the shared lock right now."""
        other = open(r.c["buildkit_lock_path"], "a")
        fcntl.flock(other, fcntl.LOCK_EX | fcntl.LOCK_NB)
        self.addCleanup(other.close)
        return other

    def assert_nothing_was_mutated(self, r, output):
        """The build is the last point where refusing is free. Prove it really was free."""
        self.assertEqual([c for c in r.calls if c[:2] == ("buildx", "build")], [])
        self.assertNotIn("DEPLOY_SUCCESS", output)
        self.assertNotIn("FLYWAY", output)
        self.assertFalse(any(c[0] in ("run", "start", "stop", "rm") for c in r.calls), r.calls)

    def refused(self, r):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = r.execute()
        self.assert_safe(r)
        return code, out.getvalue()

    def test_a_busy_lock_refuses_the_build_before_anything_is_mutated(self):
        """The Frontend is building through the same daemon. Waiting out the timeout and then
        building anyway would defeat the serialisation the lock exists to provide."""
        r = self.runner()
        self.held_elsewhere(r)
        code, output = self.refused(r)
        self.assertEqual(code, 1, output)
        self.assertIn("BUILDKIT_LOCK=BUSY stage=build", output)
        self.assertIn("refusing to build without the shared BuildKit lock", output)
        self.assert_nothing_was_mutated(r, output)

    def test_an_unavailable_lock_refuses_the_build_rather_than_bypassing_serialisation(self):
        """An unopenable lock file is not evidence that nothing else is building -- it is evidence
        that this host cannot serialise at all, which is the one case where proceeding is blind."""
        r = self.runner(buildkit_lock_path=str(Path(self.tmp.name) / "no-such-dir" / "l.lock"))
        code, output = self.refused(r)
        self.assertEqual(code, 1, output)
        self.assertIn("BUILDKIT_LOCK=UNAVAILABLE stage=build", output)
        self.assert_nothing_was_mutated(r, output)

    def test_a_lock_taken_before_the_prune_skips_it_without_failing_the_deployment(self):
        """By prune time the deployment has already succeeded and been health checked, so the prune
        gives way: evicting cache a running build is about to reuse is worse than pruning later."""
        r = self.runner()
        build = r.build

        def build_then_let_the_frontend_take_the_lock():
            result = build()
            self.held_elsewhere(r)
            return result

        r.build = build_then_let_the_frontend_take_the_lock
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("DEPLOY_SUCCESS", output)
        self.assertIn("BUILDKIT_LOCK=BUSY stage=cache", output)
        self.assertIn("BE_BUILD_CACHE=SKIPPED reason=buildkit_lock_busy", output)
        self.assertEqual([c for c in r.calls if c[:2] == ("buildx", "prune")], [])

    def test_an_unavailable_lock_skips_the_prune_with_a_warning(self):
        """build_cache on its own, because the build refuses this case before the prune is reached."""
        r = self.runner(buildkit_lock_path=str(Path(self.tmp.name) / "no-such-dir" / "l.lock"))
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            r.build_cache()
        output = out.getvalue()
        self.assertIn("BUILDKIT_LOCK=UNAVAILABLE stage=cache", output)
        self.assertIn("BE_BUILD_CACHE=SKIPPED reason=buildkit_lock_unavailable", output)
        self.assertEqual([c for c in r.calls if c[:2] == ("buildx", "prune")], [])

    def test_the_lock_is_released_after_the_build_so_the_prune_can_take_it(self):
        r = self.runner()
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertEqual([line.split()[0] for line in output.splitlines() if "BUILDKIT_LOCK=" in line],
                         ["BUILDKIT_LOCK=HELD", "BUILDKIT_LOCK=RELEASED",
                          "BUILDKIT_LOCK=HELD", "BUILDKIT_LOCK=RELEASED"])
        probe = open(r.c["buildkit_lock_path"], "a")
        self.addCleanup(probe.close)
        fcntl.flock(probe, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_a_build_failure_releases_the_lock(self):
        r = self.runner(failure="build")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(r.execute(), 1)
        self.assertIn("BUILDKIT_LOCK=RELEASED stage=build", out.getvalue())
        probe = open(r.c["buildkit_lock_path"], "a")
        self.addCleanup(probe.close)
        fcntl.flock(probe, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_backend_and_frontend_contend_for_one_file_across_processes(self):
        """The serialisation is only real if both repositories name the same file and if the lock
        holds across processes, not just across threads. A separate process takes it here, exactly
        as the Frontend's `flock` on the same path would."""
        self.assertEqual(deploy.BUILDKIT_LOCK_PATH, "/var/lock/hsmibot-buildkit.lock")
        frontend = (Path(__file__).resolve().parents[3] / "FE-Web-HSMIBot"
                    / "deploy" / "deploy-hsmibot-frontend")
        if frontend.exists():
            self.assertIn("/var/lock/hsmibot-buildkit.lock", frontend.read_text(),
                          "the Frontend must contend for the same file or neither side is serialised")

        # A separate process, taking the lock the same way the Frontend's `flock` does.
        taker = ("import fcntl, sys\n"
                 "handle = open(sys.argv[1], 'a')\n"
                 "try:\n"
                 "    fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)\n"
                 "except BlockingIOError:\n"
                 "    sys.exit(3)\n")
        r = self.runner()
        path = r.c["buildkit_lock_path"]
        handle, status = deploy.buildkit_lock(path, 0, lambda line: None, "build")
        self.assertEqual(status, "HELD")
        self.assertEqual(subprocess.run([sys.executable, "-c", taker, path]).returncode, 3,
                         "another process took a lock this deployment holds")
        handle.close()
        self.assertEqual(subprocess.run([sys.executable, "-c", taker, path]).returncode, 0,
                         "the lock was not released")


class CachePassReportingTests(CleanupHarness, unittest.TestCase):
    """Each prune pass reports its own status and reclaimed bytes, and fails on its own."""

    def successful(self, r):
        code, output = self.run_deployment(r)
        self.assertEqual(code, 0, output)
        self.assertIn("DEPLOY_SUCCESS", output)
        return output

    def test_one_failing_pass_never_hides_the_other_s_result(self):
        for failing, surviving in (("age", "ceiling"), ("ceiling", "age")):
            with self.subTest(failing=failing):
                r = self.runner(failure="build_cache_" + failing)
                output = self.successful(r)
                self.assertIn("BE_BUILD_CACHE_WARNING pass=" + failing + " status=FAIL exit=nonzero"
                              " reclaimed_bytes=0", output)
                self.assertIn("BE_BUILD_CACHE_PASS pass=" + surviving + " status=PASS exit=0"
                              " reclaimed=1.5GB reclaimed_bytes=1500000000", output)
                self.assertIn("BE_BUILD_CACHE=PARTIAL", output)
                # The surviving pass really ran: both bounds were attempted.
                self.assertEqual(len([c for c in r.calls if c[:2] == ("buildx", "prune")]), 2)

    def test_both_passes_failing_is_reported_as_a_failure_not_a_pass(self):
        r = self.runner(failure="build_cache")
        output = self.successful(r)
        self.assertIn("BE_BUILD_CACHE=FAIL", output)
        self.assertNotIn("BE_BUILD_CACHE=PASS", output)
        # Still advisory: the later reports run and the deployment stays successful.
        self.assertIn("BE_RETAINED reason=current", output)

    def test_sizes_docker_may_print_are_converted_to_bytes_and_bad_ones_are_not_invented(self):
        for text, expected in (("1.5GB", 1500000000), ("0B", 0), ("512MB", 512000000),
                               ("1.5GiB", 1610612736), ("2kB", 2000), ("1TB", 1000**4)):
            with self.subTest(text=text):
                self.assertEqual(deploy.size_bytes(text), expected)
        for text in ("unreported", "", None, "lots", "1.5", "GB", "1.5 ZB"):
            with self.subTest(text=text):
                self.assertIsNone(deploy.size_bytes(text))
