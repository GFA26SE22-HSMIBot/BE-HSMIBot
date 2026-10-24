#!/usr/bin/env python3
"""C7 operator harness. It never implements MQTT, shells secret values, or starts a Mock Robot."""
import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import signal
import subprocess
import sys
sys.dont_write_bytecode = True
from c7_evidence import adapt

ROOT = Path(__file__).resolve().parents[1]
JAVA_MAIN = "com.hsmibot.c7.C7Backend"
URL = "jdbc:postgresql://127.0.0.1:55432/hsmibot_mqtt_integration_c41"


def private_write(path, content):
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as out:
        out.write(content)


def init(state, db):
    state = Path(state).resolve()
    if state.is_relative_to(ROOT):
        raise RuntimeError("STATE_INSIDE_REPOSITORY")
    state.mkdir(mode=0o700, parents=True, exist_ok=True)
    private_write(state / "bootstrap.properties", "\n".join([
        "JWT_SECRET=" + base64.b64encode(secrets.token_bytes(32)).decode(),
        "EMAIL_OTP_SECRET=" + base64.b64encode(secrets.token_bytes(32)).decode(),
        "HSMIBOT_ADMIN_EMAIL=c7-admin@example.test",
        "HSMIBOT_ADMIN_PASSWORD=" + secrets.token_urlsafe(36), ""]))
    private_write(state / "truststore.password", secrets.token_urlsafe(32) + "\n")
    config = {"dbProperties": str(Path(db).resolve()), "stateDirectory": str(state),
              "brokerUri": "ssl://hsmibot.tailefcec3.ts.net:8883", "serverPort": 18087,
              "credentialFile": str(state / "mqtt-credentials.json"),
              "caCertificate": str(state / "ca.pem"), "caSha256": "",
              "trustStore": str(state / "truststore.p12"),
              "trustStorePasswordFile": str(state / "truststore.password"),
              "bootstrapProperties": str(state / "bootstrap.properties"),
              "exclusiveBackendConfirmed": False, "mockReadyFile": str(state / "mock-ready.json"),
              "mockEvidenceFile": str(state / "mock-evidence.json")}
    private_write(state / "c7.json", json.dumps(config, indent=2) + "\n")
    print("Prepared private C7 configuration:", state / "c7.json")
    print("MQTT credentials, verified CA/truststore, fingerprint and Mock readiness are still required.")


def call(command, state, name, env=None):
    path = state / (name + ".log")
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | (os.O_EXCL if name in ("backend", "cancel") else os.O_TRUNC), 0o600), "w") as log:
        result = subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT)
    if result.returncode:
        raise RuntimeError(name.upper().replace("-", "_") + "_FAILED_PRIVATE_LOG_" + str(path))


def java(mode, config):
    cp = str(ROOT / "target/test-classes") + os.pathsep + str(ROOT / "target/classes") + os.pathsep + (ROOT / "target/c7-classpath.txt").read_text().strip()
    return ["java", "-Duser.timezone=UTC", "-cp", cp, JAVA_MAIN, mode, str(config)]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["init", "offline", "inspect", "check", "adapt", "run", "stop", "cancel", "fenced"])
    parser.add_argument("config", help="private c7.json; for init, use the private state directory")
    parser.add_argument("--db", default="/private/tmp/hsmibot-mqtt-c41/db.env")
    parser.add_argument("--input", help="adapt: actual transferred Mock JSONL path, mode 0600")
    args = parser.parse_args()
    if args.mode == "init":
        init(args.config, args.db)
        return
    config = Path(args.config).resolve()
    settings = json.loads(config.read_text())
    state = Path(settings["stateDirectory"])
    if args.mode == "adapt":
        adapt(state / "dispatch.json", args.input, settings["mockEvidenceFile"])
        print("PASS: actual Mock JSONL validated; summary atomically published.")
        return
    if args.mode == "stop":
        pid = int((state / "backend.pid").read_text())
        command = subprocess.check_output(["ps", "-p", str(pid), "-o", "command="], text=True)
        if JAVA_MAIN not in command or str(config) not in command:
            raise RuntimeError("PID_OWNERSHIP_MISMATCH")
        os.kill(pid, signal.SIGTERM)
        print("Requested shutdown of the C7 Backend only; database/evidence retained.")
        return
    if args.mode == "offline":
        env = os.environ.copy()
        for key in list(env):
            if key.startswith(("PG_AUTH_", "MQTT_", "C7_", "DB_", "SUPABASE_", "SPRING_")):
                del env[key]
        call([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-v"], state, "python-offline", env)
        call(["mvn", "-q", "clean", "-Dtest=C7SupportTest,C7HistoryTest,C7PhasesTest,C7OrchestrationTest,WorkflowIntegrationTest,MigrationDiscoveryTest,MqttContractTest,MqttIntegrationContractTest,MqttIntegrationTest,MqttMigrationTest,MqttRestartTest", "test",
              "dependency:build-classpath", "-DincludeScope=test", "-Dmdep.outputFile=target/c7-classpath.txt"], state, "offline", env)
        call(java("inspect", config), state, "database-inspect", env)
        db = dict(line.split("=", 1) for line in Path(settings["dbProperties"]).read_text().splitlines() if line and not line.startswith("#"))
        if db.get("DB_URL") != URL:
            raise RuntimeError("WRONG_DATABASE_URL")
        env.update(C7_CONFIG=str(config), MQTT_MIGRATION_TEST_URL=URL,
                   MQTT_MIGRATION_TEST_USERNAME=db["DB_USERNAME"], MQTT_MIGRATION_TEST_PASSWORD=db["DB_PASSWORD"])
        # Public C4.1 is already prepared: never rerun the empty-public bootstrap test.
        tests = "C7DatabaseReadinessTest,C7PostgresOrchestrationTest,PostgresMqttMigrationTest#unassistedCleanChainExposesHistoricalV18Dependency+adminV34HistoryRemainsCompatibleWithV35ThroughV39+seedAlreadyAppliedAsV34IsRejectedWithoutHistoryRepair"
        call(["mvn", "-q", "-Dtest=" + tests, "test"], state, "postgres", env)
        subprocess.run(java("stamp", config), cwd=ROOT, check=True)
        return
    if args.mode == "run":
        call(java("run", config), state, "backend")
        proof = json.loads((state / "go-evidence.json").read_text())
        print("GO", {key: proof[key] for key in ("workflowRunId", "stepRunId", "commandId", "committed", "outbox")})
        return
    if args.mode == "cancel":
        call(java("cancel", config), state, "cancel")
        print("PASS: scoped cancellation checked with MQTT disabled; evidence retained.")
        return
    result = subprocess.run(java(args.mode, config), cwd=ROOT)
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        # Configuration and process exceptions may contain secrets: emit only a fixed failure label.
        print("NO_GO: C7 operation failed. Inspect private logs locally; do not paste credentials.", file=sys.stderr)
        raise SystemExit(1)
