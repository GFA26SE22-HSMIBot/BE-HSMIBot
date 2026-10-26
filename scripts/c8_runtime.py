"""Explicit C8 operator activation. No transport implementation, token minting or shell expansion."""
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import signal
import subprocess
import sys

from c7_evidence import decode, load_handoff, private, require, instant

ROOT = Path(__file__).resolve().parents[1]
MAIN = 'com.hsmibot.c7.C8Runtime'


def fingerprint():
    paths = set()
    for root in ('src/main', 'src/test/java/com/hsmibot/c7', 'scripts', 'target/classes', 'target/test-classes'):
        for path in (ROOT/root).rglob('*'):
            if path.is_file() and '__pycache__' not in path.parts and (root != 'scripts' or path.suffix == '.py'):
                paths.add(path.relative_to(ROOT).as_posix())
    paths.update(('pom.xml', 'target/c7-classpath.txt'))
    paths.update('docs/c8-'+name+'-lock.json' for name in ('robot-source', 'agent-supplement', 'observation-source', 'launcher-source'))
    digest = hashlib.sha256()
    for name in sorted(paths):
        digest.update((name+'\n').encode()); digest.update((ROOT/name).read_bytes())
    return digest.hexdigest()


def stamp():
    # Called ONLY after all selected tests and classpath generation succeed. Never grants live approval.
    from c8_upstream import dependency_status
    if not all(row['ok'] for row in dependency_status().values()):
        print('C8_RUNTIME_STAMP_WITHHELD: pinned Gateway regressions unavailable')
        return
    value = dict(fingerprint=fingerprint(), at=datetime.now(timezone.utc).isoformat(), liveApproved=False)
    (ROOT/'target/c8-offline.json').write_text(json.dumps(value)+'\n')


def launch_request(config):
    cfg = decode(private(config).read_text()); require(cfg.get('enabled') is True, 'C8_RUNTIME_DISABLED')
    state = Path(cfg['stateDirectory'])
    h = load_handoff(state/'c8-handoff.json')
    require((instant(h['expiresAt'])-datetime.now(timezone.utc)).total_seconds()>40, 'C8_HANDOFF_EXPIRING')
    value = {key: h[key] for key in ('sessionId', 'commandId', 'workflowRunId', 'stepRunId')}
    value.update(action='LAUNCH_ONCE', at=datetime.now(timezone.utc).isoformat())
    with os.fdopen(os.open(state/'request-launch.json', os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW, 0o600), 'w') as out:
        json.dump(value, out); out.flush(); os.fsync(out.fileno())
    print('C8_LAUNCH_REQUESTED: Backend still requires owned Robot readiness before dispatch')


def activate(mode, config, approved):
    require(approved, 'C8_EXPLICIT_LIVE_APPROVAL_REQUIRED')
    config = private(config); cfg = decode(config.read_text())
    require(cfg.get('enabled') is True, 'C8_RUNTIME_DISABLED')
    state = Path(cfg['stateDirectory'])
    require(state.is_absolute() and not state.is_symlink() and state.resolve()==state and state.is_dir(), 'C8_PRIVATE_STATE_REQUIRED')
    require(state.stat().st_uid==os.getuid() and state.stat().st_mode & 0o077 == 0, 'C8_PRIVATE_STATE_REQUIRED')
    require(not any((p/'.git').exists() for p in (state, *state.parents)), 'C8_EXTERNAL_STATE_REQUIRED')
    if mode == 'launch':
        launch_request(config); return 0
    require(mode in ('preflight', 'run', 'cancel'), 'C8_RUNTIME_MODE')
    classpath = str(ROOT/'target/test-classes')+os.pathsep+str(ROOT/'target/classes')+os.pathsep+(ROOT/'target/c7-classpath.txt').read_text().strip()
    env = {key:value for key,value in os.environ.items() if key in ('PATH','HOME','JAVA_HOME','LANG','LC_ALL','TMPDIR','SSH_AUTH_SOCK')}
    # Logs are outside the fresh attempt directory: reserve() must still see an empty directory.
    log_path = config.parent/(state.name+'-'+mode+'.log')
    with os.fdopen(os.open(log_path, os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW, 0o600), 'w') as log:
        child = subprocess.Popen(['java','-Duser.timezone=UTC','-cp',classpath,MAIN,mode,'--live-approved',str(config)],
                                 cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT)
        # Retain the exact Java child, forward interruption for its bounded cancellation/STOP hook.
        def stop(signum, frame):
            if child.poll() is None: child.send_signal(signal.SIGTERM)
        old = {s:signal.signal(s,stop) for s in (signal.SIGINT,signal.SIGTERM)}
        try:
            try: code=child.wait(timeout=240)
            except subprocess.TimeoutExpired:
                stop(None,None)
                try: child.wait(timeout=90)
                except subprocess.TimeoutExpired: child.kill(); child.wait(timeout=5)
                raise RuntimeError('C8_BACKEND_TERMINATION_UNCERTAIN')
        finally:
            for sig,handler in old.items():signal.signal(sig,handler)
    print('C8_RUNTIME_EXIT',code,'privateLog',log_path)
    return code
