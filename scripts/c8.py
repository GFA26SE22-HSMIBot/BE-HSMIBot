#!/usr/bin/env python3
"""C8 offline verification and explicit live interlock. No SSH, MQTT or database CLI."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, agent_requirements, verify_pair

ROOT = Path(__file__).resolve().parents[1]
ROBOT_COMMIT = "d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3"
JAVA_TESTS = ",".join((
    "C8SessionTest", "C8BackendTest", "C8AttemptTest", "C8NativeRobotSideTest", "C8CliObservationsTest", "C7SupportTest", "C7HistoryTest", "C7PhasesTest",
    "C7OrchestrationTest", "MqttContractTest", "MqttIntegrationContractTest", "MigrationDiscoveryTest"))


def offline(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT):
    verify_pair(source,supplement)
    # Allowlist excludes ambient staging DB, MQTT, Spring, Maven option and credential overrides.
    env = {k: v for k, v in os.environ.items()
           if k in ("PATH", "HOME", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR")}
    env['C8_ROBOT_SOURCE'] = str(Path(source).resolve())
    env['C8_AGENT_SUPPLEMENT'] = str(Path(supplement).resolve())
    subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-v"],
                   cwd=ROOT, env=env, check=True)
    subprocess.run([sys.executable,"-B","scripts/c8_upstream.py","--robot-source",str(Path(source).resolve()),
                    "--agent-supplement",str(Path(supplement).resolve())],cwd=ROOT,env=env,check=True)
    subprocess.run(["mvn", "-o", "-q", "-Dspring.config.import=", "-Duser.timezone=UTC",
                    "-Dc8.robot-source=" + str(Path(source).resolve()), "-Dtest=" + JAVA_TESTS, "test"], cwd=ROOT, env=env, check=True)
    print("PASS: offline C8/C7/MQTT checks; no live readiness certification")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("offline", "export-list", "check", "run", "cancel", "fenced"))
    parser.add_argument("--robot-source", type=Path, default=DEFAULT_SOURCE)
    parser.add_argument("--agent-supplement",type=Path,default=DEFAULT_SUPPLEMENT)
    args = parser.parse_args(argv)
    if args.mode == "offline":
        offline(args.robot_source,args.agent_supplement)
        return 0
    if args.mode == "export-list":
        verify_pair(args.robot_source,args.agent_supplement)
        print('\n'.join(agent_requirements(args.robot_source)['missing']))
        return 0
    if args.mode == "check":
        proof = verify_pair(args.robot_source,args.agent_supplement)
        print("SOURCE_CONTRACT_VERIFIED_OFFLINE files=" + str(proof['filesVerified']) + " agentModules="+str(len(proof['agentImportGraph']))+" commit=" + proof['commit'])
    # No config, flag, environment variable or synthetic readiness can bypass this interlock.
    print("NO_GO: runtime operations blocked; owned live observation/recovery evidence unverified; "
          "see docs/c8-backend-handoff.md (Robot baseline " + ROBOT_COMMIT + ").", file=sys.stderr)
    return 2


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (Exception, KeyboardInterrupt):
        print("NO_GO: C8 offline checks failed; inspect local test reports.", file=sys.stderr)
        raise SystemExit(1)
