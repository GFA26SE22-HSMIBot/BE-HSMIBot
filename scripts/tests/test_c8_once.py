from copy import deepcopy
from datetime import datetime, timedelta, timezone
import json
import base64
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch, Mock

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import c8_once
from c8_once import coordinate, validate_handoff


class Fake:
    """External dependencies only; these records are explicit unit-test fixtures."""
    def __init__(self, root, failure=None):
        self.root, self.failure, self.events = root, failure, []
        self.cfg = {'fixture':{'ownerAccountId':6,'robotDatabaseId':5,'workflowId':12},'stateDirectory':str(root)}
        now = datetime.now(timezone.utc)
        self.h = dict(schemaVersion=1,brokerUri='ssl://hsmibot.tailefcec3.ts.net:8883',
                      commandId=8,workflowRunId=9,stepRunId=10,ownerAccountId=6,robotDatabaseId=5,workflowId=12,
                      robotId='hsmibot',sessionId='explicit-unit-test-session',at=now.isoformat(),
                      expiresAt=(now+timedelta(seconds=120)).isoformat())
        self.h['command'] = dict(schemaVersion=1,type='COMMAND',robotId='hsmibot',commandId=8,workflowRunId=9,
                                 stepRunId=10,stepType='CONDITION',action='WAIT',input={'duration_seconds':1},
                                 expiresAt=self.h['expiresAt'])

    def event(self, event):
        self.events.append(event)
        if event == self.failure:raise ValueError('SIMULATED_EXTERNAL_FAILURE')

    def remote(self, action, h=None):self.event(action)
    def cli(self, mode):self.event(mode)
    def start(self):self.event('run')
    def handoff(self):self.event('handoff');return deepcopy(self.h)
    def interrupt(self):self.event('interrupt')

    def wait(self):
        self.event('wait')
        frames = {'command.json':self.h['command'],
                  'result.json':dict(type='STEP_RESULT',robotId='hsmibot',commandId=8,workflowRunId=9,stepRunId=10,status='SUCCEEDED'),
                  'ack.json':dict(type='RESULT_ACK',robotId='hsmibot',commandId=8,workflowRunId=9,stepRunId=10,status='ACCEPTED'),
                  'c8-manual-evidence-pending.json':dict(backendTerminalVerified=True,robotEvidenceVerified=False,c8LiveGo=False)}
        for name,value in frames.items():
            if name == self.failure:continue
            p=self.root/name;p.write_text(json.dumps(value));p.chmod(0o600)


class OnceTest(unittest.TestCase):
    def test_exited_backend_without_handoff_preserves_actual_failure_and_never_retries(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            root=Path(d);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            p=state/'c8-runtime-failure.json'
            p.write_text(json.dumps(dict(primary='C8_FRESH_WORKFLOW_SCOPE_REQUIRED',outcome='UNVERIFIED')));p.chmod(0o600)
            ops=c8_once.Real(root/'config',dict(stateDirectory=str(state)),root,root)
            ops.child=Mock();ops.child.poll.return_value=2;ops.child.wait.return_value=2
            with patch.object(c8_once.subprocess,'run') as external:
                with self.assertRaisesRegex(ValueError,'^C8_FRESH_WORKFLOW_SCOPE_REQUIRED$'):ops.handoff()
                with self.assertRaisesRegex(ValueError,'^C8_FRESH_WORKFLOW_SCOPE_REQUIRED$'):ops.wait()
                external.assert_not_called()
            self.assertFalse((state/'request-launch.json').exists())

    def test_preflight_failure_reports_only_backend_code_without_starting_run(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            root=Path(d);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            p=root/(state.name+'-preflight.log')
            p.write_text('private diagnostic must never be forwarded\nC8_BACKEND_NO_GO C8_FRESH_WORKFLOW_SCOPE_REQUIRED; preserve evidence\n');p.chmod(0o600)
            ops=c8_once.Real(root/'config',dict(stateDirectory=str(state)),root,root)
            with patch.object(c8_once.subprocess,'run',return_value=Mock(returncode=2,stdout='',stderr='')) as external:
                with self.assertRaisesRegex(ValueError,'^C8_FRESH_WORKFLOW_SCOPE_REQUIRED$'):ops.cli('preflight')
                self.assertEqual(external.call_count,1)
            self.assertIsNone(ops.child)

    def test_missing_malformed_or_nonprivate_failure_evidence_keeps_generic_no_retry(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            root=Path(d);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            ops=c8_once.Real(root/'config',dict(stateDirectory=str(state)),root,root)
            p=state/'c8-runtime-failure.json';fallback='C8_ONCE_NO_HANDOFF_NO_RETRY'
            self.assertEqual(ops.failure_reason('run',fallback),fallback)
            for raw in ('{',json.dumps(dict(primary='not a fixed error code',outcome='UNVERIFIED')),
                        json.dumps(dict(primary='C8_TEST_ONLY',outcome='SUCCEEDED'))):
                p.write_text(raw);p.chmod(0o600)
                self.assertEqual(ops.failure_reason('run',fallback),fallback)
            p.write_text(json.dumps(dict(primary='C8_TEST_ONLY',outcome='UNVERIFIED')));p.chmod(0o644)
            self.assertEqual(ops.failure_reason('run',fallback),fallback)

    def test_default_disabled_never_reads_inputs_or_starts_a_process(self):
        with patch.object(sys,'argv',['c8_once','--config','/private/tmp/missing']),patch.object(c8_once,'Real') as real:
            with self.assertRaisesRegex(ValueError,'C8_EXPLICIT_LIVE_APPROVAL_REQUIRED'):c8_once.main()
            real.assert_not_called()

    def test_atomic_coordinator_fence_prevents_duplicate_run_and_disables_config(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            root=Path(d);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            # Not a valid JWT; isolated expiry-gate fixture, never transmitted or authenticated.
            claims=base64.urlsafe_b64encode(json.dumps({'sub':'6','exp':datetime.now(timezone.utc).timestamp()+300}).encode()).decode().rstrip('=')
            token=root/'token';token.write_text('unit-header.'+claims+'.unit-signature');token.chmod(0o600)
            cfg=dict(enabled=True,stateDirectory=str(state),accessTokenFile=str(token),fixture={'ownerAccountId':6})
            config=root/'config';config.write_text(json.dumps(cfg));config.chmod(0o600)
            with patch.object(sys,'argv',['c8_once','--config',str(config),'--live-approved']),patch.object(c8_once,'Real') as real,patch.object(c8_once,'coordinate',return_value='C8_E2E_WAITING_MANUAL_EVIDENCE') as coord:
                self.assertEqual(c8_once.main(),0)
                self.assertFalse(json.loads(config.read_text())['enabled'])
                config.write_text(json.dumps(cfg))
                with self.assertRaises(FileExistsError):c8_once.main()
                self.assertEqual(coord.call_count,1);self.assertEqual(real.call_count,1)

    def test_all_operator_authorization_precedes_run_and_only_one_launch(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            ops=Fake(Path(d))
            self.assertEqual(coordinate(ops.cfg,ops),'C8_E2E_WAITING_MANUAL_EVIDENCE')
            self.assertEqual(ops.events,['check','preflight','run','handoff','admit','launch','wait','interrupt','disable'])

    def test_missing_privilege_or_preflight_failure_never_starts_backend(self):
        for phase in ('check','preflight'):
            with self.subTest(phase=phase),tempfile.TemporaryDirectory(dir='/private/tmp') as d:
                ops=Fake(Path(d),phase)
                with self.assertRaises(ValueError):coordinate(ops.cfg,ops)
                self.assertNotIn('run',ops.events);self.assertNotIn('admit',ops.events)

    def test_stale_handoff_or_mismatched_ids_never_admits_or_launches(self):
        for change in ('stale','mismatch','expired','consumed'):
            with self.subTest(change=change),tempfile.TemporaryDirectory(dir='/private/tmp') as d:
                ops=Fake(Path(d))
                if change=='stale':ops.h['at']=(datetime.now(timezone.utc)-timedelta(seconds=11)).isoformat()
                if change=='mismatch':ops.h['command']['commandId']=999
                if change=='expired':
                    ops.h['expiresAt']=(datetime.now(timezone.utc)+timedelta(seconds=2)).isoformat()
                    ops.h['command']['expiresAt']=ops.h['expiresAt']
                if change=='consumed':
                    for k in ('commandId','workflowRunId','stepRunId'):ops.h[k]=ops.h['command'][k]=3
                with self.assertRaises(ValueError):coordinate(ops.cfg,ops)
                self.assertNotIn('admit',ops.events);self.assertNotIn('launch',ops.events);self.assertNotIn('disable',ops.events)

    def test_ambiguous_admission_is_never_repeated_or_released(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            ops=Fake(Path(d),'admit')
            with self.assertRaises(ValueError):coordinate(ops.cfg,ops)
            self.assertEqual(ops.events.count('admit'),1);self.assertNotIn('launch',ops.events)
            self.assertEqual(ops.events[-2:],['interrupt','disable'])

    def test_runtime_failure_never_becomes_acceptance_or_retry(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            ops=Fake(Path(d),'wait')
            with self.assertRaises(ValueError):coordinate(ops.cfg,ops)
            self.assertEqual(ops.events.count('run'),1);self.assertEqual(ops.events.count('launch'),1)
            self.assertFalse((Path(d)/'ack.json').exists())

    def test_missing_result_ack_or_terminal_evidence_stays_no_go(self):
        for name in ('command.json','result.json','ack.json','c8-manual-evidence-pending.json'):
            with self.subTest(name=name),tempfile.TemporaryDirectory(dir='/private/tmp') as d:
                ops=Fake(Path(d),name)
                with self.assertRaises(ValueError):coordinate(ops.cfg,ops)
                self.assertEqual(ops.events[-1],'disable')

    def test_cleanup_failure_cannot_return_pending_success(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            ops=Fake(Path(d),'disable')
            with self.assertRaises(ValueError):coordinate(ops.cfg,ops)

    def test_cleanup_error_preserves_primary_admission_failure(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as d:
            class BothFail(Fake):
                def remote(self,action,h=None):
                    self.events.append(action)
                    if action in ('admit','disable'):raise ValueError(action.upper()+'_FAILED')
            ops=BothFail(Path(d))
            with self.assertRaisesRegex(ValueError,'ADMIT_FAILED') as caught:coordinate(ops.cfg,ops)
            self.assertIn('DISABLE_FAILED',str(caught.exception.__cause__))

    def test_hardware_or_boolean_duration_cannot_reach_admission(self):
        for field,value in (('stepType','NAVIGATE'),('action','MOVE'),('input',{'duration_seconds':True})):
            with self.subTest(field=field),tempfile.TemporaryDirectory(dir='/private/tmp') as d:
                ops=Fake(Path(d));ops.h['command'][field]=value
                with self.assertRaises(ValueError):validate_handoff(ops.h,ops.cfg,datetime.now(timezone.utc))


if __name__=='__main__':unittest.main()
