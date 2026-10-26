#!/usr/bin/env python3
"""C8 offline verification and explicit live interlock. No SSH, MQTT or database CLI."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, DEFAULT_OBSERVATION, agent_requirements, verify_all

ROOT = Path(__file__).resolve().parents[1]
ROBOT_COMMIT = "3785029b1d63d8b1bbbddebf7e98803b89bdae22"
JAVA_TESTS = ",".join((
    "C8SessionTest", "C8BackendTest", "C8AttemptTest", "C8NativeRobotSideTest", "C8CliObservationsTest", "C8ObservationCoordinatorTest", "C7SupportTest", "C7HistoryTest", "C7PhasesTest",
    "C7OrchestrationTest", "MqttContractTest", "MqttIntegrationContractTest", "MigrationDiscoveryTest"))


def offline(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT,observation=DEFAULT_OBSERVATION):
    verify_all(source,supplement,observation)
    # Allowlist excludes ambient staging DB, MQTT, Spring, Maven option and credential overrides.
    env = {k: v for k, v in os.environ.items()
           if k in ("PATH", "HOME", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR")}
    env['C8_ROBOT_SOURCE'] = str(Path(source).resolve())
    env['C8_AGENT_SUPPLEMENT'] = str(Path(supplement).resolve())
    env['C8_OBSERVATION_SOURCE'] = str(Path(observation).resolve())
    subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-v"],
                   cwd=ROOT, env=env, check=True)
    subprocess.run([sys.executable,"-B","scripts/c8_upstream.py","--robot-source",str(Path(source).resolve()),
                    "--agent-supplement",str(Path(supplement).resolve()),"--observation-source",str(Path(observation).resolve())],cwd=ROOT,env=env,check=True)
    subprocess.run(["mvn", "-o", "-q", "-Dspring.config.import=", "-Duser.timezone=UTC",
                    "-Dc8.robot-source=" + str(Path(source).resolve()), "-Dtest=" + JAVA_TESTS, "test"], cwd=ROOT, env=env, check=True)
    print("PASS: offline C8/C7/MQTT checks; no live readiness certification")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("offline", "export-list", "check", "run", "cancel", "fenced"))
    parser.add_argument("--robot-source", type=Path, default=DEFAULT_SOURCE)
    parser.add_argument("--agent-supplement",type=Path,default=DEFAULT_SUPPLEMENT)
    parser.add_argument("--observation-source",type=Path,default=DEFAULT_OBSERVATION)
    args = parser.parse_args(argv)
    if args.mode == "offline":
        offline(args.robot_source,args.agent_supplement,args.observation_source)
        return 0
    if args.mode == "export-list":
        verify_all(args.robot_source,args.agent_supplement,args.observation_source)
        print('\n'.join(agent_requirements(args.robot_source)['missing']))
        return 0
    if args.mode == "check":
        proof = verify_all(args.robot_source,args.agent_supplement,args.observation_source)
        print("SOURCE_CONTRACT_VERIFIED_OFFLINE files=" + str(proof['filesVerified']) + " effectiveFiles="+str(proof['effectiveFiles'])+" agentModules="+str(len(proof['agentImportGraph']))+" observationCommit=" + proof['observationCommit'])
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
