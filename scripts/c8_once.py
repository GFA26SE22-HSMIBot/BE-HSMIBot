#!/usr/bin/env python3
"""One operator command around the committed C8 adapter; no MQTT/ROS implementation."""
import argparse
import base64
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shlex
import signal
import subprocess
import sys
import time

from c7_evidence import URI, decode, ids, instant, private, require
from c8_source import DEFAULT_LAUNCHER, LAUNCHER_LOCK

ROOT = Path(__file__).resolve().parents[1]
HOST = 'hsmibot@hsmibot.tailefcec3.ts.net'
ROBOT_ROOT = '/home/hsmibot/GFA26SE22-HSMIBot'


def validate_handoff(h, cfg, now):
    """Validate real adapter output, never create identifiers or MQTT payloads."""
    keys = ('commandId', 'workflowRunId', 'stepRunId')
    ids = [h.get(k) for k in keys]
    require(type(h.get('schemaVersion')) is int and h['schemaVersion']==1 and h.get('brokerUri')==URI,
            'C8_ONCE_HANDOFF_IDENTITY')
    require(all(type(v) is int and 0 < v <= 9223372036854775807 for v in ids), 'C8_ONCE_IDS')
    require(ids != [3, 3, 3], 'C8_CONSUMED_TUPLE')
    require(all(h.get(k) == cfg['fixture'][k] for k in ('ownerAccountId', 'robotDatabaseId', 'workflowId')), 'C8_ONCE_FIXTURE')
    c = h.get('command', {})
    require([c.get(k) for k in keys] == ids and c.get('robotId') == h.get('robotId') == 'hsmibot'
            and c.get('type') == 'COMMAND' and type(c.get('schemaVersion')) is int and c['schemaVersion'] == 1,
            'C8_ONCE_COMMAND')
    require(c.get('stepType') == 'CONDITION' and c.get('action') == 'WAIT'
            and c.get('input') == {'duration_seconds': 1} and type(c['input']['duration_seconds']) is int, 'C8_ONCE_WAIT')
    require(c.get('expiresAt') == h.get('expiresAt') and (instant(h['expiresAt']) - now).total_seconds() > 40,
            'C8_ONCE_EXPIRING')
    require(-2 <= (now - instant(h['at'])).total_seconds() < 10, 'C8_ONCE_STALE_HANDOFF')
    require(isinstance(h.get('sessionId'), str) and len(h['sessionId']) >= 16, 'C8_ONCE_SESSION')
    return ids


# This is local operator configuration admission, not a Robot readiness/evidence adapter.
# UID10001 uses stdlib only; the private home is not added to its Python path.
UPDATE = r'''
import datetime,fcntl,hashlib,json,os,pathlib,stat,sys
q=json.load(sys.stdin);p=pathlib.Path(q['config']);fd=os.open(p,os.O_RDWR|os.O_NOFOLLOW)
try:
 s=os.fstat(fd);assert stat.S_ISREG(s.st_mode) and s.st_uid==os.getuid()==10001
 fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB);raw=os.read(fd,16385);assert len(raw)<=16384
 n=json.loads(raw)
 if q['action']=='disable':
  assert n['expected_command_ids']==q['ids']
  n['enabled']=False
 else:
  assert n['enabled'] is False and n['expected_command_ids'] is None
  a=pathlib.Path(q['authority']);s=a.lstat();assert stat.S_ISREG(s.st_mode) and s.st_uid==os.getuid() and s.st_mode&0o077==0
  review=json.loads(a.read_text())
  expected=dict(broker_host=n['broker_host'],broker_port=n['broker_port'],topic_prefix=n['topic_prefix'],robot_id='hsmibot',robot_username=n['username'],backend_username='hsmibot-backend-active',single_backend_acl_verified=True,retained_messages_disabled=True,canonical_database_preserved=True,dds_wait_only_isolation_verified=True)
  assert set(review)==set(expected)|{'valid_until'} and all(type(review.get(k)) is type(v) and review[k]==v for k,v in expected.items())
  left=(datetime.datetime.fromisoformat(review['valid_until'].replace('Z','+00:00'))-datetime.datetime.now(datetime.timezone.utc)).total_seconds()
  assert 180<left<=86400
  if q['action']=='admit':
   assert len(q['ids'])==3 and all(type(v) is int and 0<v<=9223372036854775807 for v in q['ids']) and q['ids']!=[3,3,3]
   assert (datetime.datetime.fromisoformat(q['expiresAt'].replace('Z','+00:00'))-datetime.datetime.now(datetime.timezone.utc)).total_seconds()>40
   n['enabled']=True;n['expected_command_ids']=q['ids']
 if q['action']!='check':
  raw=(json.dumps(n,indent=2)+chr(10)).encode();os.lseek(fd,0,os.SEEK_SET);os.ftruncate(fd,0)
  with os.fdopen(os.dup(fd),'wb') as stream:stream.write(raw);stream.flush();os.fsync(stream.fileno())
 print(json.dumps(dict(action=q['action'],ids=n['expected_command_ids'],enabled=n['enabled'])))
finally:os.close(fd)
'''

REMOTE = r'''
import json,subprocess,sys
q=json.load(sys.stdin)
assert subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip()==q['commit']
fmt='{"id":{{json .Id}},"name":{{json .Name}},"running":{{json .State.Running}},"status":{{json .State.Status}},"restart":{{json .HostConfig.RestartPolicy.Name}},"restart_count":{{json .RestartCount}},"mounts":{{json .Mounts}}}'
g=json.loads(subprocess.check_output(['docker','inspect','--format',fmt,q['robot']['gatewayContainer']],text=True))
assert g['id']==q['robot']['gatewayContainer'] and g['name']=='/hsmibot-c8-mqtt-gateway' and not g['running'] and g['restart']=='no' and g['restart_count']==0
if q['action']!='disable':
 assert subprocess.check_output(['docker','inspect','--format','{{.State.Running}} {{.State.Health.Status}}','hsmibot-c6-broker-broker-1'],text=True).strip()=='true healthy'
 assert g['status'] in ('created','exited')
 r=json.loads(subprocess.check_output(['docker','inspect','--format',fmt,q['robot']['rosContainer']],text=True));assert r['id']==q['robot']['rosContainer'] and r['name']=='/gfa26se22-hsmibot-ros' and r['running']
 top=subprocess.check_output(['docker','top',r['id'],'-eo','pid,comm'],text=True).splitlines()[1:];assert len(top)==1 and top[0].split()[-1]=='sleep'
mounts={m['Destination']:m for m in g['mounts']}
assert mounts['/var/lib/hsmibot-mqtt']['Source']==q['robot']['stateDirectory']
q['config']=mounts['/run/mqtt/gateway.json']['Source'];q['authority']=mounts['/run/mqtt/authority-review.json']['Source']
p=subprocess.run(['sudo','-n','/usr/bin/setpriv','--reuid=10001','--regid=10001','--clear-groups','--','/usr/bin/python3','-B','-c',q.pop('update')],input=json.dumps(q),capture_output=True,text=True,timeout=5)
assert p.returncode==0,'C8_ADMISSION_AUTHORITY_OR_CONFIGURATION_UNVERIFIED'
print(p.stdout,end='')
'''


class Real:
    def __init__(self, config, cfg, launcher, audit):
        self.config, self.cfg, self.launcher, self.audit = config, cfg, launcher, audit
        self.child = None
        self.env = {k: v for k, v in os.environ.items() if k in ('PATH','HOME','JAVA_HOME','LANG','LC_ALL','TMPDIR','SSH_AUTH_SOCK')}

    def command(self, mode):
        return [sys.executable, '-B', 'scripts/c8.py', mode, '--config', str(self.config),
                '--launcher-source', str(self.launcher), '--live-approved']

    def failure_reason(self, mode, fallback):
        """Expose only a fixed Backend error code, never private log/config contents."""
        state = Path(self.cfg['stateDirectory'])
        try:
            failure = state/'c8-runtime-failure.json'
            if mode == 'run' and failure.exists():
                require(failure.stat().st_size <= 16384, 'C8_FAILURE_LIMIT')
                row = decode(private(failure).read_text())
                code = row.get('primary')
                if row.get('outcome') == 'UNVERIFIED' and isinstance(code,str) and re.fullmatch(r'C8_[A-Z][A-Z0-9_]{0,127}',code):
                    return code
            log = self.config.parent/(state.name+'-'+mode+'.log')
            if log.exists():
                require(log.stat().st_size <= 1048576, 'C8_FAILURE_LIMIT')
                matches = re.findall(r'^C8_BACKEND_NO_GO (C8_[A-Z][A-Z0-9_]{0,127});[^\n]*$',
                                     private(log).read_text(),re.MULTILINE)
                if len(matches) == 1:return matches[0]
        except (OSError,ValueError,TypeError,AttributeError):
            pass  # Missing/invalid evidence cannot authorize a retry or success.
        return fallback

    def cli(self, mode):
        p = subprocess.run(self.command(mode), cwd=ROOT, env=self.env, capture_output=True, text=True, timeout=45)
        self.save(mode + '-cli.json', dict(exit=p.returncode, stdout=p.stdout, stderr=p.stderr))
        if p.returncode != 0:
            raise ValueError(self.failure_reason(mode, 'C8_ONCE_' + mode.upper() + '_FAILED'))

    def remote(self, action, h=None):
        q = dict(action=action, robot=self.cfg['robot'], commit=json.loads(LAUNCHER_LOCK.read_text())['commit'], update=UPDATE)
        if h is not None:
            q.update(ids=[h[k] for k in ('commandId','workflowRunId','stepRunId')], expiresAt=h['expiresAt'])
        cmd = 'cd ' + shlex.quote(ROBOT_ROOT) + ' && python3 -B -c ' + shlex.quote(REMOTE)
        p = subprocess.run(['ssh','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=3',
                            '-o','ServerAliveInterval=2','-o','ServerAliveCountMax=2',HOST,cmd],
                           input=json.dumps(q), capture_output=True, text=True, timeout=12, env=self.env)
        self.save(action + '-receipt.json', dict(exit=p.returncode, stdout=p.stdout, stderr=p.stderr))
        require(p.returncode == 0, 'C8_ONCE_' + action.upper() + '_UNVERIFIED_NO_RETRY')
        receipt = decode(p.stdout)
        require(receipt.get('action') == action, 'C8_ONCE_ADMISSION_RECEIPT')
        if action == 'admit':
            require(receipt.get('ids') == q['ids'] and receipt.get('enabled') is True, 'C8_ONCE_ADMISSION_RECEIPT')

    def save(self, name, value):
        with os.fdopen(os.open(self.audit/name, os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW, 0o600), 'w') as f:
            json.dump(value, f); f.flush(); os.fsync(f.fileno())

    def start(self):
        with os.fdopen(os.open(self.audit/'backend-cli.log', os.O_WRONLY|os.O_CREAT|os.O_EXCL, 0o600), 'w') as log:
            self.child = subprocess.Popen(self.command('run'), cwd=ROOT, env=self.env, stdout=log, stderr=subprocess.STDOUT)

    def handoff(self):
        path = Path(self.cfg['stateDirectory'])/'c8-handoff.json';until = time.monotonic()+90
        while True:
            if self.child.poll() is not None:
                raise ValueError(self.failure_reason('run','C8_ONCE_NO_HANDOFF_NO_RETRY'))
            require(time.monotonic()<until, 'C8_ONCE_NO_HANDOFF_NO_RETRY')
            if path.exists():
                try:return decode(private(path).read_text())
                except json.JSONDecodeError:pass  # producer may be finishing its first write
            time.sleep(.1)

    def wait(self):
        if self.child.wait(timeout=350) != 0:
            raise ValueError(self.failure_reason('run','C8_ONCE_RUNTIME_FAILED_NO_RETRY'))

    def interrupt(self):
        if self.child is not None and self.child.poll() is None:
            self.child.send_signal(signal.SIGTERM)  # existing Backend hook owns cancellation and STOP
            self.child.wait(timeout=100)


def coordinate(cfg, ops):
    h = None
    admission_attempted = False
    primary = None
    try:
        # These both complete before run/ARMED; no operator prompt can occur later.
        ops.remote('check')
        ops.cli('preflight')
        ops.start()
        h = ops.handoff()
        validate_handoff(h, cfg, datetime.now(timezone.utc))
        admission_attempted = True
        ops.remote('admit', h)
        ops.cli('launch')
        ops.wait()
        state = Path(cfg['stateDirectory'])
        frames = {}
        for name, kind in (('command.json','COMMAND'),('result.json','STEP_RESULT'),('ack.json','RESULT_ACK')):
            frame = decode(private(state/name).read_text());ids(frame,h)
            require(frame.get('type') == kind, 'C8_ONCE_EXPORT_MISMATCH');frames[kind] = frame
        require(frames['COMMAND'] == h['command'] and frames['STEP_RESULT'].get('status') == 'SUCCEEDED'
                and frames['RESULT_ACK'].get('status') == 'ACCEPTED', 'C8_ONCE_EXPORT_MISMATCH')
        pending = decode(private(state/'c8-manual-evidence-pending.json').read_text())
        require(pending.get('backendTerminalVerified') is True and pending.get('robotEvidenceVerified') is False
                and pending.get('c8LiveGo') is False, 'C8_ONCE_ACCEPTANCE_UNVERIFIED')
        return 'C8_E2E_WAITING_MANUAL_EVIDENCE'
    except BaseException as error:
        primary = error
        raise
    finally:
        try:
            try:ops.interrupt()
            finally:
                if admission_attempted:
                    # Never signal a Robot here; disable only its exact stopped Gateway's admission.
                    ops.remote('disable', h)
        except BaseException as cleanup:
            if primary is not None:raise primary from cleanup
            raise


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--config', type=Path, required=True)
    p.add_argument('--launcher-source', type=Path, default=DEFAULT_LAUNCHER)
    p.add_argument('--live-approved', action='store_true')
    a = p.parse_args();require(a.live_approved, 'C8_EXPLICIT_LIVE_APPROVAL_REQUIRED')
    config = private(a.config);cfg = decode(config.read_text());require(cfg.get('enabled') is True, 'C8_RUNTIME_DISABLED')
    state = Path(cfg['stateDirectory'])
    require(state.resolve()==state and state.is_dir() and state.stat().st_uid==os.getuid()
            and state.stat().st_mode&0o077==0 and not any(state.iterdir()), 'C8_FRESH_EXTERNAL_STATE_REQUIRED')
    require(not any((d/'.git').exists() for d in (state,*state.parents)), 'C8_EXTERNAL_STATE_REQUIRED')
    # Expiry check only; the production HTTP path still verifies the real JWT signature/owner.
    token = private(cfg['accessTokenFile']).read_text().strip().split('.')
    require(len(token)==3, 'C8_NORMAL_LOGIN_TOKEN_REQUIRED')
    claims = decode(base64.urlsafe_b64decode(token[1]+'='*(-len(token[1])%4)))
    require(claims.get('sub')==str(cfg['fixture']['ownerAccountId']) and type(claims.get('exp')) in (int,float)
            and claims['exp']>time.time()+180, 'C8_FRESH_NORMAL_LOGIN_REQUIRED')
    audit = config.parent/(state.name+'-coordinator');audit.mkdir(mode=0o700)  # atomic replay fence, never remove
    ops = Real(config,cfg,a.launcher_source,audit)
    ops.save('reviewed-config.json',cfg)
    try:
        result = coordinate(cfg,ops);ops.save('outcome.json',dict(status=result));print(result)
        return 0
    except BaseException as error:
        reason=str(error) if re.fullmatch('[A-Z][A-Z0-9_]+',str(error)) else 'COORDINATION_FAILED_OR_UNVERIFIED'
        ops.save('outcome.json',dict(status='C8_NO_GO',reason=reason,automaticRetry=False))
        print('C8_NO_GO '+reason+'; preserve the consumed scope and coordinator receipts; no automatic retry',file=sys.stderr)
        return 2
    finally:
        # The original reviewed bytes stay in the private audit directory for approval-hash review.
        disabled=dict(cfg,enabled=False)
        with os.fdopen(os.open(config,os.O_WRONLY|os.O_TRUNC|os.O_NOFOLLOW),'w') as f:
            json.dump(disabled,f,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())


if __name__ == '__main__':
    try:raise SystemExit(main())
    except (Exception,KeyboardInterrupt):
        print('C8_NO_GO: preparation inputs invalid; no automatic retry',file=sys.stderr);raise SystemExit(2)
