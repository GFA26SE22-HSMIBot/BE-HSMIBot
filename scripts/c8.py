#!/usr/bin/env python3
"""C8 offline verification and explicit live interlock. No SSH, MQTT or database CLI."""
import argparse
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
ROBOT_COMMIT = "d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3"
JAVA_TESTS = ",".join((
    "C8SessionTest", "C8BackendTest", "C8AttemptTest", "C7SupportTest", "C7HistoryTest", "C7PhasesTest",
    "C7OrchestrationTest", "MqttContractTest", "MqttIntegrationContractTest"))


def offline():
    # Allowlist excludes ambient staging DB, MQTT, Spring, Maven option and credential overrides.
    env = {k: v for k, v in os.environ.items()
           if k in ("PATH", "HOME", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR")}
    subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-v"],
                   cwd=ROOT, env=env, check=True)
    subprocess.run(["mvn", "-o", "-q", "-Dspring.config.import=", "-Duser.timezone=UTC",
                    "-Dtest=" + JAVA_TESTS, "test"], cwd=ROOT, env=env, check=True)
    print("PASS: offline C8/C7/MQTT checks; no live readiness certification")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("offline", "check", "run", "cancel", "fenced"))
    args = parser.parse_args(argv)
    if args.mode == "offline":
        offline()
        return 0
    # No config, flag, environment variable or synthetic readiness can bypass this interlock.
    print("NO_GO: native C8 Gateway/ROS contract binding and live launcher unavailable; "
          "see docs/c8-backend-handoff.md (Robot baseline " + ROBOT_COMMIT + ").", file=sys.stderr)
    return 2


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (Exception, KeyboardInterrupt):
        print("NO_GO: C8 offline checks failed; inspect local test reports.", file=sys.stderr)
        raise SystemExit(1)
