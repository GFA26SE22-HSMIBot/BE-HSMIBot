import copy
from datetime import datetime, timedelta, timezone
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from c7_evidence import PREFIX, URI, adapt, atomic, convert, native_ready, ready
from c7_mock_observer import install


def example():
    at = datetime.now(timezone.utc) - timedelta(seconds=3)
    common = dict(schemaVersion=1, robotId='hsmibot', commandId=9007199254740993,
                  workflowRunId=12, stepRunId=13)
    cmd = dict(common, type='COMMAND', stepType='CONDITION', action='WAIT',
               input={'duration_seconds': 1}, expiresAt=(at + timedelta(seconds=120)).isoformat())
    h = dict(common, brokerUri=URI, sessionId='test-session-12345678', at=at.isoformat(),
             expiresAt=cmd['expiresAt'], command=cmd)
    receipt = dict(common, type='COMMAND_ACK', status='RECEIVED')
    result = dict(common, type='STEP_RESULT', status='SUCCEEDED', output={'duration_seconds': 1}, error=None)
    ack = dict(common, type='RESULT_ACK', status='ACCEPTED')
    rows = []

    def emit(event, **fields):
        rows.append(dict(event=event, at=(at + timedelta(milliseconds=len(rows) * 100)).isoformat(), **fields))

    emit('SESSION_CLAIMED', broker='hsmibot.tailefcec3.ts.net', port=8883, topic_prefix='hsmibot/v1', **{k: h[k] for k in ('robotId','commandId','workflowRunId','stepRunId')})
    emit('MQTT_CONNECTED', sessionId=h['sessionId'], connackCode=0)
    emit('MQTT_SUBSCRIBED', **dict(common, sessionId=h['sessionId'], brokerUri=URI, ready=True,
         connected=True, capability='CONDITION/WAIT:1', connackCode=0, connackAt=rows[1]['at'], connection_epoch=1,
         subscriptions=[dict(topic=PREFIX+'commands', qos=1), dict(topic=PREFIX+'result-acks', qos=1)]))
    emit('SUBSCRIPTIONS_READY', broker='hsmibot.tailefcec3.ts.net', port=8883, robotId='hsmibot', commandId=h['commandId'], workflowRunId=h['workflowRunId'], stepRunId=h['stepRunId'], connection_epoch=1, qos=1, subscriptions=[PREFIX+'commands',PREFIX+'result-acks'])
    emit('WIRE_RECEIVED', topic=PREFIX+'commands', qos=1, retain=False, payload=cmd)
    emit('COMMAND_ADMITTED', payload=cmd, fingerprint='observed-fingerprint')
    emit('WIRE_PUBLISH_QUEUED', topic=PREFIX+'command-acks', qos=1, retain=False, payload=receipt)
    emit('PUBLISH_QUEUED', qos=1, retain=False, payload=receipt)
    emit('WAIT_STARTED', commandId=h['commandId'])
    emit('RESULT_CACHED', payload=result, wait_elapsed_seconds=1.025)
    emit('WIRE_PUBLISH_QUEUED', topic=PREFIX+'step-results', qos=1, retain=False, payload=result)
    emit('PUBLISH_QUEUED', qos=1, retain=False, payload=result)
    emit('WIRE_RECEIVED', topic=PREFIX+'result-acks', qos=1, retain=False, payload=ack)
    emit('RESULT_ACK_MATCHED', payload=ack)
    emit('SESSION_END', outcome='GO_RESULT_ACK_ACCEPTED', wait_executions=1, inbound_messages=2)
    emit('MOCK_EXIT', exitCode=0)
    for r in rows[9:]:
        r['at']=(datetime.fromisoformat(r['at'])+timedelta(seconds=1)).isoformat()
    return h, rows


def snapshot(rows):
    return dict(copy.deepcopy(rows[2]),at=rows[3]['at'],sourceEvent=copy.deepcopy(rows[3]),sessionStartedAt=rows[0]['at'])


def raw(rows):
    return ''.join(json.dumps(r, allow_nan=False) + '\n' for r in rows).encode()


class AdapterTest(unittest.TestCase):
    def test_real_payloads_timestamps_elapsed_and_large_integer_ids_preserved(self):
        h, rows = example(); value = convert(h, raw(rows))
        self.assertEqual(value['events'], rows)
        self.assertEqual(value['waitElapsedSeconds'], 1.025)
        self.assertEqual(value['waitElapsedMillis'], 1025)
        self.assertEqual(value['messages'][0]['payload'], h['command'])
        self.assertEqual(value['commandId'], 9007199254740993)

    def test_missing_or_incomplete_log_and_duplicate_json_keys_rejected(self):
        h, rows = example()
        for bad in (b'', raw(rows)[:-1], raw(rows[:-1]), b'{"event":1,"event":2}\n'):
            with self.subTest(bad=bad[:30]), self.assertRaises((ValueError, KeyError)):
                convert(h, bad)

    def test_mismatched_boolean_float_ids_and_wrong_action_rejected(self):
        h, rows = example()
        for value in (True, 12.0, 999):
            bad = copy.deepcopy(rows); bad[4]['payload']['workflowRunId'] = value
            with self.subTest(value=value), self.assertRaises(ValueError): convert(h, raw(bad))
        for duration in (True, 1.0, '1', 2):
            bad = copy.deepcopy(rows); bad[4]['payload']['input']['duration_seconds'] = duration
            with self.subTest(duration=duration), self.assertRaises(ValueError): convert(h, raw(bad))

    def test_claim_is_not_subscription_readiness(self):
        h, rows = example()
        with self.assertRaises(ValueError): ready(h, rows[0], datetime.now(timezone.utc))
        for field, value in [('connackCode', 135), ('subscriptions', []), ('sessionId', 'other')]:
            bad = snapshot(rows); bad[field] = value
            with self.subTest(field=field), self.assertRaises(ValueError): ready(h, bad, datetime.now(timezone.utc))

    def test_exact_robot_4caef9c_event_and_ids_grants_binding(self):
        source=json.loads((Path(__file__).parent/'fixtures/subscriptions-ready-4caef9c.json').read_text())
        h, _=example()
        for key in ('commandId','workflowRunId','stepRunId'): h[key]=source[key]
        h['at']=(datetime.fromisoformat(source['at'])-timedelta(seconds=1)).isoformat()
        native_ready(h,source)
        for key, value in [('commandId',True),('workflowRunId',7002.0),('stepRunId',999),
                           ('qos',0),('qos',True),('connection_epoch',0),
                           ('subscriptions',[PREFIX+'commands']),('event','SESSION_CLAIMED')]:
            bad=copy.deepcopy(source);bad[key]=value
            with self.subTest(key=key,value=value),self.assertRaises(ValueError):native_ready(h,bad)

    def test_callback_snapshot_without_native_event_or_native_after_command_rejected(self):
        h, rows=example()
        with self.assertRaises(ValueError):ready(h,rows[2],datetime.now(timezone.utc))
        with self.assertRaises(ValueError):convert(h,raw(rows[:3]+rows[4:]))
        late=copy.deepcopy(rows);late[3],late[4]=late[4],late[3]
        with self.assertRaises(ValueError):convert(h,raw(late))
        with self.assertRaises(ValueError):convert(h,raw(rows[:4]+[copy.deepcopy(rows[3])]+rows[4:]))

    def test_stale_readiness_wrong_topics_and_denied_suback_rejected(self):
        h, rows = example()
        with self.assertRaises(ValueError): ready(h, snapshot(rows), datetime.now(timezone.utc) + timedelta(seconds=60))
        for field, value in [('topic', PREFIX+'step-results'), ('qos', 128), ('qos', True)]:
            bad = snapshot(rows);bad['subscriptions'][0][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError): ready(h, bad, datetime.now(timezone.utc))

    def test_duplicate_execution_rejected_events_and_missing_ack_rejected(self):
        h, rows = example()
        for event in ('DUPLICATE_COMMAND', 'REJECTED', 'STARTUP_BLOCKED'):
            bad = copy.deepcopy(rows);bad.insert(-1, dict(event=event, at=bad[-2]['at']))
            with self.subTest(event=event), self.assertRaises(ValueError): convert(h, raw(bad))
        bad = copy.deepcopy(rows);bad[14]['wait_executions'] = 2
        with self.assertRaises(ValueError): convert(h, raw(bad))
        with self.assertRaises(ValueError): convert(h, raw(rows[:13] + rows[14:]))

    def test_nonzero_mock_exit_or_missing_exit_cannot_pass_after_an_ack(self):
        h, rows = example()
        for code in (1, 2, 70, False):
            bad=copy.deepcopy(rows);bad[-1]['exitCode']=code
            with self.subTest(code=code), self.assertRaises(ValueError): convert(h, raw(bad))
        with self.assertRaises(ValueError): convert(h, raw(rows[:-1]))

    def test_wrong_wire_flags_payloads_elapsed_or_early_disconnect_rejected(self):
        h, rows = example()
        for i, field, value in [(4,'retain',True),(4,'topic',PREFIX+'step-results'),(6,'qos',0),
                                (9,'wait_elapsed_seconds',0.99),(9,'wait_elapsed_seconds',True),
                                (13,'payload',{})]:
            bad = copy.deepcopy(rows);bad[i][field] = value
            with self.subTest(i=i, field=field), self.assertRaises(ValueError): convert(h, raw(bad))
        bad = copy.deepcopy(rows);bad.insert(3,dict(event='MQTT_DISCONNECTED',at=bad[2]['at']))
        with self.assertRaises(ValueError): convert(h, raw(bad))

    def test_atomic_adapter_refuses_overwrite_and_publishes_nothing_on_failure(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);root.chmod(0o700);h, rows=example()
            hp, source, out = (root/n for n in ('dispatch.json','source.jsonl','out.json'))
            for p, content in [(hp,json.dumps(h).encode()),(source,raw(rows))]:
                p.write_bytes(content);p.chmod(0o600)
            adapt(hp, source, out)
            self.assertEqual(json.loads(out.read_text())['events'], rows)
            with self.assertRaises(FileExistsError): adapt(hp, source, out)
            out.unlink();source.write_bytes(raw(rows[:-1]))
            with self.assertRaises(ValueError): adapt(hp, source, out)
            self.assertFalse(out.exists())
            self.assertEqual(sorted(p.name for p in root.iterdir()), ['dispatch.json','source.jsonl'])


class ObserverTest(unittest.TestCase):
    def setUp(self):
        self.socket_guard=patch('socket.socket', side_effect=AssertionError('offline observer opened a socket'))
        self.socket_guard.start()
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name);self.root.chmod(0o700)
        self.h, self.rows=example();root=self.root

        class Evidence:
            def __init__(self):
                self.file=(root/'events.jsonl').open('w');self.output=lambda _:None

        class Transport:
            def __init__(self):
                self.gate=threading.RLock();self.ready=False;self.connected=False;self.sub_mid=7;self.epoch=0
                self.topics={'COMMAND':PREFIX+'commands','RESULT_ACK':PREFIX+'result-acks',
                             'COMMAND_ACK':PREFIX+'command-acks','STEP_RESULT':PREFIX+'step-results'}
            def on_connect(self,c,u,f,r,p): self.connected=r.value==0;self.ready=False;self.epoch+=1
            def on_subscribe(self,c,u,mid,reasons,p): self.ready=mid==self.sub_mid and [r.value for r in reasons]==[1,1]
            def on_disconnect(self,*args): self.connected=False;self.ready=False
            def on_message(self,*args): pass
            def publish(self,topic,payload): return self.ready

        self.mock=SimpleNamespace(Evidence=Evidence,MqttTransport=Transport,decode=json.loads,validate=lambda v,k:v)
        install(self.mock,self.h,self.root/'ready.json')
        self.evidence=self.mock.Evidence();self.evidence.emit('SESSION_CLAIMED');self.transport=self.mock.MqttTransport()

    def tearDown(self): self.evidence.file.close();self.temp.cleanup();self.socket_guard.stop()
    def connect(self, code=0): self.transport.on_connect(None,None,None,SimpleNamespace(value=code),None)
    def native(self, **changes):
        fields=dict(broker='hsmibot.tailefcec3.ts.net',port=8883,robotId='hsmibot',commandId=self.h['commandId'],workflowRunId=self.h['workflowRunId'],stepRunId=self.h['stepRunId'],connection_epoch=self.transport.epoch,qos=1,subscriptions=[PREFIX+'commands',PREFIX+'result-acks'])
        fields.update(changes);return self.evidence.emit('SUBSCRIPTIONS_READY',**fields)
    def subscribe(self, codes=(1,1), mid=7): self.transport.on_subscribe(None,None,mid,[SimpleNamespace(value=x) for x in codes],None)

    def test_only_real_successful_connack_and_both_subacks_create_ready(self):
        self.assertFalse((self.root/'ready.json').exists());self.connect()
        self.assertFalse(json.loads((self.root/'ready.json').read_text())['ready'])
        self.subscribe();self.assertFalse(json.loads((self.root/'ready.json').read_text())['ready'])
        self.native();value=json.loads((self.root/'ready.json').read_text())
        ready(self.h,value,datetime.now(timezone.utc))
        self.transport.on_disconnect(None,None,None,None,None)
        self.assertFalse(json.loads((self.root/'ready.json').read_text())['ready'])

    def test_native_event_wrong_ids_topics_or_epoch_never_authorizes(self):
        self.connect();self.subscribe()
        for changes in ({'commandId':999},{'workflowRunId':True},{'stepRunId':0},
                        {'connection_epoch':self.transport.epoch+1},{'qos':0},
                        {'subscriptions':[PREFIX+'commands',PREFIX+'step-results']}):
            with self.subTest(changes=changes),self.assertRaises(ValueError):self.native(**changes)
            self.assertFalse(json.loads((self.root/'ready.json').read_text())['ready'])

    def test_failed_connack_denied_suback_and_wrong_mid_never_ready(self):
        for code, qos, mid in [(135,(1,1),7),(0,(1,128),7),(0,(1,1),99)]:
            self.connect(code);self.subscribe(qos,mid)
            self.assertFalse(json.loads((self.root/'ready.json').read_text())['ready'])

    def test_actual_wire_payload_flags_and_local_publish_success_are_recorded(self):
        self.connect();self.subscribe();self.native()
        command=self.h['command']
        self.transport.on_message(None,None,SimpleNamespace(topic=PREFIX+'commands',payload=json.dumps(command).encode(),qos=1,retain=False))
        receipt=self.rows[6]['payload']
        self.assertTrue(self.transport.publish(PREFIX+'command-acks',json.dumps(receipt)))
        rows=[json.loads(line) for line in (self.root/'events.jsonl').read_text().splitlines()]
        self.assertEqual(rows[-2]['payload'],command);self.assertEqual(rows[-2]['qos'],1)
        self.assertEqual(rows[-1]['payload'],receipt);self.assertIs(rows[-1]['retain'],False)

    def test_invalid_inbound_is_diagnostic_only_and_failed_publish_has_no_wire_record(self):
        self.connect();self.subscribe()
        self.transport.on_message(None,None,SimpleNamespace(topic=PREFIX+'commands',payload=b'not-json-secret-marker',qos=1,retain=True))
        text=(self.root/'events.jsonl').read_text()
        self.assertIn('OBSERVATION_REJECTED',text);self.assertNotIn('not-json-secret-marker',text)
        self.transport.ready=False
        self.assertFalse(self.transport.publish(PREFIX+'command-acks',json.dumps(self.rows[6]['payload'])))
        self.assertNotIn('WIRE_PUBLISH_QUEUED',(self.root/'events.jsonl').read_text())


if __name__ == '__main__': unittest.main()
