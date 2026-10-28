#!/usr/bin/env python3
"""Test-only observer for Pi 4caef9c Mock. Reuses its one existing C5 client.

Copy this file and c7_evidence.py outside Git on Pi. Importing performs no I/O.
Only explicit main() starts the Mock; offline tests use injected fake transports.
"""
import argparse
from datetime import datetime, timezone
import importlib.util
import json
import os
from pathlib import Path
import threading
from contextlib import nullcontext
from c7_evidence import PREFIX, URI, atomic, ids, load_handoff, native_ready, private, require


def install(mock, handoff, readiness):
    evidence = []
    transports = []
    original_evidence, original_transport = mock.Evidence, mock.MqttTransport

    def report(value):
        # Replacing this observer's own readiness snapshot is atomic; a disconnect retracts ready.
        temporary = readiness.with_name('.' + readiness.name + '.next')
        require(not temporary.exists(), 'UNFINISHED_READINESS_WRITE')
        atomic(temporary, value)
        os.replace(temporary, readiness)

    class Evidence(original_evidence):
        def __init__(self, *args, **kwargs):
            self.observation_lock = threading.RLock()
            self.session_started_at = None
            super().__init__(*args, **kwargs)
            evidence.append(self)

        def emit(self, event, **fields):
            native = event == 'SUBSCRIPTIONS_READY'
            require(not native or len(transports) == 1, 'NATIVE_TRANSPORT_REQUIRED')
            # Same lock order as the C5 callbacks and Mock.run: transport gate, then evidence.
            with (transports[0].gate if native else nullcontext()), self.observation_lock:
                value = dict(event=event, at=datetime.now(timezone.utc).isoformat(), **fields)
                if native:
                    native_ready(handoff, value)
                    t = transports[0]
                    require(t.connected and t.ready and t.epoch == value['connection_epoch']
                            and t.subscription is not None
                            and t.subscription['connection_epoch'] == t.epoch, 'NATIVE_CALLBACK_MISMATCH')
                line = json.dumps(value, sort_keys=True, allow_nan=False)
                self.file.write(line + '\n'); self.file.flush(); os.fsync(self.file.fileno())
                self.output(line)
                if event == 'SESSION_CLAIMED':
                    self.session_started_at = value['at']
                if native:
                    require(self.session_started_at is not None, 'SESSION_CLAIM_REQUIRED')
                    report(dict(t.subscription, at=value['at'], sessionStartedAt=self.session_started_at, sourceEvent=value))
                return value

    class Transport(original_transport):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, **kwargs)
            self.subscription = None
            transports.append(self)

        def emit(self, event, **fields):
            return evidence[0].emit(event, **fields)

        def on_connect(self, client, userdata, flags, reason, properties):
            with self.gate:
                self.connection_at = None
                self.subscription = None
                super().on_connect(client, userdata, flags, reason, properties)
                record = self.emit('MQTT_CONNECTED', sessionId=handoff['sessionId'], connackCode=reason.value)
                if self.connected and reason.value == 0:
                    self.connection_at = record['at']
                report(dict(ready=False, sessionId=handoff['sessionId'], at=record['at']))

        def on_subscribe(self, client, userdata, mid, reasons, properties):
            with self.gate:
                super().on_subscribe(client, userdata, mid, reasons, properties)
                if not self.ready or not self.connected or not self.connection_at:
                    self.emit('SUBACK_REJECTED'); report(dict(ready=False)); return
                value = {key: handoff[key] for key in ('robotId', 'commandId', 'workflowRunId', 'stepRunId', 'sessionId')}
                value.update(ready=True, connected=True, brokerUri=URI, capability='CONDITION/WAIT:1', connection_epoch=self.epoch,
                             connackCode=0, connackAt=self.connection_at,
                             subscriptions=[{'topic': self.topics['COMMAND'], 'qos': reasons[0].value},
                                            {'topic': self.topics['RESULT_ACK'], 'qos': reasons[1].value}])
                record = self.emit('MQTT_SUBSCRIBED', **value)
                self.subscription = {key: value for key, value in record.items() if key != 'event'}
                # Authorization waits for the Robot's own durable SUBSCRIPTIONS_READY event.

        def on_disconnect(self, *args):
            with self.gate:
                super().on_disconnect(*args)
                r = self.emit('MQTT_DISCONNECTED', sessionId=handoff['sessionId'])
                report(dict(ready=False, sessionId=handoff['sessionId'], at=r['at']))

        def on_message(self, client, userdata, msg):
            with self.gate:
                try:
                    kind = next(k for k in ('COMMAND', 'RESULT_ACK') if self.topics[k] == msg.topic)
                    value = mock.validate(mock.decode(bytes(msg.payload)), kind)
                    ids(value, handoff)
                    require(type(msg.qos) is int and msg.qos == 1 and msg.retain is False, 'WIRE_FLAGS')
                    self.emit('WIRE_RECEIVED', topic=msg.topic, qos=msg.qos, retain=msg.retain, payload=value)
                except Exception:
                    self.emit('OBSERVATION_REJECTED')  # Do not log rejected raw payloads.
                super().on_message(client, userdata, msg)

        def publish(self, topic, payload):
            result = super().publish(topic, payload)
            if result:
                kind = next(k for k in ('COMMAND_ACK', 'STEP_RESULT') if self.topics[k] == topic)
                value = mock.validate(mock.decode(payload), kind); ids(value, handoff)
                self.emit('WIRE_PUBLISH_QUEUED', topic=topic, qos=1, retain=False, payload=value)
            return result

    mock.Evidence, mock.MqttTransport = Evidence, Transport


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--mock-script', required=True)
    p.add_argument('--handoff', required=True)
    p.add_argument('--readiness-file', required=True)
    p.add_argument('--ca-file', required=True)
    p.add_argument('--password-file', required=True)
    p.add_argument('--state-dir', required=True)
    p.add_argument('--backend-ready', action='store_true', required=True)
    args = p.parse_args()
    h = load_handoff(args.handoff)
    readiness = Path(args.readiness_file)
    require(readiness.is_absolute() and not readiness.exists() and not readiness.is_symlink(), 'STALE_READINESS')
    spec = importlib.util.spec_from_file_location('c7_pi_mock', args.mock_script)
    mock = importlib.util.module_from_spec(spec); spec.loader.exec_module(mock)
    install(mock, h, readiness)
    code = mock.main(['--command-id', str(h['commandId']), '--workflow-run-id', str(h['workflowRunId']),
                      '--step-run-id', str(h['stepRunId']), '--ca-file', args.ca_file,
                      '--password-file', args.password_file, '--state-dir', args.state_dir,
                      '--timeout-seconds', '60', '--backend-ready'])
    # main has returned after transport cleanup and Evidence.close; preserve its actual exit status.
    journal = private(Path(args.state_dir).expanduser() / ('command-' + str(h['commandId']) + '.jsonl'))
    with journal.open('a') as f:
        json.dump(dict(event='MOCK_EXIT', at=datetime.now(timezone.utc).isoformat(), exitCode=code), f)
        f.write('\n'); f.flush(); os.fsync(f.fileno())
    return code


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except Exception:
        print('NO_GO_OBSERVER_FAILURE_REVIEW_STATE')
        raise SystemExit(70)
