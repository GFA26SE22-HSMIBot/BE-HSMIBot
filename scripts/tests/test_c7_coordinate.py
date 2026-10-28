import base64
import copy
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch, Mock
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from c7_coordinate import PIN, ReadinessWatcher, cleanup, prepare, relay, ssh_options
from c7_evidence import atomic
from test_c7_evidence import example, snapshot, raw


class Pipe:
    def __init__(self, events): self.events = list(events); self.sent = []
    def send(self, value): self.sent.append(value)
    def receive(self, timeout): return self.events.pop(0) if self.events else {'event':'ERROR'}


class CoordinatorTest(unittest.TestCase):
    def setup_attempt(self, folder):
        state = Path(folder).resolve(); state.chmod(0o700)
        h, rows = example(); atomic(state / 'dispatch.json', h)
        common = {k:h[k] for k in ('robotId','commandId','workflowRunId','stepRunId','sessionId')}
        events = [dict(common,event='WATCHING'),dict(common,event='MOCK_STARTED',pid=123),
                  dict(common,event='READY',snapshot=snapshot(rows)),
                  dict(common,event='EVIDENCE',jsonl=base64.b64encode(raw(rows)).decode(),exitCode=0)]
        cfg = dict(mockReadyFile=str(state/'mock-ready.json'),mockEvidenceFile=str(state/'mock-evidence.json'))
        at = datetime.fromisoformat(rows[3]['at'])+timedelta(seconds=0.3)
        return state,h,rows,events,cfg,lambda:at

    def test_watcher_handshake_precedes_readiness_and_real_evidence_is_adapted(self):
        with tempfile.TemporaryDirectory() as d:
            state,h,rows,events,cfg,clock = self.setup_attempt(d); pipe=Pipe(events)
            relay(pipe,h,state,cfg,clock=clock)
            self.assertEqual(pipe.sent,[dict(start=True,sessionId=h['sessionId'])])
            self.assertEqual(json.loads((state/'mock-ready.json').read_text())['sourceEvent'],rows[3])
            self.assertEqual((state/'mock-session.jsonl').read_bytes(),raw(rows))
            proof=json.loads((state/'mock-evidence.json').read_text())
            self.assertEqual(proof['messages'][-1]['payload']['status'],'ACCEPTED')
            self.assertEqual(proof['commandId'],h['commandId'])

    def test_no_publication_for_out_of_order_or_cross_attempt_events(self):
        for change in ('order','session','id'):
            with self.subTest(change=change),tempfile.TemporaryDirectory() as d:
                state,h,rows,events,cfg,clock=self.setup_attempt(d)
                if change=='order': events[0],events[1]=events[1],events[0]
                if change=='session': events[0]['sessionId']='another-session'
                if change=='id': events[0]['commandId']=1
                with self.assertRaises(ValueError): relay(Pipe(events),h,state,cfg,clock=clock)
                self.assertFalse((state/'mock-ready.json').exists())

    def test_stale_partial_mismatched_epoch_and_suback_readiness_rejected(self):
        for change in ('stale','partial','epoch','id','qos','native','expired','lifetime'):
            with self.subTest(change=change),tempfile.TemporaryDirectory() as d:
                state,h,rows,events,cfg,clock=self.setup_attempt(d); value=events[2]['snapshot']
                if change=='stale':
                    old=clock; clock=lambda:old()+timedelta(seconds=35)
                if change=='partial': del value['sourceEvent']
                if change=='epoch': value['connection_epoch']=2
                if change=='id': value['stepRunId']=99
                if change=='qos': value['subscriptions'][0]['qos']=0
                if change=='native': value['sourceEvent']['event']='SESSION_CLAIMED'
                if change=='expired': h['expiresAt']=clock().isoformat()
                if change=='lifetime':
                    old=clock; clock=lambda:old()+timedelta(seconds=50)
                    value['at']=clock().isoformat();value['sourceEvent']['at']=value['at']
                with self.assertRaises((ValueError,KeyError)): relay(Pipe(events),h,state,cfg,clock=clock)
                self.assertFalse((state/'mock-ready.json').exists())

    def test_missing_readiness_and_timeout_never_publish_success(self):
        with tempfile.TemporaryDirectory() as d:
            state,h,rows,events,cfg,clock=self.setup_attempt(d)
            with self.assertRaisesRegex(ValueError,'MOCK_FAILED'): relay(Pipe(events[:2]+events[3:]),h,state,cfg,clock=clock)
            self.assertFalse((state/'mock-evidence.json').exists())
        with tempfile.TemporaryDirectory() as d:
            state,h,rows,events,cfg,clock=self.setup_attempt(d); ticks=iter([0,66])
            with self.assertRaisesRegex(ValueError,'COORDINATION_TIMEOUT'): relay(Pipe([]),h,state,cfg,clock=clock,monotonic=lambda:next(ticks))
            self.assertFalse((state/'mock-ready.json').exists())

    def test_missing_or_mismatched_ack_preserves_raw_evidence_without_success_summary(self):
        for change in ('missing','mismatch','exit'):
            with self.subTest(change=change),tempfile.TemporaryDirectory() as d:
                state,h,rows,events,cfg,clock=self.setup_attempt(d)
                if change=='missing': rows=[r for r in rows if r['event']!='RESULT_ACK_MATCHED']
                if change=='mismatch': rows[12]['payload']['commandId']=1
                events[-1]['jsonl']=base64.b64encode(raw(rows)).decode()
                if change=='exit': events[-1]['exitCode']=1
                with self.assertRaises(ValueError):relay(Pipe(events),h,state,cfg,clock=clock)
                self.assertEqual((state/'mock-session.jsonl').read_bytes(),raw(rows))
                self.assertFalse((state/'mock-evidence.json').exists())

    def test_ssh_requires_exact_pinned_key_and_strict_verification(self):
        with tempfile.TemporaryDirectory() as d:
            f=Path(d).resolve()/'known';f.write_text('public-key-placeholder');f.chmod(0o600)
            cfg={'coordinator':{'knownHosts':str(f)}}
            with patch('c7_coordinate.subprocess.run') as call:
                call.return_value.stdout='256 '+PIN+' host (ED25519)\n'
                args=ssh_options(cfg);self.assertIn('StrictHostKeyChecking=yes',args)
                self.assertIn('GlobalKnownHostsFile=/dev/null',args)
                call.return_value.stdout='256 SHA256:incorrect host (ED25519)\n'
                with self.assertRaisesRegex(ValueError,'SSH_PIN_MISMATCH'):ssh_options(cfg)

    def test_watcher_rejects_partial_and_cross_attempt_files(self):
        with tempfile.TemporaryDirectory() as d:
            state,h,rows,events,cfg,clock=self.setup_attempt(d); path=state/'pi-ready.json'
            watcher=ReadinessWatcher(path,h); self.assertIsNone(watcher.poll())
            path.write_text('{'); path.chmod(0o600)
            with self.assertRaises(ValueError):watcher.poll()
            path.write_text(json.dumps(dict(ready=True,sessionId='different')))
            with self.assertRaisesRegex(ValueError,'CROSS_ATTEMPT'):watcher.poll()

    def test_broken_ssh_cleanup_still_checks_backend_database_fence(self):
        with tempfile.TemporaryDirectory() as d:
            state=Path(d).resolve();state.chmod(0o700)
            backend=Mock();backend.poll.return_value=1
            ssh=Mock();ssh.poll.return_value=None;ssh.stdin.close.side_effect=OSError()
            with patch('c7.java',return_value=['read-only-fenced']) as java,patch('c7_coordinate.subprocess.run') as call:
                call.return_value.returncode=0
                with self.assertRaisesRegex(ValueError,'CLEANUP_REQUIRED'):cleanup(state/'c7.json',dict(stateDirectory=str(state)),backend,ssh)
                java.assert_called_once_with('fenced',state/'c7.json')
                self.assertEqual(json.loads((state/'coordinator-cleanup.json').read_text())['state'],'CLEANUP_REQUIRED')

    def test_cleanup_never_signals_foreign_pid_or_cancels_under_running_backend(self):
        with tempfile.TemporaryDirectory() as d:
            state=Path(d).resolve();state.chmod(0o700);(state/'backend.pid').write_text('123')
            backend=Mock(pid=456);backend.poll.return_value=None
            with patch('c7_coordinate.subprocess.check_output',return_value='999'),patch('c7_coordinate.subprocess.run') as call:
                with self.assertRaisesRegex(ValueError,'CLEANUP_REQUIRED'):cleanup(state/'c7.json',dict(stateDirectory=str(state)),backend,None)
                call.assert_not_called()
                backend.wait.assert_not_called()

    def test_failed_fence_uses_only_existing_scoped_disabled_cancel(self):
        with tempfile.TemporaryDirectory() as d:
            state=Path(d).resolve();state.chmod(0o700);backend=Mock();backend.poll.return_value=1
            with patch('c7.java',side_effect=lambda mode,path:[mode]),patch('c7_coordinate.subprocess.run',side_effect=[Mock(returncode=1),Mock(returncode=0),Mock(returncode=0)]) as call:
                cleanup(state/'c7.json',dict(stateDirectory=str(state)),backend,None)
                self.assertEqual([c.args[0] for c in call.call_args_list],[['fenced'],['cancel'],['fenced']])
                self.assertEqual(json.loads((state/'coordinator-cleanup.json').read_text())['state'],'FENCED')

    def test_prepare_preserves_old_artifacts_and_only_references_secrets(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d).resolve(); old=root/'attempt-01';old.mkdir(mode=0o700)
            for n in ('attempt.json','dispatch.json','backend.log'): (old/n).write_text('retained');(old/n).chmod(0o600)
            atomic(old/'cleanup.json',dict(state='CANCELED_OR_ALREADY_TERMINAL'))
            cfg=dict(stateDirectory=str(old),credentialFile='/missing-secret-not-read',trustStorePasswordFile='/missing-store-password')
            atomic(old/'c7.json',cfg); before={p.name:p.read_bytes() for p in old.iterdir()}
            state=root/'hsmibot-c7-attempt-02';prepare(old/'c7.json',state)
            value=json.loads((state/'c7.json').read_text())
            self.assertEqual(value['credentialFile'],'/missing-secret-not-read')
            self.assertEqual(value['mockReadyFile'],str(state/'mock-ready.json'))
            self.assertEqual({p.name:p.read_bytes() for p in old.iterdir()},before)
            with self.assertRaises(ValueError): prepare(old/'c7.json',state)


if __name__=='__main__':unittest.main()
