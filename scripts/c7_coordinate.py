#!/usr/bin/env python3
"""C7-only operator coordination. prepare/check are offline; run requires live authorization."""
import argparse
import base64
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import queue
import select
import shlex
import signal
import subprocess
import sys
import threading
import time
sys.dont_write_bytecode = True
from c7_evidence import atomic, adapt, decode, ids, instant, load_handoff, private, ready, require

PIN = 'SHA256:2lkrWt+kUrsahKl8umSyxPP1jIWCBvn37v/y9zSbyuQ'
HOST = 'hsmibot@hsmibot.tailefcec3.ts.net'
SCRIPTS = ('c7_coordinate.py', 'c7_mock_observer.py', 'c7_evidence.py')
SCRIPT_DIR = '/home/hsmibot/.local/share/hsmibot-c7-observer'
HISTORY_FILES = ('attempt.json', 'dispatch.json', 'cleanup.json', 'backend.log', 'mock-ready.json')


def now():
    return datetime.now(timezone.utc)


def hashes(directory):
    return {name: hashlib.sha256((Path(directory) / name).read_bytes()).hexdigest() for name in SCRIPTS}


def prepare(previous, state):
    previous = private(previous)
    old = decode(previous.read_text())
    prior = Path(old['stateDirectory']).resolve()
    require(not (prior / 'backend.pid').exists(), 'PREVIOUS_PID_REQUIRES_REVIEW')
    require(decode(private(prior / 'cleanup.json').read_text()).get('state') == 'CANCELED_OR_ALREADY_TERMINAL', 'PREVIOUS_CLEANUP_UNPROVEN')
    files = {n: hashlib.sha256(private(prior / n).read_bytes()).hexdigest()
             for n in HISTORY_FILES if (prior / n).exists()}
    require(set(HISTORY_FILES[:4]) <= files.keys(), 'PREVIOUS_EVIDENCE_REQUIRED')
    state = Path(state).absolute()
    require(not state.exists() and not any((p / '.git').exists() for p in state.parents), 'FRESH_EXTERNAL_DIRECTORY_REQUIRED')
    require(state.name == 'hsmibot-c7-attempt-02', 'ATTEMPT_02_DIRECTORY_REQUIRED')
    state.mkdir(mode=0o700)
    cfg = dict(old, stateDirectory=str(state), mockReadyFile=str(state / 'mock-ready.json'),
               mockEvidenceFile=str(state / 'mock-evidence.json'))
    cfg['previousAttempts'] = list(old.get('previousAttempts', [])) + [dict(stateDirectory=str(prior), files=files)]
    cfg['coordinator'] = dict(knownHosts=str(prior / 'pi-known-hosts'),
        piDirectory='/home/hsmibot/.local/state/hsmibot-c7-observer/attempt-02',
        python='/home/hsmibot/.local/share/hsmibot-c7-venv/bin/python',
        mockScript='/home/hsmibot/GFA26SE22-HSMIBot/ops/mqtt/mock_robot.py',
        caFile='/home/hsmibot/.config/hsmibot-c7/broker-ca.pem',
        passwordFile='/home/hsmibot/.config/hsmibot-c7/robot-password',
        mockState='/home/hsmibot/.local/state/hsmibot-c7-mock')
    atomic(state / 'c7.json', cfg)
    print('ATTEMPT_02_CONFIG_PREPARED (no runtime started; credentials referenced by path only)')


def ssh_options(cfg):
    known = private(cfg['coordinator']['knownHosts'])
    value = subprocess.run(['ssh-keygen', '-lf', str(known), '-E', 'sha256'], capture_output=True, text=True, check=True).stdout.splitlines()
    require(len(value) == 1 and value[0].split()[1] == PIN and value[0].endswith('(ED25519)'), 'SSH_PIN_MISMATCH')
    return ['ssh', '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', '-o', 'HostKeyAlgorithms=ssh-ed25519',
            '-o', 'UserKnownHostsFile=' + str(known), '-o', 'GlobalKnownHostsFile=/dev/null', '-o', 'ConnectTimeout=5',
            '-o', 'ServerAliveInterval=2', '-o', 'ServerAliveCountMax=2', HOST]


def check(config):
    import c7
    cfg = decode(private(config).read_text()); state = Path(cfg['stateDirectory'])
    require(state.name == 'hsmibot-c7-attempt-02' and len(cfg.get('previousAttempts', [])) == 1, 'ATTEMPT_02_HISTORY_REQUIRED')
    require(not any((state / n).exists() for n in ('coordinator.json', 'backend.log', 'attempt.json', 'dispatch.json', 'mock-ready.json', 'mock-evidence.json', 'mock-session.jsonl')), 'ATTEMPT_ALREADY_USED')
    require(cfg['coordinator']['piDirectory'] == '/home/hsmibot/.local/state/hsmibot-c7-observer/attempt-02', 'WRONG_PI_ATTEMPT_DIRECTORY')
    ssh_options(cfg)  # Local pinned key validation only; no SSH or MQTT connection.
    subprocess.run(c7.java('check', Path(config).resolve()), check=True)
    print('C7_ATTEMPT_02_ARTIFACTS_PASS (no SSH/MQTT/runtime started)')
    return cfg


class Link:
    """One owned SSH process, bounded line reads, no reconnect/relaunch."""
    def __init__(self, process):
        self.process = process; self.messages = queue.Queue()
        def read():
            try:
                while True:
                    line = process.stdout.readline(1500001)
                    require(0 < len(line) <= 1500000 and line.endswith('\n'), 'SSH_EOF_OR_OVERSIZED_EVENT')
                    self.messages.put(decode(line))
            except Exception:
                self.messages.put({'event': 'ERROR'})
        threading.Thread(target=read, daemon=True).start()

    def send(self, value):
        self.process.stdin.write(json.dumps(value, allow_nan=False) + '\n'); self.process.stdin.flush()

    def receive(self, timeout):
        try: return self.messages.get(timeout=timeout)
        except queue.Empty: return None


def relay(link, h, state, cfg, healthy=lambda: None, clock=now, monotonic=time.monotonic):
    """Real snapshots/JSONL only; tests inject a pipe and clock, never an MQTT transport."""
    watching = False; started = False; received = False; deadline = monotonic() + 65
    while monotonic() < deadline:
        healthy()
        event = link.receive(0.1)
        if event is None: continue
        kind = event.get('event')
        require(kind in {'WATCHING', 'MOCK_STARTED', 'READY', 'EVIDENCE'}, 'REMOTE_COORDINATION_FAILED')
        ids(event, h); require(event.get('sessionId') == h['sessionId'], 'CROSS_ATTEMPT_SESSION')
        if kind == 'WATCHING':
            require(not watching, 'DUPLICATE_WATCHER'); watching = True
            require((clock() - instant(h['at'])).total_seconds() < 55, 'DISPATCH_HANDOFF_TOO_LATE')
            link.send(dict(start=True, sessionId=h['sessionId']))
        elif kind == 'MOCK_STARTED':
            require(watching and not started and type(event.get('pid')) is int and event['pid'] > 0, 'MOCK_OWNERSHIP_REQUIRED'); started = True
            atomic(state / 'pi-mock.json', event)
        elif kind == 'READY':
            require(watching and started and not received, 'READINESS_PHASE_INVALID')
            value = event['snapshot']
            # Accommodate the measured sub-second Pi clock lead without accepting future readiness.
            limit = monotonic() + 1
            while instant(value['at']) > clock() and monotonic() < limit:
                healthy(); time.sleep(0.02)
            at = clock(); ready(h, value, at)
            require((at - instant(value['at'])).total_seconds() < 2, 'READINESS_TRANSFER_SLOW')
            require((instant(h['expiresAt']) - at).total_seconds() > 10, 'COMMAND_TOO_CLOSE_TO_EXPIRY')
            atomic(Path(cfg['mockReadyFile']), value); received = True
            atomic(state / 'readiness-transfer.json', dict(at=at.isoformat(), sourceAt=value['at'], ageSeconds=(at-instant(value['at'])).total_seconds()))
        else:
            # Preserve even rejected/failed evidence; never publish a successful summary for it.
            raw = base64.b64decode(event['jsonl'], validate=True)
            require(0 < len(raw) <= 1024 * 1024, 'OVERSIZED_EVIDENCE')
            import c7
            c7.private_write(state / 'mock-session.jsonl', raw.decode('utf-8'))
            require(received and type(event.get('exitCode')) is int and event['exitCode'] == 0, 'MOCK_FAILED')
            adapt(state / 'dispatch.json', state / 'mock-session.jsonl', cfg['mockEvidenceFile'])
            return
    raise ValueError('COORDINATION_TIMEOUT')


def run(config):
    import c7
    cfg = check(config); state = Path(cfg['stateDirectory'])
    atomic(state / 'coordinator.json', dict(state='CONSUMED', at=now().isoformat(), pid=os.getpid()))
    backend = None; ssh = None; success = False
    def interrupted(signum, frame): raise KeyboardInterrupt()
    old_handlers = {s: signal.signal(s, interrupted) for s in (signal.SIGTERM, signal.SIGINT)}
    try:
        with open(state / 'launcher.log', 'x') as log:
            os.chmod(state / 'launcher.log', 0o600)
            backend = subprocess.Popen([sys.executable, str(c7.ROOT / 'scripts/c7.py'), 'run', str(config)], stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
            deadline = time.monotonic() + 40
            while not (state / 'dispatch.json').exists():
                require(backend.poll() is None, 'BACKEND_EXITED_BEFORE_DISPATCH')
                require(time.monotonic() < deadline, 'DISPATCH_TIMEOUT'); time.sleep(0.1)
            h = load_handoff(state / 'dispatch.json')
            for entry in cfg['previousAttempts']:
                prior = load_handoff(Path(entry['stateDirectory']) / 'dispatch.json')
                require(all(h[k] > prior[k] for k in ('commandId','workflowRunId','stepRunId')), 'CURRENT_IDS_NOT_FRESH')
            remote = shlex.join([cfg['coordinator']['python'], SCRIPT_DIR + '/c7_coordinate.py', 'pi-session'])
            with open(state / 'ssh.log', 'x') as errors:
                os.chmod(state / 'ssh.log', 0o600)
                ssh = subprocess.Popen(ssh_options(cfg) + [remote], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errors, text=True, start_new_session=True)
                link = Link(ssh); link.send(dict(handoff=h, coordinator=cfg['coordinator'], scripts=hashes(c7.ROOT / 'scripts')))
                def healthy(): require(backend.poll() is None, 'BACKEND_EXITED_DURING_COORDINATION')
                relay(link, h, state, cfg, healthy)
                require(ssh.wait(timeout=8) == 0, 'REMOTE_EXIT_FAILED')
            require(backend.wait(timeout=25) == 0, 'BACKEND_E2E_FAILED')
            require(decode(private(state / 'go-evidence.json').read_text()).get('outcome') == 'GO', 'MISSING_BACKEND_GO')
            success = True
    finally:
        # Ctrl-C reaches this coordinator only; shield its bounded cleanup from repeated signals.
        for sig in old_handlers: signal.signal(sig, signal.SIG_IGN)
        try:
            cleanup(config, cfg, backend, ssh)
        finally:
            for sig, handler in old_handlers.items(): signal.signal(sig, handler)
    require(success, 'C7_NO_GO'); print('GO: coordinated C7 completed; verify retained go-evidence.json')


def cleanup(config, cfg, backend, ssh):
    """Independent cleanup branches: a broken SSH connection must not skip Backend fencing."""
    import c7
    state = Path(cfg['stateDirectory']); errors = []
    try:
        if backend is not None and backend.poll() is None:
            pidfile = state / 'backend.pid'
            if pidfile.exists():
                pid = int(pidfile.read_text())
                parent = subprocess.check_output(['ps','-p',str(pid),'-o','ppid='], text=True).strip()
                require(parent == str(backend.pid), 'BACKEND_PID_OWNERSHIP_MISMATCH')
                subprocess.run([sys.executable, str(c7.ROOT / 'scripts/c7.py'), 'stop', str(config)], capture_output=True, timeout=5, check=True)
            backend.wait(timeout=25)
    except Exception:
        errors.append('BACKEND_STOP_REQUIRES_REVIEW')
    try:
        if ssh is not None and ssh.poll() is None:
            ssh.stdin.close()  # Pi loop treats EOF as cancellation of its owned Mock.
            try: ssh.wait(timeout=12)
            except subprocess.TimeoutExpired: ssh.terminate(); ssh.wait(timeout=5)
    except Exception:
        errors.append('SSH_STOP_REQUIRES_REVIEW')
    try:
        if backend is not None:
            require(backend.poll() is not None, 'BACKEND_STILL_RUNNING')
            fenced = subprocess.run(c7.java('fenced', Path(config)), capture_output=True, timeout=20)
            if fenced.returncode:
                # Starts only the existing MQTT-disabled, migration-disabled cancellation context.
                with open(state / 'cancel.log', 'x') as log:
                    os.chmod(state / 'cancel.log', 0o600)
                    subprocess.run(c7.java('cancel', Path(config)), stdout=log, stderr=subprocess.STDOUT, timeout=45, check=True)
                subprocess.run(c7.java('fenced', Path(config)), capture_output=True, check=True, timeout=20)
    except Exception:
        errors.append('DATABASE_FENCE_REQUIRES_REVIEW')
    atomic(state / 'coordinator-cleanup.json', dict(state='CLEANUP_REQUIRED' if errors else 'FENCED', errors=errors, at=now().isoformat()))
    require(not errors, 'CLEANUP_REQUIRED')


class ReadinessWatcher:
    def __init__(self, path, handoff):
        self.path = path; self.handoff = handoff
        require(not path.exists() and not path.is_symlink(), 'STALE_READINESS')

    def poll(self):
        if not self.path.exists(): return None
        value = decode(private(self.path).read_text())
        require(value.get('sessionId') == self.handoff['sessionId'], 'CROSS_ATTEMPT_READINESS')
        if value.get('ready') is not True: return None
        ready(self.handoff, value, now())
        return value


def emit(h, event, **values):
    print(json.dumps(dict(event=event, sessionId=h['sessionId'], **{k:h[k] for k in ('robotId','commandId','workflowRunId','stepRunId')}, **values), allow_nan=False), flush=True)


def pi_session():
    """Only the explicitly authorized run subcommand reaches this Pi-side process."""
    process = None
    def interrupted(signum, frame): raise KeyboardInterrupt()
    signal.signal(signal.SIGTERM, interrupted)
    try:
        require(select.select([sys.stdin], [], [], 10)[0], 'HANDOFF_TIMEOUT')
        request = decode(sys.stdin.readline(65537)); h = request['handoff']; cfg = request['coordinator']
        require(request['scripts'] == hashes(Path(__file__).resolve().parent), 'STAGED_SCRIPT_MISMATCH')
        repo = '/home/hsmibot/GFA26SE22-HSMIBot'
        require(subprocess.check_output(['git','-C',repo,'rev-parse','--short=7','HEAD'],text=True).strip() == '4caef9c', 'MOCK_BASELINE_MISMATCH')
        subprocess.run(['git','-C',repo,'diff','--quiet','4caef9c','--','ops/mqtt/mock_robot.py'], check=True)
        state = Path(cfg['piDirectory']); require(str(state) == '/home/hsmibot/.local/state/hsmibot-c7-observer/attempt-02', 'WRONG_PI_ATTEMPT_DIRECTORY')
        require(not state.exists() and not state.is_symlink(), 'PI_ATTEMPT_ALREADY_USED'); state.mkdir(mode=0o700)
        atomic(state / 'dispatch.json', h); h = load_handoff(state / 'dispatch.json')
        journal = Path(cfg['mockState']) / ('command-' + str(h['commandId']) + '.jsonl')
        require(not journal.exists() and not journal.is_symlink(), 'MOCK_COMMAND_ALREADY_CLAIMED')
        readiness = state / 'ready.json'
        # Arm and inspect the watcher before asking Mac for permission to launch this one Mock.
        watcher = ReadinessWatcher(readiness, h); watcher.poll(); emit(h, 'WATCHING')
        require(select.select([sys.stdin], [], [], 8)[0], 'START_HANDSHAKE_TIMEOUT')
        start = decode(sys.stdin.readline(65537)); require(start == dict(start=True, sessionId=h['sessionId']), 'START_SESSION_MISMATCH')
        args = [cfg['python'], SCRIPT_DIR + '/c7_mock_observer.py', '--mock-script', cfg['mockScript'],
                '--handoff', str(state / 'dispatch.json'), '--readiness-file', str(readiness),
                '--ca-file', cfg['caFile'], '--password-file', cfg['passwordFile'], '--state-dir', cfg['mockState'], '--backend-ready']
        with open(state / 'mock.log', 'x') as log:
            os.chmod(state / 'mock.log', 0o600)
            process = subprocess.Popen(args, stdout=log, stderr=subprocess.STDOUT, env=dict(os.environ, PYTHONDONTWRITEBYTECODE='1'), start_new_session=True)
            emit(h, 'MOCK_STARTED', pid=process.pid)
            deadline = time.monotonic() + 65; sent = False
            while process.poll() is None:
                require(time.monotonic() < deadline, 'MOCK_TIMEOUT')
                if select.select([sys.stdin], [], [], 0)[0]:
                    require(bool(sys.stdin.readline()), 'MAC_DISCONNECTED')
                    raise ValueError('UNEXPECTED_CONTROL_MESSAGE')
                if not sent:
                    value = watcher.poll()
                    if value is not None: emit(h, 'READY', snapshot=value); sent = True
                time.sleep(0.1)
            raw = private(journal).read_bytes(); require(len(raw) <= 1024 * 1024, 'OVERSIZED_EVIDENCE')
            emit(h, 'EVIDENCE', jsonl=base64.b64encode(raw).decode('ascii'), exitCode=process.returncode)
    finally:
        if process is not None and process.poll() is None:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=5)


def main():
    os.umask(0o077)
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('mode', choices=['prepare','check','run','pi-session'])
    p.add_argument('config', nargs='?')
    p.add_argument('--previous'); p.add_argument('--state')
    args = p.parse_args()
    if args.mode == 'prepare': prepare(args.previous, args.state)
    elif args.mode == 'pi-session': pi_session()
    elif args.mode == 'check': check(args.config)
    else: run(Path(args.config).resolve())


if __name__ == '__main__':
    try: main()
    except (Exception, KeyboardInterrupt):
        # Do not expose subprocess exceptions, logs, credentials or rejected raw messages.
        print('NO_GO: C7 coordinator failed; preserve evidence and verify scoped cleanup.', file=sys.stderr)
        raise SystemExit(1)
