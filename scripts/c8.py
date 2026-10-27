#!/usr/bin/env python3
"""C8 offline verification; explicit operator runtime activation remains disabled by default."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, DEFAULT_OBSERVATION, DEFAULT_LAUNCHER, LAUNCHER_LOCK, agent_requirements, verify_launcher

ROOT = Path(__file__).resolve().parents[1]
ROBOT_COMMIT = json.loads(LAUNCHER_LOCK.read_text())['commit']
JAVA_TESTS = ",".join((
    "C8StagingFixtureTest", "C8SessionTest", "C8BackendTest", "C8AttemptTest", "C8NativeRobotSideTest", "C8CliObservationsTest", "C8ObservationCoordinatorTest", "C8BoundedLauncherTest", "C8PayloadExportsTest", "C8RuntimeTest", "C7SupportTest", "C7HistoryTest", "C7PhasesTest",
    "C7OrchestrationTest", "MqttContractTest", "MqttIntegrationContractTest", "MigrationDiscoveryTest"))


def offline(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT,observation=DEFAULT_OBSERVATION,launcher=DEFAULT_LAUNCHER):
    (ROOT/'target/c8-offline.json').unlink(missing_ok=True)
    verify_launcher(source,supplement,observation,launcher)
    # Allowlist excludes ambient staging DB, MQTT, Spring, Maven option and credential overrides.
    env = {k: v for k, v in os.environ.items()
           if k in ("PATH", "HOME", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR")}
    env['C8_ROBOT_SOURCE'] = str(Path(source).resolve())
    env['C8_AGENT_SUPPLEMENT'] = str(Path(supplement).resolve())
    env['C8_OBSERVATION_SOURCE'] = str(Path(observation).resolve())
    env['C8_LAUNCHER_SOURCE'] = str(Path(launcher).resolve())
    subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-v"],
                   cwd=ROOT, env=env, check=True)
    subprocess.run([sys.executable,"-B","scripts/c8_upstream.py","--robot-source",str(Path(source).resolve()),
                    "--agent-supplement",str(Path(supplement).resolve()),"--observation-source",str(Path(observation).resolve()),"--launcher-source",str(Path(launcher).resolve())],cwd=ROOT,env=env,check=True)
    subprocess.run(["mvn", "-o", "-q", "-Dspring.config.import=", "-Duser.timezone=UTC",
                    "-Dc8.robot-source=" + str(Path(source).resolve()), "-Dtest=" + JAVA_TESTS, "test",
                    "dependency:build-classpath", "-DincludeScope=test", "-Dmdep.outputFile=target/c7-classpath.txt"], cwd=ROOT, env=env, check=True)
    from c8_runtime import stamp
    stamp()
    print("PASS: offline C8/C7/MQTT checks; no live readiness certification")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("offline", "export-list", "check", "preflight", "run", "launch", "cancel", "fenced"))
    parser.add_argument("--config", type=Path, help="existing private C8 runtime config; no credentials in argv")
    parser.add_argument("--live-approved", action="store_true", help="explicit activation; does not replace config/approval/preflight guards")
    parser.add_argument("--robot-source", type=Path, default=DEFAULT_SOURCE)
    parser.add_argument("--agent-supplement",type=Path,default=DEFAULT_SUPPLEMENT)
    parser.add_argument("--observation-source",type=Path,default=DEFAULT_OBSERVATION)
    parser.add_argument("--launcher-source",type=Path,default=DEFAULT_LAUNCHER)
    args = parser.parse_args(argv)
    if args.mode == "offline":
        offline(args.robot_source,args.agent_supplement,args.observation_source,args.launcher_source)
        return 0
    if args.mode == "export-list":
        verify_launcher(args.robot_source,args.agent_supplement,args.observation_source,args.launcher_source)
        print('\n'.join(agent_requirements(args.robot_source)['missing']))
        return 0
    if args.mode == "check":
        proof = verify_launcher(args.robot_source,args.agent_supplement,args.observation_source,args.launcher_source)
        print("SOURCE_CONTRACT_VERIFIED_OFFLINE files=" + str(proof['filesVerified']) + " effectiveFiles="+str(proof['effectiveFiles'])+" agentModules="+str(len(proof['agentImportGraph']))+" launcherCommit=" + proof['launcherCommit'])
    if args.mode in ("preflight", "run", "launch", "cancel") and args.live_approved and args.config is not None:
        verify_launcher(args.robot_source,args.agent_supplement,args.observation_source,args.launcher_source)
        from c8_runtime import activate
        return activate(args.mode,args.config,True)
    # Missing explicit activation/config never starts a process. Java repeats all safety gates.
    print("NO_GO: runtime operations blocked; owned live observation/recovery evidence unverified; "
          "see docs/c8-backend-handoff.md (Robot baseline " + ROBOT_COMMIT + ").", file=sys.stderr)
    return 2


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (Exception, KeyboardInterrupt):
        print("NO_GO: C8 offline checks failed; inspect local test reports.", file=sys.stderr)
        raise SystemExit(1)
