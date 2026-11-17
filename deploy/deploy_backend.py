#!/usr/bin/env python3
"""Single-host deployment. No Robot access; all database inspection is read-only.

The only database writer is the release's Maven Flyway migrate goal. Docker's
local API clones the retained container configuration without putting its Env
values in argv or writing another credentials file.
"""
import copy
import datetime as dt
import fcntl
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tarfile
import tempfile
import time
from urllib.parse import unquote, urlsplit, parse_qs


class DeployError(Exception):
    pass


SECRET_NAME = re.compile(r"password|secret|token|key", re.I)
# Image-provided container settings must come from the new image; only explicit run overrides are cloned.
IMAGE_DEFAULTS = ("Cmd", "Entrypoint", "WorkingDir", "User", "Healthcheck", "StopSignal", "Shell", "Volumes", "OnBuild")
RETRYABLE = ("success", "rolled_back", "failed_before_migration", "old_retained")
STAMP = re.compile(r"[0-9]{8}T[0-9]{6}Z")
ALL_CONTAINERS = ("ps", "-a", "-q", "--no-trunc")
ALL_IMAGES = ("image", "ls", "-a", "-q", "--no-trunc")


def require(condition, message):
    if not condition:
        raise DeployError(message)


BUILDKIT_LOCK_PATH = "/var/lock/hsmibot-buildkit.lock"
# Docker prints sizes in decimal units; accept the binary spellings too in case a client differs.
SIZE_UNITS = {"b": 1, "kb": 1000, "mb": 1000**2, "gb": 1000**3, "tb": 1000**4,
              "kib": 1024, "mib": 1024**2, "gib": 1024**3, "tib": 1024**4}


def size_bytes(text):
    """`1.5GB` back to a byte count, or None when the text is not a size.

    Docker rounds to one decimal before printing, so this recovers the rounded figure rather than
    the exact byte count. Reporting only; nothing branches on the result."""
    match = re.fullmatch(r"\s*([0-9]+(?:\.[0-9]+)?)\s*([kKmMgGtT]i?[bB]|[bB])\s*", text or "")
    return int(float(match.group(1)) * SIZE_UNITS[match.group(2).lower()]) if match else None


def buildkit_lock(path, seconds, log, stage):
    """Take the host-wide lock guarding the shared BuildKit store, or report why not.

    Backend and Frontend hold *separate* deployment locks (`<state_dir>/deploy.lock` here,
    `/var/lock/hsmibot-frontend-deploy.lock` there), so nothing stopped them from building and
    pruning the same BuildKit cache store at the same time. BuildKit keeps that store consistent
    itself and never prunes a record an in-flight build holds, so concurrency cannot corrupt an
    image or a cache entry; what it can do is evict cache the other build was about to reuse, and
    run two Maven builds at once on a three-core host with 4 GB of RAM. This lock serialises those
    two windows across the repositories.

    Returns `(handle, status)`, where status is HELD, BUSY or UNAVAILABLE, and the caller decides.
    Closing the handle releases the lock. This function itself never raises for a lock it cannot
    take; refusing is the caller's decision, taken differently at each of the two call sites.

    The build refuses on either failure. BUSY means the other repository is building right now, and
    building anyway after waiting out the timeout would defeat the serialisation entirely;
    UNAVAILABLE means the lock file could not be opened at all -- an unwritable or missing
    /var/lock -- so this host cannot serialise, which is the one case where proceeding is blind.
    Refusing costs nothing there: the build is the last step before anything is mutated.

    The prune gives way on either failure instead, because by then the deployment has already
    succeeded and passed its health checks, and pruning late is harmless. An unavailable lock
    cannot leave the cache permanently unbounded, because a build on such a host never ran."""
    try:
        handle = open(path, "a")
    except OSError as exc:
        log("BUILDKIT_LOCK=UNAVAILABLE stage=" + stage + " path=" + str(path) + " reason=" + str(exc))
        return None, "UNAVAILABLE"
    deadline = time.monotonic() + max(0, seconds)
    while True:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            log("BUILDKIT_LOCK=HELD stage=" + stage + " path=" + str(path))
            return handle, "HELD"
        except BlockingIOError:
            if time.monotonic() >= deadline:
                handle.close()
                log("BUILDKIT_LOCK=BUSY stage=" + stage + " path=" + str(path)
                    + " waited_seconds=" + str(int(max(0, seconds))))
                return None, "BUSY"
            time.sleep(1)


def human(value):
    """Byte count as `df -h` would print it. Reporting only; nothing branches on this."""
    if type(value) is not int or value < 0:
        return "unknown"
    size = float(value)
    for unit in ("B", "KiB", "MiB", "GiB", "TiB"):
        if size < 1024 or unit == "TiB":
            return ("%d%s" if unit == "B" else "%.1f%s") % (size, unit)
        size /= 1024


def version(value):
    require(bool(re.fullmatch(r"[0-9]+(?:\.[0-9]+)*", value)), "Invalid migration version")
    return tuple(int(n) for n in value.split("."))


def release_migrations(root):
    result = {}
    for path in (root / "src/main/resources/db/migration").iterdir():
        if not path.name.endswith(".sql"):
            require(not path.name.endswith(".conf"), "Migration overrides require manual review")
            continue
        match = re.fullmatch(r"V([0-9.]+)__.+\.sql", path.name)
        require(match is not None, "Callbacks/repeatable SQL require manual deployment review")
        number = match[1]
        require(not any(version(number) == version(old) for old in result), "Duplicate migration version")
        result[number] = {"file": path.name, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    require(bool(result), "No release migrations")
    return result


def migration_plan(history, migrations, policy, previous_schema):
    require(history and all(row["success"] for row in history), "Empty/Failed Flyway history; no baseline/repair")
    applied = {row["version"] for row in history}
    require(applied <= migrations.keys(), "Database has versions absent from target release")
    latest_applied = max(applied, key=version)
    pending = sorted(migrations.keys() - applied, key=version)
    require(all(version(n) > version(latest_applied) for n in pending), "Out-of-order migration requires review")
    compatible = True
    for number in pending:
        entry = policy.get(migrations[number]["file"], {})
        require(entry.get("sha256") == migrations[number]["sha256"]
                and type(entry.get("backward_compatible")) is bool,
                "Pending migration lacks checksum-bound compatibility review: " + migrations[number]["file"])
        if entry["backward_compatible"]:
            require(previous_schema in entry.get("compatible_from", []),
                    "Migration not reviewed against previous image schema " + previous_schema + ": " + migrations[number]["file"])
        compatible = compatible and entry["backward_compatible"]
    return pending, compatible


def broker_pin(path):
    """deploy/mqtt-broker.conf of the release: the one reviewed pin, also read by verify-backend-mqtt.sh."""
    require(path.is_file(), "Missing MQTT broker pin: " + path.name)
    values = dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line and not line.startswith("#"))
    host, ip, port = (values.get(key, "") for key in ("MQTT_BROKER_HOST", "MQTT_BROKER_IP", "MQTT_BROKER_PORT"))
    require(re.fullmatch(r"[a-z0-9.-]+", host) and re.fullmatch(r"(?:[0-9]{1,3}\.){3}[0-9]{1,3}", ip)
            and re.fullmatch(r"[0-9]{1,5}", port), "Invalid MQTT broker pin: " + path.name)
    return {"host": host, "ip": ip, "port": int(port)}


def check_admission(state, allowed_sync):
    # QUEUED executions and ACTIVE definitions do not auto-start. Current workers
    # can advance RUNNING work, scheduled executions and already persisted commands.
    for key in ("active_executions", "pending_commands", "enabled_schedules", "awaiting_analysis"):
        require(state[key] == 0, "NO-GO runtime admission: " + key)
    unexpected = set(state["sync_requests"]) - set(allowed_sync)
    require(not unexpected, "NO-GO unapproved config-sync retry: " + ",".join(sorted(unexpected)))


def validate_media_root(value):
    root = Path(value)
    require(root.is_absolute() and ":" not in str(root), "Invalid media storage path")
    require(root.is_dir() and root.resolve() == root, "Media storage directory missing or contains symlinks")
    return root


def validate_no_other_media_mount(root, container, current_id):
    """Reject another running container mounting the root or an overlapping host path."""
    if container.get("Id") == current_id:
        return
    for mount in container.get("Mounts") or []:
        source = mount.get("Source")
        if not source or not Path(source).is_absolute():
            continue
        source_path = Path(source).resolve()
        require(not (root.is_relative_to(source_path) or source_path.is_relative_to(root)),
                "Another running container mounts the Media root or an overlapping path")


def environment_map(items):
    """Return Docker's effective environment only when it has one unambiguous value per key."""
    result = {}
    for item in items or []:
        if not isinstance(item, str):
            return None
        key, separator, value = item.partition("=")
        if not separator or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key) or key in result:
            return None
        result[key] = value
    return result


def desired_environment(app_env, media_root=None):
    env = {**app_env, "FLYWAY_ENABLED": "false", "SPRING_FLYWAY_ENABLED": "false"}
    if media_root is not None:
        env.update(MEDIA_STORAGE_PROVIDER="LOCAL_VPS", MEDIA_STORAGE_ROOT="/app/var/media",
                   MEDIA_STORAGE_REQUIRE_MOUNT="true")
    return env


def runtime_config_matches(container, image_config, image, image_id, sha, app_env, broker,
                           schema_version, media_root):
    """Fail-closed proof that an immutable running container already has the desired runtime config.

    Values, including secrets, are compared only in memory. No digest or value is persisted or logged.
    """
    config = container.get("Config") or {}
    host = container.get("HostConfig") or {}
    labels = config.get("Labels") or {}
    if config.get("Image") != image or container.get("Image") != image_id:
        return False
    if labels.get("org.opencontainers.image.revision") != sha \
            or labels.get("com.hsmibot.backend") != "true" \
            or labels.get("com.hsmibot.readiness") != "v1" \
            or labels.get("com.hsmibot.schema") != schema_version:
        return False
    if (host.get("RestartPolicy") or {}).get("Name") != "unless-stopped":
        return False

    actual_env = environment_map(config.get("Env"))
    image_env = environment_map(image_config.get("Env"))
    if actual_env is None or image_env is None:
        return False
    desired_env = {**image_env, **desired_environment(app_env, media_root)}
    if actual_env != desired_env:
        return False

    desired_bind = str(media_root) + ":/app/var/media"
    media_binds = []
    for bind in host.get("Binds") or []:
        if not isinstance(bind, str):
            return False
        parts = bind.split(":")
        if len(parts) >= 2 and parts[1] == "/app/var/media":
            media_binds.append(bind)
    if media_binds != [desired_bind] or any(
            mount.get("Target") == "/app/var/media" for mount in host.get("Mounts") or []
            if isinstance(mount, dict)):
        return False

    broker_prefixes = (broker["host"].lower() + ":", broker["host"].lower() + "=")
    broker_hosts = [entry for entry in host.get("ExtraHosts") or []
                    if isinstance(entry, str) and entry.lower().startswith(broker_prefixes)]
    return broker_hosts == [broker["host"] + ":" + broker["ip"]]


def clone_spec(old, old_image, image, sha, app_env, broker, schema_version=None, media_root=None):
    require(not old["HostConfig"].get("AutoRemove"), "AutoRemove container cannot be retained")
    require(not str(old["HostConfig"].get("NetworkMode", "")).startswith("container:"),
            "Shared container network needs explicit deployment design")
    config = copy.deepcopy(old["Config"])
    for key in IMAGE_DEFAULTS:
        if key in config and config[key] == old_image.get(key):
            del config[key]
    if config.get("Hostname") == old["Id"][:12]:
        del config["Hostname"]  # Docker's default; the new container gets its own.
    # As with `docker run --env-file`, the private env file is the whole runtime environment: the new image
    # supplies its own defaults, and a key removed from the file must not survive through the old container.
    env = desired_environment(app_env, media_root)
    image_labels = old_image.get("Labels") or {}
    labels = {k: v for k, v in (config.get("Labels") or {}).items() if image_labels.get(k) != v}
    config.update(Image=image, Env=[k + "=" + v for k, v in env.items()])
    config["Labels"] = {**labels, "com.hsmibot.backend": "true",
                        "org.opencontainers.image.revision": sha, "com.hsmibot.readiness": "v1"}
    if schema_version:
        config["Labels"]["com.hsmibot.schema"] = schema_version
    host = copy.deepcopy(old["HostConfig"])
    if media_root is not None:
        target = "/app/var/media"
        desired = str(media_root) + ":" + target
        binds = list(host.get("Binds") or [])
        for bind in binds:
            parts = bind.split(":")
            require(len(parts) < 2 or parts[1] != target or bind == desired,
                    "Conflicting media bind mount")
        require(not any(m.get("Target") == target for m in host.get("Mounts") or []),
                "Existing structured media mount requires review")
        if desired not in binds:
            binds.append(desired)
        host["Binds"] = binds
    host["RestartPolicy"] = {"Name": "no", "MaximumRetryCount": 0}
    # The broker pin is set from the release on every deployment; a missing or stale pin of the previous
    # container is replaced, other ExtraHosts are kept.
    stale = (broker["host"] + ":", broker["host"] + "=")
    host["ExtraHosts"] = [entry for entry in host.get("ExtraHosts") or [] if not entry.lower().startswith(stale)] \
        + [broker["host"] + ":" + broker["ip"]]
    # Docker assigns fresh network addresses. Do not copy runtime IP/endpoint IDs.
    networks = {name: {k: v for k, v in settings.items() if k in ("Aliases", "Links", "IPAMConfig") and v}
                for name, settings in old.get("NetworkSettings", {}).get("Networks", {}).items()}
    return {**config, "HostConfig": host, "NetworkingConfig": {"EndpointsConfig": networks}}


class LocalDockerConnection(http.client.HTTPConnection):
    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect("/var/run/docker.sock")


class Deployment:
    def __init__(self, config, sha):
        self.c = config
        require(bool(re.fullmatch(r"[0-9a-f]{40}", sha)), "DEPLOY_GIT_SHA must be a full commit SHA")
        self.sha = sha
        self.name = config.get("container", "hsmibot-be")
        self.image = config.get("image", "hsmibot-be") + ":" + sha
        self.state_dir = Path(config["state_dir"])
        self.stage = "preflight"
        self.cutover = False
        self.old_stopped = False
        self.new_id = None
        self.old = None
        self.rollback_safe = False
        self.previous_restorable = True
        self.secrets = []
        self.already_current = False
        self.env = {}
        self.docker_root = self.state_dir
        self.stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")

    def redact(self, value):
        text = str(value)
        for secret in sorted(self.secrets, key=len, reverse=True):
            if secret:
                text = text.replace(secret, "[REDACTED]")
        text = re.sub(r"(?i)(Bearer\s+)[^\s\"']+", r"\1[REDACTED]", text)
        text = re.sub(r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "[REDACTED_JWT]", text)
        text = re.sub(r"(?i)((?:password|secret|token)\s*[=:]\s*)[^\s,;]+", r"\1[REDACTED]", text)
        return text

    def log(self, value):
        print(self.redact(value), flush=True)

    def run(self, args, *, env=None, input=None, input_file=None, timeout=120, output_file=None, include_stderr=False):
        try:
            p = subprocess.run(args, env=env, input=input, stdin=input_file, stdout=output_file or subprocess.PIPE,
                               stderr=subprocess.PIPE, timeout=timeout)
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise DeployError("Command unavailable/timed out: " + args[0]) from exc
        stdout = b"" if output_file else p.stdout
        text = (stdout + p.stderr).decode(errors="replace")
        if p.returncode:
            self.log(text)
            raise DeployError("Command failed: " + args[0] + " exit=" + str(p.returncode))
        return (text if include_stderr else stdout.decode(errors="replace")) if not output_file else ""

    def docker(self, *args, **kwargs):
        return self.run(["docker", "--host", "unix:///var/run/docker.sock", *args], **kwargs)

    def inspect(self, container):
        return json.loads(self.docker("inspect", container))[0]

    def save(self, outcome):
        data = {"sha": self.sha, "stage": self.stage, "outcome": outcome,
                "previous_id": self.old["Id"] if self.old else None, "candidate_id": self.new_id,
                "rollback_safe": self.rollback_safe}
        path = self.state_dir / "active.json"
        temporary = path.with_suffix(".tmp")
        temporary.write_text(json.dumps(data, indent=2) + "\n")
        temporary.chmod(0o600)
        temporary.replace(path)

    def tool(self, image, arguments, variables, *, input=None, input_file=None, output_file=None, mounts=()):
        env = {**os.environ, **variables}
        args = ["run", "--rm", "--read-only", "--network", "host", "--tmpfs", "/tmp:rw,exec,nosuid,nodev,size=128m"]
        if input is not None or input_file is not None:
            args.append("-i")
        for key in variables:
            args += ["--env", key]  # Values only in inherited process environment.
        for source, destination, readonly in mounts:
            args += ["--volume", str(source) + ":" + destination + (":ro" if readonly else "")]
        return self.docker(*args, image, *arguments, env=env, input=input, input_file=input_file, output_file=output_file,
                           timeout=self.c.get("command_timeout", 900))

    def pg(self, program, args=(), *, sql=None, output_file=None):
        variables = {"PGPASSWORD": self.password, "PGSSLMODE": self.sslmode, "PGCONNECT_TIMEOUT": "10"}
        if program == "psql":
            variables["PGOPTIONS"] = "-c default_transaction_read_only=on -c statement_timeout=15000 -c lock_timeout=2000"
            args = ("-X", "-w", "-qAt", "-v", "ON_ERROR_STOP=1", *args)
        connection = ("-h", self.db_host, "-p", "5432", "-U", self.db_user, "-d", self.db_name)
        return self.tool(self.c.get("postgres_image", "postgres:17-alpine"),
                         [program, *connection, *args], variables,
                         input=sql.encode() if sql else None, output_file=output_file)

    def db_state(self):
        schema = self.schema
        sql = f"""BEGIN READ ONLY;
SELECT json_build_object('database',current_database(),'schema',current_schema(),
 'history',(SELECT json_agg(h ORDER BY installed_rank) FROM
 (SELECT installed_rank,version,checksum,success FROM {schema}.flyway_schema_history) h),
 'active_executions',(SELECT count(*) FROM {schema}.mission WHERE status IN ('RUNNING','PAUSED','CANCEL_REQUESTED','RECONCILING')),
 'pending_commands',(SELECT count(*) FROM {schema}.gateway_command WHERE status IN ('QUEUED','DELIVERED','RECEIVED')),
 'enabled_schedules',(SELECT count(*) FROM {schema}.schedule WHERE enabled=true AND status='ACTIVE'),
 'awaiting_analysis',(SELECT count(*) FROM {schema}.mission_step s JOIN {schema}.mission_task t USING(mission_task_id) JOIN {schema}.mission m USING(mission_id) WHERE m.status='RUNNING' AND s.status='RUNNING' AND s.action='ANALYZE_VISION' AND s.output_data IS NOT NULL),
 'sync_requests',COALESCE((SELECT json_agg(request_id ORDER BY id) FROM {schema}.robot_configuration_sync WHERE robot_id={self.robot_id} AND status IN ('PENDING_SYNC','DEFERRED','SYNCING')),'[]'::json));
COMMIT;"""
        state = json.loads(self.pg("psql", sql=sql))
        require(state["database"] == self.db_name and state["schema"] == self.schema, "Wrong PostgreSQL database/schema")
        require(state["history"] and all(r["success"] for r in state["history"]), "Failed/empty Flyway history")
        return state

    def admission(self):
        state = self.db_state()
        check_admission(state, self.c.get("allowed_config_sync_requests", []))
        return state

    def flyway(self, goal, *, pending=False):
        variables = {"FLYWAY_URL": self.c["db"]["url"], "FLYWAY_USER": self.db_user,
                     "FLYWAY_PASSWORD": self.password}
        arguments = ["mvn", "-B", "-ntp", "-Dstyle.color=never", "-f", "/workspace/pom.xml",
                     "-Dflyway.schemas=" + self.schema, "-Dflyway.defaultSchema=" + self.schema,
                     "-Dflyway.target=" + self.expected_version, "-Dflyway.cleanDisabled=true",
                     "-Dflyway.baselineOnMigrate=false", "-Dflyway.outOfOrder=false", "-Dflyway.group=false",
                     "-Dflyway.mixed=false", "-Dflyway.executeInTransaction=true",
                     # Retry acquiring a connection inside Flyway, never replay the migrate command.
                     # Transient pooler/DNS/network failure must not weaken SQL or history guards.
                     "-Dflyway.connectRetries=3", "-Dflyway.connectRetriesInterval=5",
                     "-Dflyway.lockRetryCount=0"]
        if goal != "migrate":
            arguments += ["-Dflyway.initSql=SET default_transaction_read_only=on"]
        else:
            arguments += ["-Dflyway.initSql=SET lock_timeout='5s'; SET statement_timeout='120s'"]
        if pending:
            arguments += ["-Dflyway.ignoreMigrationPatterns=*:pending"]
        arguments += ["org.flywaydb:flyway-maven-plugin:12.4.0:" + goal]
        output = self.tool(self.c.get("maven_image", "maven:3.9.11-eclipse-temurin-21"), arguments, variables,
                           mounts=((self.release, "/workspace", True), (self.state_dir / "maven-cache", "/root/.m2", False)))
        self.log(output)

    def preflight(self):
        require(self.c.get("enabled") is True, "VPS deployment rollout gate is closed")
        require(self.c.get("environment") == "production" and socket.gethostname() == self.c["expected_hostname"],
                "Wrong deployment host/environment")
        self.media_root = validate_media_root(self.c.get("media_storage_host_root", "/var/lib/hsmibot/media"))
        for tool in ("docker", "git", "curl"):
            require(shutil.which(tool), "Missing tool: " + tool)
        for key in ("repo_dir", "state_dir", "backup_dir", "env_file"):
            require(Path(self.c[key]).is_absolute(), "Use absolute deployment paths")
        repo = Path(self.c["repo_dir"]).resolve()
        for key in ("state_dir", "backup_dir"):
            require(not Path(self.c[key]).resolve().is_relative_to(repo), key + " must be outside Git checkout")
        env_path = Path(self.c["env_file"])
        require(env_path.is_file() and env_path.stat().st_mode & 0o077 == 0, "Application env file must be private (0600)")
        if env_path.resolve().is_relative_to(repo):
            self.run(["git", "-C", str(repo), "check-ignore", str(env_path)])
        for line in env_path.read_text().splitlines():
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            key, sep, value = line.partition("=")
            require(sep and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key), "Invalid Docker env-file syntax")
            require(key not in self.env, "Duplicate Docker env-file key: " + key)
            self.env[key] = value
            if SECRET_NAME.search(key):
                self.secrets.append(value)
        self.env_hash = hashlib.sha256(env_path.read_bytes()).hexdigest()
        require("SPRING_APPLICATION_JSON" not in self.env, "JSON runtime overrides require explicit deployment review")
        require(self.env.get("MQTT_ENABLED", "false").lower() == "true", "MQTT must be configured for production health checks")
        require(self.env.get("SPRING_JPA_HIBERNATE_DDL_AUTO", "validate") == "validate", "Hibernate must remain validate")
        self.robot_id = int(self.env["MQTT_ROBOT_DATABASE_ID"])
        require(self.robot_id > 0, "Invalid MQTT Robot mapping")
        db = self.c["db"]
        u = urlsplit(db["url"].removeprefix("jdbc:"))
        query = parse_qs(u.query)
        # Port 5432 only: a direct server or Supabase's session pooler (one server session per client, so pg_dump
        # snapshots and Flyway's advisory lock hold). The transaction pooler (6543) and PgBouncer are refused.
        require(u.scheme == "postgresql" and u.hostname and u.port == 5432 and not u.username and not u.password,
                "Use explicit JDBC PostgreSQL port 5432 (direct or session pooler) without credentials in URL")
        session_pooler = u.hostname.lower().endswith(".pooler.supabase.com")
        require(session_pooler or not any(s in u.hostname.lower() for s in ("pooler", "pgbouncer")),
                "PgBouncer/transaction pooler is forbidden for deployment")
        require(set(query) <= {"sslmode", "connectTimeout", "ApplicationName"}, "Unsupported/secret JDBC URL parameters")
        self.db_host, self.db_name, self.db_user = u.hostname, unquote(u.path.lstrip("/")), db["user"]
        require(self.db_name == db["expected_database"] and bool(self.db_name), "Wrong configured database")
        runtime_url = next((self.env[k] for k in ("DB_RUNTIME_URL", "SUPABASE_RUNTIME_DB_URL", "DB_URL", "SUPABASE_DB_URL") if self.env.get(k)), "")
        runtime = urlsplit(runtime_url.removeprefix("jdbc:"))
        require(unquote(runtime.path.lstrip("/")) == self.db_name, "Direct database differs from runtime database")
        project = urlsplit(self.env.get("SUPABASE_URL", "")).hostname or ""
        if self.db_host.endswith(".supabase.co"):
            require(project and self.db_host == "db." + project, "Direct database differs from configured Supabase project")
        elif session_pooler:
            # Supavisor names the project in the role: postgres.<project-ref>.
            ref = project.removesuffix(".supabase.co")
            require(project.endswith(".supabase.co") and self.db_user.endswith("." + ref)
                    and runtime.hostname == self.db_host, "Session pooler differs from configured Supabase project/runtime")
        else:
            require(runtime.hostname == self.db_host, "Unverified runtime/direct host mapping requires manual review")
        self.schema = db.get("schema", "public")
        require(self.schema == "public", "This runtime requires public schema; other schemas need review")
        self.sslmode = query.get("sslmode", [""])[0]
        require(self.sslmode in ("require", "verify-full"), "Database TLS is required")
        self.password = self.env[db["password_env"]]
        require(bool(self.password), "Database password missing")
        self.secrets.append(self.password)
        require(self.c.get("backup_keep", 7) >= 2, "Keep at least two automatic backups")
        self.docker("info", "--format", "{{.ServerVersion}}")
        docker_root = self.docker("info", "--format", "{{.DockerRootDir}}").strip()
        self.docker_root = docker_root
        require(shutil.disk_usage(docker_root).free >= self.c.get("minimum_free_bytes", 2 * 1024**3), "Insufficient Docker disk space")
        require(shutil.disk_usage(self.state_dir).free >= self.c.get("minimum_free_bytes", 2 * 1024**3), "Insufficient Docker/build disk space")
        previous = self.state_dir / "active.json"
        previous_state = {}
        if previous.exists():
            previous_state = json.loads(previous.read_text())
            require(previous_state["outcome"] in RETRYABLE,
                    "Incomplete/migration-failed deployment requires operator review: active.json")
        self.old = self.inspect(self.name)
        for item in self.old["Config"].get("Env", []):
            key, _, value = item.partition("=")
            if SECRET_NAME.search(key):
                self.secrets.append(value)
        self.old_image = json.loads(self.docker("image", "inspect", self.old["Image"]))[0]["Config"]
        require(self.old["State"]["Running"] and not self.old["State"].get("Restarting"),
                "Existing Backend is stopped/recovering; automatic deployment must not start it")
        require(self.old["HostConfig"]["RestartPolicy"]["Name"] in ("no", "always", "unless-stopped"), "Unsupported previous restart policy")
        endpoint = urlsplit(self.c["http_url"])
        require(endpoint.scheme == "http" and endpoint.hostname == "127.0.0.1" and not endpoint.username
                and endpoint.path == "/actuator/health/readiness" and not endpoint.query, "Use the local status-only readiness URL")
        bindings = self.old["HostConfig"].get("PortBindings") or {}
        require(self.old["HostConfig"].get("NetworkMode") == "host" or any(
            str(endpoint.port or 80) == item["HostPort"] for ports in bindings.values() for item in ports or []), "Readiness port is not bound by current Backend")
        labels = self.old["Config"].get("Labels") or {}
        self.previous_schema = labels.get("com.hsmibot.schema")
        if not self.previous_schema:
            require(self.old["Config"]["Image"] == self.c.get("bootstrap_old_image"), "Previous image schema is unknown")
            self.previous_schema = self.c["bootstrap_old_schema"]
        version(self.previous_schema)
        for raw in self.docker("ps", "-q").split():
            other = self.inspect(raw)
            is_backend = (other["Config"].get("Labels") or {}).get("com.hsmibot.backend") == "true" or other["Config"]["Image"].startswith(self.c.get("image", "hsmibot-be") + ":")
            require(not is_backend or other["Id"] == self.old["Id"], "Another Backend consumer is running")
            validate_no_other_media_mount(self.media_root, other, self.old["Id"])
        self.release = self.state_dir / "releases" / self.sha
        require(self.run(["git", "-C", str(repo), "rev-parse", self.sha + "^{commit}"]).strip() == self.sha, "Target commit absent")
        if self.release.exists():
            shutil.rmtree(self.release)  # Left by an earlier run of this commit; the archive is reproducible.
        self.release.mkdir(parents=True)
        self.extract_release(repo)
        self.broker = broker_pin(self.release / "deploy/mqtt-broker.conf")
        mqtt = urlsplit(self.env.get("MQTT_URI", ""))
        require(mqtt.scheme == "ssl" and mqtt.hostname == self.broker["host"] and (mqtt.port or 8883) == self.broker["port"],
                "MQTT_URI must be TLS ssl:// to the pinned broker host/port of deploy/mqtt-broker.conf")
        # Validate cloning before doing work, retaining all mounts/ports/TLS/DNS/resources.
        clone_spec(self.old, self.old_image, self.image, self.sha, self.env, self.broker, media_root=self.media_root)
        self.migrations = release_migrations(self.release)
        self.expected_version = max(self.migrations, key=version)
        state = self.admission()
        policy = json.loads((self.release / "deploy/migration-policy.json").read_text())
        self.pending, self.rollback_safe = migration_plan(state["history"], self.migrations, policy, self.previous_schema)
        self.history_before = state["history"]
        require(self.rollback_safe or self.c.get("approved_incompatible_sha") == self.sha,
                "Incompatible migration: explicit release-scoped maintenance approval required")
        self.flyway("info")
        self.flyway("validate", pending=True)
        # A Backend recreated outside this deployer is accepted only through the verified bootstrap image/schema
        # above. Without the broker pin it can never pass the MQTT check, so it is not a rollback target: its HTTP
        # readiness and stability are still proven now, and the candidate always gets the pin and full MQTT health.
        pin = self.broker["host"] + ":" + self.broker["ip"]
        self.previous_restorable = bool(labels.get("com.hsmibot.schema")) or pin in (self.old["HostConfig"].get("ExtraHosts") or [])
        if not self.previous_restorable:
            self.log("PREVIOUS_MQTT=UNVERIFIED reason=dns_pin_missing image=" + self.old["Config"]["Image"]
                     + "; automatic rollback to it disabled")
        # A long-running Backend's startup lines may be rotated/tailed away; HTTP + MQTT prove it now.
        self.health(self.old["Id"], self.old["Config"]["Image"], fresh=False, verify_mqtt=self.previous_restorable,
                    legacy=labels.get("com.hsmibot.readiness") != "v1")
        journal_current = previous_state.get("outcome") == "success" and previous_state.get("sha") == self.sha \
            and previous_state.get("candidate_id") == self.old["Id"]
        desired_image_id = None
        if journal_current and self.old["Config"].get("Image") == self.image:
            try:
                desired_image_id = json.loads(self.docker("image", "inspect", self.image))[0].get("Id")
            except (DeployError, KeyError, TypeError, json.JSONDecodeError):
                pass
        self.already_current = journal_current and desired_image_id is not None and runtime_config_matches(
            self.old, self.old_image, self.image, desired_image_id, self.sha, self.env, self.broker,
            self.expected_version, self.media_root)
        self.log("DEPLOY_PREFLIGHT=PASS sha=" + self.sha + " target=" + self.expected_version)

    def extract_release(self, repo):
        p = subprocess.Popen(["git", "-C", str(repo), "archive", "--format=tar", self.sha], stdout=subprocess.PIPE)
        try:
            with tarfile.open(fileobj=p.stdout, mode="r|") as bundle:
                bundle.extractall(self.release, filter="data")
        finally:
            p.stdout.close()
        require(p.wait() == 0, "Release archive failed")

    def backup(self):
        root = Path(self.c["backup_dir"])
        root.mkdir(parents=True, exist_ok=True, mode=0o700)
        path = root / ("auto-" + self.stamp + "-" + self.sha + ".dump")
        with path.open("xb") as output:
            path.chmod(0o600)
            # Application data only: the schema plus the archives its migrations created (V45: <schema>_legacy_v45).
            # Supabase-managed schemas are neither restorable nor readable by this role.
            self.pg("pg_dump", ("-Fc", "--schema=" + self.schema, "--schema=" + self.schema + "_legacy_*",
                                "--no-owner", "--no-acl", "--lock-wait-timeout=10s"), output_file=output)
        require(path.stat().st_size > 0, "Empty backup; migration forbidden")
        with path.open("rb") as archive:
            self.tool(self.c.get("postgres_image", "postgres:17-alpine"), ["pg_restore", "--list"], {}, input_file=archive)
        self.backup_path = path
        self.log("DB_BACKUP=PASS file=" + str(path) + " bytes=" + str(path.stat().st_size))

    def stop(self, container):
        self.docker("update", "--restart=no", container)
        self.docker("stop", "--time", "30", container)
        require(not self.inspect(container)["State"]["Running"], "Container did not stop; no second consumer allowed")

    def migrate(self):
        self.stage = "admission"
        if self.rollback_safe:
            # Work started during the build: nothing has changed yet, so the same release may simply be retried.
            self.admission()
        self.stage = "migration"
        self.save("in_progress")
        if not self.rollback_safe:
            self.stop(self.old["Id"])
            self.old_stopped = True
            self.admission()
        self.flyway("migrate")
        state = self.db_state()
        history = state["history"]
        require(history[:len(self.history_before)] == self.history_before, "Applied migration history changed")
        require({r["version"] for r in history} == self.migrations.keys(), "Post-migration version set is wrong")
        require(max((r["version"] for r in history), key=version) == self.expected_version, "Post-migration target missing")
        self.flyway("validate")
        self.history_after = history
        self.log("FLYWAY_MIGRATION=PASS version=" + self.expected_version)

    def create(self, spec):
        connection = LocalDockerConnection("localhost", timeout=30)
        try:
            connection.request("POST", "/containers/create?name=" + self.name,
                               body=json.dumps(spec).encode(), headers={"Content-Type": "application/json"})
            response = connection.getresponse()
            body = response.read()
            require(response.status == 201, "Docker create failed; original container retained")
            return json.loads(body)["Id"]
        finally:
            connection.close()

    def health(self, container, image, *, legacy=False, fresh=True, verify_mqtt=True):
        initial = self.inspect(container)
        require(initial["Config"]["Image"] == image, "Health checked wrong image")
        started = initial["State"]["StartedAt"]
        count = initial["RestartCount"]
        url = self.c["http_url"]
        if legacy:
            require(image == self.c.get("bootstrap_old_image"), "Old release has no readiness contract")
            url = self.c["bootstrap_http_url"]
        deadline = time.monotonic() + self.c.get("startup_timeout", 120)
        while True:
            current = self.inspect(container)
            require(current["State"]["Running"] and current["State"]["StartedAt"] == started
                    and current["RestartCount"] == count, "Backend exited/restarted during validation")
            p = subprocess.run(["curl", "--fail", "--silent", "--max-time", "15", url], capture_output=True)
            if p.returncode == 0:
                if legacy or json.loads(p.stdout).get("status") == "UP":
                    break
            require(time.monotonic() < deadline, "HTTP readiness timeout")
            time.sleep(2)
        if fresh:
            logs = self.docker("logs", "--since", started, "--tail", "1000", container, include_stderr=True)
            require(all(s in logs for s in ("Started HsmibotApplication", "Initialized JPA EntityManagerFactory", "HikariPool-1 - Start completed.")),
                    "Spring/Hibernate/PostgreSQL startup evidence missing")
            require("Application run failed" not in logs and "Schema validation: missing" not in logs, "Startup/schema failure")
        self.log("BACKEND_HTTP=PASS image=" + image)
        mqtt_env = {**os.environ, "CONTAINER_NAME": container, "EXPECTED_IMAGE": image,
                    "MQTT_BROKER_HOST": self.broker["host"], "MQTT_BROKER_IP": self.broker["ip"],
                    "MQTT_BROKER_PORT": str(self.broker["port"])}
        if verify_mqtt:
            self.log(self.run(["bash", str(self.release / "deploy/verify-backend-mqtt.sh")], env=mqtt_env))
        until = time.monotonic() + self.c.get("stability_seconds", 30)
        while time.monotonic() < until:
            time.sleep(2)
            current = self.inspect(container)
            require(current["State"]["Running"] and current["State"]["StartedAt"] == started
                    and current["RestartCount"] == count, "Backend unstable")
            body = self.run(["curl", "--fail", "--silent", "--max-time", "15", url])
            require(legacy or json.loads(body).get("status") == "UP", "Database/readiness became unhealthy")
            if verify_mqtt:
                self.run(["bash", str(self.release / "deploy/verify-backend-mqtt.sh")],
                         env={**mqtt_env, "MQTT_VERIFY_TIMEOUT_SECONDS": "0"})
        self.log(("BACKEND_MQTT=PASS" if verify_mqtt else "BACKEND_MQTT=UNVERIFIED") + " stable_restarts=" + str(count))

    def cut_over(self):
        self.stage = "cutover"
        require(hashlib.sha256(Path(self.c["env_file"]).read_bytes()).hexdigest() == self.env_hash, "Env changed during deployment")
        self.admission()
        self.cutover = True
        self.save("in_progress")
        if not self.old_stopped:
            self.stop(self.old["Id"])
            self.old_stopped = True
        # Close the race with API/scheduler/outbox writes immediately before stop.
        self.admission()
        self.docker("rename", self.old["Id"], self.name + ".previous-" + self.stamp)
        self.new_id = self.create(clone_spec(self.old, self.old_image, self.image, self.sha, self.env, self.broker,
                                             self.expected_version, getattr(self, "media_root", None)))
        self.save("in_progress")
        self.docker("start", self.new_id)
        self.stage = "health"
        self.save("in_progress")
        self.health(self.new_id, self.image)
        self.docker("update", "--restart=unless-stopped", self.new_id)

    def rollback(self):
        # Stop the candidate even when rollback itself is not eligible.
        if self.new_id:
            self.stop(self.new_id)
            logs = self.docker("logs", "--tail", "1000", self.new_id, include_stderr=True)
            path = self.state_dir / ("failure-" + self.stamp + "-" + self.sha + ".log")
            path.write_text(self.redact(logs))
            path.chmod(0o600)
        require(self.rollback_safe, "NO-GO rollback: schema not approved for previous image")
        # Starting it would only bring back a Backend that cannot pass MQTT health; it stays stopped for review.
        require(self.previous_restorable, "NO-GO rollback: previous Backend lacks the MQTT DNS pin")
        current = self.db_state()
        require(current["history"] == self.history_after, "NO-GO rollback: schema changed after migration verification")
        if self.new_id:
            # Work the candidate accepted must not silently move to the previous image. Without a started
            # candidate, any in-flight work belongs to the previous Backend, which simply resumes it.
            check_admission(current, self.c.get("allowed_config_sync_requests", []))
            self.docker("rename", self.new_id, self.name + ".failed-" + self.stamp)
        old_now = self.inspect(self.old["Id"])
        require(not old_now["State"]["Running"], "Rollback container unexpectedly running")
        if old_now["Name"] != "/" + self.name:
            self.docker("rename", self.old["Id"], self.name)
        self.docker("start", self.old["Id"])
        try:
            labels = self.old["Config"].get("Labels") or {}
            self.health(self.old["Id"], self.old["Config"]["Image"], legacy=labels.get("com.hsmibot.readiness") != "v1")
        except Exception:
            self.stop(self.old["Id"])
            raise
        policy = self.old["HostConfig"]["RestartPolicy"]
        require(policy["Name"] in ("unless-stopped", "always", "no"), "Unsupported previous restart policy")
        self.docker("update", "--restart=" + policy["Name"], self.old["Id"])
        self.log("ROLLBACK=PASS previous_image=" + self.old["Config"]["Image"])

    def retain_backups(self):
        pattern = re.compile(r"auto-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{40}\.dump")
        paths = sorted((p for p in Path(self.c["backup_dir"]).iterdir()
                        if pattern.fullmatch(p.name) and p.is_file() and not p.is_symlink()), reverse=True)
        for path in paths[self.c.get("backup_keep", 7):]:
            if path != self.backup_path:
                path.unlink()

    def not_retired(self, other):
        """None when `other` is an earlier generation this deployer created, retired and stopped; else why not."""
        labels = other["Config"].get("Labels") or {}
        revision = labels.get("org.opencontainers.image.revision", "")
        prefix = "/" + self.name + ".previous-"
        stamp = other["Name"].removeprefix(prefix)
        if not other["Name"].startswith(prefix) or not STAMP.fullmatch(stamp) or stamp >= self.stamp:
            return "not_a_retired_generation"
        # Set only by clone_spec at cutover: neither the image nor a plain `docker run` carries them.
        if labels.get("com.hsmibot.backend") != "true" or labels.get("com.hsmibot.readiness") != "v1" \
                or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)*", labels.get("com.hsmibot.schema", "")):
            return "missing_deployment_labels"
        if not re.fullmatch(r"[0-9a-f]{40}", revision) \
                or other["Config"].get("Image") != self.c.get("image", "hsmibot-be") + ":" + revision:
            return "image_not_a_deployed_revision"
        state = other["State"]
        if state.get("Status") != "exited" or state.get("Running") or state.get("Restarting") or state.get("Paused") \
                or other["HostConfig"]["RestartPolicy"]["Name"] != "no":
            return "not_stopped_by_deployment"
        return None

    def remove(self, command, identifier, listing):
        """False when the object is already gone. Docker's own refusals stand: nothing here forces."""
        try:
            self.docker(*command, identifier)
            return True
        except DeployError:
            if identifier in self.docker(*listing).split():
                raise
            return False

    def cleanup(self):
        """After DEPLOY_SUCCESS: remove earlier retired generations and their now unused images.

        The current Backend and the immediate previous one (rollback point) are kept by container and image ID.
        Without --force Docker also refuses to remove a running container or an image any container uses."""
        if self.c.get("cleanup_enabled", True) is not True:
            self.log("BE_CLEANUP=SKIPPED reason=disabled")
            return
        current, previous = self.inspect(self.new_id), self.inspect(self.old["Id"])
        require(current["State"]["Running"] and current["Name"] == "/" + self.name
                and current["Config"]["Image"] == self.image, "current Backend identity not verified")
        require(not previous["State"]["Running"], "rollback Backend is running")
        keep_images = {current["Image"], previous["Image"]}
        before = shutil.disk_usage(self.docker_root).free
        self.log("BE_CLEANUP_STORAGE before_free_bytes=" + str(before))
        others = []
        for identifier in self.docker(*ALL_CONTAINERS).split():
            if identifier in (current["Id"], previous["Id"]):
                continue
            try:
                others.append(self.inspect(identifier))
            except DeployError:
                if identifier in self.docker(*ALL_CONTAINERS).split():
                    raise
        removed, gone, retired = 0, set(), {}
        for other in others:
            reason = self.not_retired(other)
            if reason:
                if other["Name"].startswith("/" + self.name):
                    self.log("BE_CLEANUP retained=" + other["Name"][1:] + " reason=" + reason)
                continue
            if self.remove(("rm",), other["Id"], ALL_CONTAINERS):
                removed += 1
                self.log("BE_CLEANUP removed_container=" + other["Name"][1:] + " image=" + other["Config"]["Image"])
            gone.add(other["Id"])
            retired[other["Image"]] = other["Config"]["Image"]
        in_use = keep_images | {o["Image"] for o in others if o["Id"] not in gone}
        removed_images = 0
        for image_id, tag in retired.items():
            if image_id in in_use:
                self.log("BE_CLEANUP retained_image=" + tag + " reason=in_use_or_rollback")
                continue
            try:
                image = json.loads(self.docker("image", "inspect", image_id))[0]
            except DeployError:
                if image_id in self.docker(*ALL_IMAGES).split():
                    raise
                continue
            revision = ((image.get("Config") or {}).get("Labels") or {}).get("org.opencontainers.image.revision")
            if not set(image.get("RepoTags") or []) <= {tag} or revision != tag.rpartition(":")[2]:
                self.log("BE_CLEANUP retained_image=" + tag + " reason=unexpected_tags_or_revision")
                continue
            if self.remove(("image", "rm"), image_id, ALL_IMAGES):
                removed_images += 1
        after = shutil.disk_usage(self.docker_root).free
        self.log("BE_CLEANUP_STORAGE after_free_bytes=" + str(after) + " reclaimed_bytes=" + str(max(0, after - before)))
        self.log("BE_CLEANUP=PASS removed_containers=" + str(removed) + " removed_images=" + str(removed_images))

    def build(self):
        """Build the release image with Buildx explicitly.

        `docker build` picks its builder from CLI and daemon defaults, so which builder ran was a
        property of the host rather than of this script: production logs from 2026-11-15 show
        classic-builder output on a host that now ships Buildx. Naming `buildx build` makes the
        builder, the platform and the destination of the image deterministic. `--load` puts the
        result in the local image store, which every later step (inspect, run, cleanup) depends on,
        and is what a non-`docker` driver would otherwise skip. The immutable `<image>:<sha>` tag,
        the GIT_SHA build argument behind the revision label, and the 30 minute ceiling are
        unchanged, so the image this produces is the same artifact as before."""
        platform = self.c.get("build_platform", "linux/amd64")
        require(bool(re.fullmatch(r"linux/[a-z0-9]+(?:/v[0-9]+)?", platform)), "Invalid build_platform")
        # Serialised against a Frontend deployment building through the same daemon. The build does
        # not start without the lock: neither a busy lock (the other repository is building) nor an
        # unavailable one (no lock file, so no serialisation at all) may be bypassed silently. This
        # is the last point where refusing costs nothing -- nothing has been built, backed up,
        # migrated or restarted yet -- so the deployment stops here rather than running unserialised.
        # The command below is unchanged by the lock, so the 2026-11-16 VPS validation still covers
        # exactly this invocation.
        handle, status = buildkit_lock(self.c.get("buildkit_lock_path", BUILDKIT_LOCK_PATH),
                                       self.c.get("buildkit_lock_build_seconds", 900), self.log, "build")
        require(handle is not None,
                "BUILDKIT_LOCK=" + str(status) + " stage=build; refusing to build without the shared"
                " BuildKit lock. Nothing was built, backed up, migrated or restarted.")
        try:
            return self.docker("buildx", "build",
                               "--progress", "plain",
                               "--platform", platform,
                               "--build-arg", "GIT_SHA=" + self.sha,
                               "--tag", self.image,
                               "--load",
                               str(self.release), timeout=1800)
        finally:
            handle.close()
            self.log("BUILDKIT_LOCK=RELEASED stage=build")

    def filesystems(self):
        """Free space per filesystem this deployment uses, the `df -h /` of the report,
        plus Docker's own storage breakdown. `system df` is read-only: it reports and
        reclaims nothing, and it is the only `system` call this deployment may make."""
        try:
            for line in self.docker("system", "df").splitlines():
                if line.strip():
                    self.log("BE_STORAGE_DOCKER " + " ".join(line.split()))
        except DeployError as exc:
            self.log("BE_STORAGE_DOCKER=UNKNOWN reason=" + str(exc))
        seen = []
        for label, path in (("root", "/"), ("docker", self.docker_root), ("state", self.state_dir)):
            try:
                usage = shutil.disk_usage(path)
            except OSError as exc:
                self.log("BE_STORAGE_FS=UNKNOWN which=" + label + " reason=" + str(exc))
                continue
            key = (usage.total, usage.free)
            self.log("BE_STORAGE_FS which=" + label + " path=" + str(path)
                     + " total=" + human(usage.total) + " used=" + human(usage.total - usage.free)
                     + " free=" + human(usage.free) + " free_bytes=" + str(usage.free)
                     + (" (same filesystem as an earlier line)" if key in seen else ""))
            seen.append(key)

    def retained(self):
        """Name the Current and Previous generation the VPS keeps, by container and image identity."""
        for reason, identifier in (("current", self.new_id), ("previous_rollback", self.old["Id"] if self.old else None)):
            if not identifier:
                self.log("BE_RETAINED=NONE reason=" + reason)
                continue
            try:
                container = self.inspect(identifier)
                size = json.loads(self.docker("image", "inspect", container["Image"]))[0].get("Size")
            except (DeployError, ValueError, KeyError, IndexError) as exc:
                self.log("BE_RETAINED=UNKNOWN reason=" + reason + " detail=" + str(exc))
                continue
            self.log("BE_RETAINED reason=" + reason + " container=" + container["Name"].lstrip("/")
                     + " tag=" + str(container["Config"].get("Image"))
                     + " image=" + str(container["Image"])
                     + " image_size=" + (human(size) if type(size) is int else "unknown"))

    def build_cache(self):
        """Bounded build-cache retention, so the shared BuildKit cache store cannot grow without
        limit. Cache only: `buildx prune` addresses the build cache and can never reach an image,
        container, volume or backup, whatever the arguments.

        The two bounds are applied as two separate calls, because combining them into one disables
        the ceiling. Buildx lifts `until=<h>h` out of the filter set into BuildKit's KeepDuration,
        and BuildKit's pruner only considers a record for deletion when its last-used time is older
        than that cut-off; it then stops as soon as a pass frees nothing, however far over the
        ceiling the store still is. A cache reused by every deployment is never that old, so a
        single call carrying both bounds can never enforce the ceiling. Passing the ceiling alone
        puts BuildKit in its space-reclaiming mode instead, deleting least-recently-used records one
        at a time until the store fits -- which evicts the dependency layer last, since every build
        reuses it and it is therefore both the most recently used and the most used record.

        The ceiling is a budget for the whole BuildKit store on the host, not for this repository:
        the Frontend deployment builds through the same daemon and the same default builder, so it
        prunes the same cache. The two ceilings have to agree; see deploy/README.md section 9."""
        policy = self.c.get("build_cache") or {}
        if policy.get("enabled") is False:
            self.log("BE_BUILD_CACHE=SKIPPED reason=disabled")
            return
        hours, cap = policy.get("max_age_hours", 168), policy.get("max_used_bytes", 8 * 1024**3)
        require(type(hours) is int and 1 <= hours <= 8760, "build_cache.max_age_hours out of range")
        require(type(cap) is int and cap >= 512 * 1024**2, "build_cache.max_used_bytes must allow at least 512 MiB")
        # Never prune while the other repository builds through the same store: that is exactly the
        # window where a prune would evict cache a running build is about to reuse. Pruning is
        # advisory and the deployment has already succeeded by now, so a lock that cannot be held --
        # busy or unavailable -- skips the prune with a warning instead of failing anything. The
        # build already refused to run unserialised, so an unavailable lock cannot reach this far
        # and leave the cache permanently unbounded.
        handle, status = buildkit_lock(self.c.get("buildkit_lock_path", BUILDKIT_LOCK_PATH),
                                       self.c.get("buildkit_lock_cache_seconds", 60), self.log, "cache")
        if handle is None:
            self.log("BE_BUILD_CACHE=SKIPPED reason=buildkit_lock_" + str(status).lower()
                     + "; nothing pruned, the next deployment applies the same bounds")
            return
        # `--max-used-space` is the ceiling allowed to remain. It is NOT the renamed `--keep-storage`:
        # Buildx renamed that one to `--reserved-space`, a floor to keep rather than a ceiling to
        # enforce, so it would never bound growth. `--force` only answers the confirmation prompt.
        # Each pass is reported and fails on its own, so one failure never hides the other's result.
        outcomes = []
        try:
            for name, bound in (("age", ("--filter", "until=" + str(hours) + "h")),
                                ("ceiling", ("--max-used-space=" + str(cap),))):
                try:
                    output = self.docker("buildx", "prune", "--force", *bound)
                except DeployError as exc:
                    outcomes.append(name + "=FAIL")
                    self.log("BE_BUILD_CACHE_WARNING pass=" + name + " status=FAIL exit=nonzero"
                             + " reclaimed_bytes=0 reason=" + str(exc)
                             + "; the other pass still runs and the deployment stays successful")
                    continue
                total = re.search(r"(?im)^Total:\s*(.+)$", output or "")
                text = total.group(1).strip() if total else "unreported"
                size = size_bytes(text)
                outcomes.append(name + "=PASS")
                self.log("BE_BUILD_CACHE_PASS pass=" + name + " status=PASS exit=0"
                         + " reclaimed=" + text
                         + " reclaimed_bytes=" + (str(size) if size is not None else "unreported"))
        finally:
            handle.close()
            self.log("BUILDKIT_LOCK=RELEASED stage=cache")
        statuses = [outcome.rpartition("=")[2] for outcome in outcomes]
        overall = "PASS" if statuses == ["PASS", "PASS"] else ("FAIL" if "PASS" not in statuses else "PARTIAL")
        self.log("BE_BUILD_CACHE=" + overall + " max_age_hours=" + str(hours)
                 + " max_used_bytes=" + str(cap) + " " + " ".join(outcomes))

    def execute(self):
        try:
            self.preflight()
            if os.environ.get("DEPLOY_PREFLIGHT_ONLY") == "1":
                self.log("DEPLOY_PREFLIGHT_ONLY=PASS; nothing built, backed up, migrated or restarted")
                self.log("BE_CLEANUP=SKIPPED reason=preflight_only")
                return 0
            if self.already_current:
                require(hashlib.sha256(Path(self.c["env_file"]).read_bytes()).hexdigest() == self.env_hash,
                        "Env changed during deployment")
                self.log("DEPLOY_SUCCESS already_current=true sha=" + self.sha + " version=" + self.expected_version)
                self.log("BE_CLEANUP=SKIPPED reason=already_current")
                return 0
            self.stage = "build"
            self.log(self.build())
            self.stage = "backup"
            self.backup()
            self.migrate()
            self.cut_over()
            self.stage = "complete"
            self.save("success")
            try:
                self.retain_backups()
            except OSError:
                self.log("BACKUP_RETENTION=WARN backups retained")
            self.log("DEPLOY_SUCCESS sha=" + self.sha + " version=" + self.expected_version)
        except Exception as exc:
            self.log("DEPLOY_FAILED stage=" + self.stage + " reason=" + str(exc))
            self.log("BE_CLEANUP=SKIPPED reason=deployment_failed")
            if self.stage == "preflight":
                self.log("DEPLOY_PREFLIGHT=FAIL; existing service and deployment journal untouched")
                return 1
            if self.stage == "backup":
                self.log("DB_BACKUP=FAIL")
            if self.stage == "migration":
                self.log("FLYWAY_MIGRATION=FAIL")
            outcome = "needs_review"
            if self.cutover:
                try:
                    self.rollback()
                    outcome = "rolled_back"
                except Exception as rollback_error:
                    self.log("ROLLBACK=NO-GO reason=" + str(rollback_error))
            else:
                self.log("ROLLBACK=NOT_ATTEMPTED")
                if self.stage in ("build", "backup", "admission"):
                    outcome = "failed_before_migration"
                elif self.stage == "cutover" and not self.old_stopped:
                    outcome = "old_retained"  # Migration verified; the untouched previous Backend still serves.
            self.save(outcome)
            return 1
        # Outside the deployment's try block: a cleanup failure can never reach the rollback above.
        # Each step below is independent and advisory: the deployment has already succeeded, so a
        # failure here is reported and nothing is retried, rolled back or removed.
        for step, warning in ((self.cleanup, "BE_CLEANUP_WARNING"), (self.build_cache, "BE_BUILD_CACHE_WARNING"),
                              (self.retained, "BE_RETAINED_WARNING"), (self.filesystems, "BE_STORAGE_FS_WARNING")):
            try:
                step()
            except Exception as exc:
                self.log(warning + " reason=" + str(exc) + "; deployment stays successful, remaining objects kept")
        return 0


def main():
    # PEP 706 extraction filters: Python 3.12+, also backported to 3.10.12+/3.11.4+ (e.g. Ubuntu 22.04).
    require(hasattr(tarfile, "data_filter"), "Python with safe tar extraction filters is required")
    os.umask(0o077)
    config_path = Path(os.environ.get("DEPLOY_CONFIG", "/etc/hsmibot/deploy.json"))
    config = json.loads(config_path.read_text())
    runner = Deployment(config, os.environ.get("DEPLOY_GIT_SHA", ""))
    runner.state_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (runner.state_dir / "deploy.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("DEPLOY_PREFLIGHT=FAIL another deployment holds VPS flock", flush=True)
            return 1
        return runner.execute()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (DeployError, OSError, ValueError, KeyError):
        print("DEPLOY_PREFLIGHT=FAIL invalid/missing deployment configuration", flush=True)
        sys.exit(1)
