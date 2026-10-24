"""C7 operator evidence adapter. No sockets, credentials, or MQTT client."""
from datetime import datetime, timezone
from decimal import Decimal
import hashlib
import json
import math
import os
from pathlib import Path
import stat
import tempfile

URI = 'ssl://hsmibot.tailefcec3.ts.net:8883'
PREFIX = 'hsmibot/v1/robots/hsmibot/'
COMMON = ('schemaVersion', 'robotId', 'commandId', 'workflowRunId', 'stepRunId')


def require(ok, code):
    if not ok:
        raise ValueError(code)


def pairs(items):
    out = {}
    for k, v in items:
        require(k not in out, 'DUPLICATE_JSON_KEY')
        out[k] = v
    return out


def decode(raw):
    return json.loads(raw, object_pairs_hook=pairs,
                      parse_constant=lambda _: require(False, 'NONFINITE_JSON'))


def private(path):
    path = Path(path)
    require(path.is_absolute() and not path.is_symlink() and path.is_file(), 'REGULAR_EXTERNAL_FILE_REQUIRED')
    resolved = path.resolve()
    require(not any((p / '.git').exists() for p in resolved.parents), 'EXTERNAL_FILE_REQUIRED')
    info = resolved.stat()
    require(info.st_uid == os.getuid() and stat.S_IMODE(info.st_mode) == 0o600, 'OWNER_ONLY_FILE_REQUIRED')
    return resolved


def instant(value):
    require(isinstance(value, str), 'TIMESTAMP_REQUIRED')
    t = datetime.fromisoformat(value.replace('Z', '+00:00'))
    require(t.utcoffset() is not None and t.utcoffset().total_seconds() == 0, 'UTC_REQUIRED')
    return t


def ids(payload, handoff):
    require(isinstance(payload, dict), 'OBJECT_REQUIRED')
    require(payload.get('robotId') == 'hsmibot', 'ROBOT_MISMATCH')
    for key in ('commandId', 'workflowRunId', 'stepRunId'):
        value = payload.get(key)
        require(type(value) is int and 0 < value <= 9223372036854775807
                and value == handoff.get(key), 'ID_MISMATCH')


def load_handoff(path):
    h = decode(private(path).read_text())
    ids(h, h)
    require(type(h.get('schemaVersion')) is int and h['schemaVersion'] == 1
            and h.get('brokerUri') == URI and isinstance(h.get('sessionId'), str)
            and len(h['sessionId']) >= 16, 'HANDOFF_MISMATCH')
    instant(h['at']); instant(h['expiresAt'])
    return h


def native_ready(h, value):
    """Exact Robot 4caef9c JSONL shape; this is evidence, never an MQTT wire message."""
    require(set(value) == {'event', 'at', 'broker', 'port', 'robotId', 'commandId',
                          'workflowRunId', 'stepRunId', 'connection_epoch', 'qos', 'subscriptions'}, 'NATIVE_READINESS_FIELDS')
    ids(value, h)
    require(value['event'] == 'SUBSCRIPTIONS_READY' and value['broker'] == 'hsmibot.tailefcec3.ts.net'
            and type(value['port']) is int and value['port'] == 8883, 'NATIVE_READINESS_BROKER')
    require(type(value['qos']) is int and value['qos'] == 1
            and type(value['connection_epoch']) is int and value['connection_epoch'] > 0, 'NATIVE_READINESS_GRANTS')
    subs = value['subscriptions']
    require(isinstance(subs, list) and len(subs) == 2 and all(isinstance(s, str) for s in subs)
            and set(subs) == {PREFIX + 'commands', PREFIX + 'result-acks'}, 'NATIVE_READINESS_GRANTS')
    require(instant(value['at']) >= instant(h['at']), 'STALE_READINESS')


def callback_ready(h, value, now):
    ids(value, h)
    require(value.get('ready') is True and value.get('connected') is True
            and value.get('sessionId') == h['sessionId'] and value.get('brokerUri') == URI
            and value.get('capability') == 'CONDITION/WAIT:1', 'MOCK_NOT_READY')
    require(type(value.get('connackCode')) is int and value['connackCode'] == 0, 'CONNACK_REQUIRED')
    connected, subscribed = instant(value['connackAt']), instant(value['at'])
    require(instant(h['at']) <= connected <= subscribed <= now and (now - subscribed).total_seconds() <= 10, 'STALE_READINESS')
    subs = value.get('subscriptions')
    require(isinstance(subs, list) and len(subs) == 2
            and all(type(s.get('qos')) is int and s['qos'] == 1 for s in subs)
            and {s.get('topic') for s in subs} == {PREFIX + 'commands', PREFIX + 'result-acks'}, 'SUBACK_REQUIRED')


def ready(h, value, now):
    callback_ready(h, value, now)
    source = value.get('sourceEvent', {})
    native_ready(h, source)
    require(source['at'] == value['at'] and source['connection_epoch'] == value.get('connection_epoch'), 'NATIVE_CALLBACK_MISMATCH')
    started = instant(value['sessionStartedAt'])
    require(instant(h['at']) <= started <= instant(value['connackAt'])
            and (now - started).total_seconds() < 50, 'SESSION_TOO_CLOSE_TO_TIMEOUT')


def atomic(path, value):
    """Atomic no-clobber publication on the same filesystem; preserve existing evidence."""
    path = Path(path)
    require(path.is_absolute() and path.parent.is_dir()
            and stat.S_IMODE(path.parent.stat().st_mode) == 0o700, 'PRIVATE_OUTPUT_DIRECTORY_REQUIRED')
    require(not any((p / '.git').exists() for p in path.resolve().parents), 'EXTERNAL_FILE_REQUIRED')
    fd, name = tempfile.mkstemp(prefix='.c7-', dir=path.parent)
    try:
        with os.fdopen(fd, 'w') as f:
            json.dump(value, f, allow_nan=False, sort_keys=True)
            f.write('\n'); f.flush(); os.fsync(f.fileno())
        os.link(name, path)  # Atomic and fails if output already exists, including a symlink.
        directory = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(directory)
        finally:
            os.close(directory)
    finally:
        os.unlink(name)


def convert(h, raw):
    require(len(raw) <= 1024 * 1024 and raw.endswith(b'\n'), 'INCOMPLETE_OR_OVERSIZED_JSONL')
    rows = [decode(line) for line in raw.decode('utf-8').splitlines()]
    require(1 <= len(rows) <= 64 and all(isinstance(r, dict) for r in rows), 'INVALID_EVENT_COUNT')
    allowed = {'SESSION_CLAIMED', 'MQTT_CONNECTED', 'MQTT_SUBSCRIBED', 'SUBSCRIPTIONS_READY', 'WIRE_RECEIVED',
               'COMMAND_ADMITTED', 'WIRE_PUBLISH_QUEUED', 'PUBLISH_QUEUED', 'WAIT_STARTED',
               'RESULT_CACHED', 'RESULT_ACK_MATCHED', 'SESSION_END', 'MQTT_DISCONNECTED', 'MOCK_EXIT'}
    require(all(r.get('event') in allowed for r in rows), 'UNEXPECTED_EVENT')
    times = [instant(r['at']) for r in rows]
    require(times == sorted(times) and times[0] >= instant(h['at']), 'EVENT_TIME_ORDER')
    require(rows[0]['event'] == 'SESSION_CLAIMED', 'SESSION_CLAIM_REQUIRED')
    indexes = {}
    for i, r in enumerate(rows):
        key = r['event']
        if key in {'WIRE_RECEIVED', 'WIRE_PUBLISH_QUEUED', 'PUBLISH_QUEUED'}:
            key += ':' + r.get('payload', {}).get('type', '')
        require(key not in indexes, 'DUPLICATE_EVENT')
        indexes[key] = i

    def event(key):
        require(key in indexes, 'MISSING_EVENT')
        return rows[indexes[key]]

    claim = event('SESSION_CLAIMED'); ids(claim, h)
    require(claim.get('broker') == 'hsmibot.tailefcec3.ts.net' and claim.get('port') == 8883
            and claim.get('topic_prefix') == 'hsmibot/v1', 'BROKER_MISMATCH')
    connection = event('MQTT_CONNECTED')
    require(connection.get('sessionId') == h['sessionId'] and type(connection.get('connackCode')) is int
            and connection['connackCode'] == 0, 'CONNACK_REQUIRED')
    subscription = event('MQTT_SUBSCRIBED')
    callback_ready(h, subscription, instant(subscription['at']))
    require(subscription['connackAt'] == connection['at'], 'CONNECTION_EVIDENCE_MISMATCH')
    native = event('SUBSCRIPTIONS_READY'); native_ready(h, native)
    require(native['connection_epoch'] == subscription.get('connection_epoch'), 'NATIVE_CALLBACK_MISMATCH')
    expected = {k: h[k] for k in COMMON}
    command = h['command']
    require(type(command.get('input', {}).get('duration_seconds')) is int
            and command['input'] == {'duration_seconds': 1}
            and command.get('stepType') == 'CONDITION' and command.get('action') == 'WAIT', 'WRONG_ACTION')
    payloads = [command,
                dict(expected, type='COMMAND_ACK', status='RECEIVED'),
                dict(expected, type='STEP_RESULT', status='SUCCEEDED', output={'duration_seconds': 1}, error=None),
                dict(expected, type='RESULT_ACK', status='ACCEPTED')]
    kinds = ['COMMAND', 'COMMAND_ACK', 'STEP_RESULT', 'RESULT_ACK']
    suffixes = ['commands', 'command-acks', 'step-results', 'result-acks']
    messages = []
    for kind, suffix, payload in zip(kinds, suffixes, payloads):
        key = ('WIRE_RECEIVED:' if kind in ('COMMAND', 'RESULT_ACK') else 'WIRE_PUBLISH_QUEUED:') + kind
        r = event(key); ids(r.get('payload'), h)
        require(r['payload'] == payload and type(r['payload'].get('schemaVersion')) is int, 'PAYLOAD_MISMATCH')
        if kind in ('COMMAND', 'STEP_RESULT'):
            number = r['payload'].get('input' if kind == 'COMMAND' else 'output', {}).get('duration_seconds')
            require(type(number) is int and number == 1, 'INTEGER_WAIT_REQUIRED')
        require(r.get('topic') == PREFIX + suffix and type(r.get('qos')) is int
                and r['qos'] == 1 and r.get('retain') is False, 'WIRE_FLAGS_MISMATCH')
        messages.append({k: r[k] for k in ('at', 'topic', 'qos', 'retain', 'payload')})
    require(event('COMMAND_ADMITTED').get('payload') == command, 'COMMAND_MISMATCH')
    cached = event('RESULT_CACHED')
    require(cached.get('payload') == payloads[2], 'CACHED_RESULT_MISMATCH')
    elapsed = cached.get('wait_elapsed_seconds')
    require(type(elapsed) in (int, float) and math.isfinite(elapsed) and 1 <= elapsed <= 120, 'INVALID_ELAPSED_TIME')
    started = event('WAIT_STARTED')
    require(type(started.get('commandId')) is int and started['commandId'] == h['commandId'], 'WAIT_ID_MISMATCH')
    require(instant(cached['at']) < instant(h['expiresAt'])
            and abs((instant(cached['at']) - instant(started['at'])).total_seconds() - elapsed) <= 0.5, 'WAIT_TIMING_MISMATCH')
    require(event('RESULT_ACK_MATCHED').get('payload') == payloads[3], 'MISSING_ACCEPTED_ACK')
    for kind, payload in zip(kinds[1:3], payloads[1:3]):
        r = event('PUBLISH_QUEUED:' + kind)
        require(r.get('payload') == payload and type(r.get('qos')) is int
                and r['qos'] == 1 and r.get('retain') is False, 'PUBLISH_EVIDENCE_MISMATCH')
    end = event('SESSION_END')
    require(end.get('outcome') == 'GO_RESULT_ACK_ACCEPTED' and type(end.get('wait_executions')) is int
            and end['wait_executions'] == 1 and type(end.get('inbound_messages')) is int
            and end['inbound_messages'] == 2, 'SESSION_NOT_SUCCESSFUL')
    exited = event('MOCK_EXIT')
    require(type(exited.get('exitCode')) is int and exited['exitCode'] == 0
            and indexes['MOCK_EXIT'] == len(rows) - 1, 'MOCK_EXIT_NOT_SUCCESSFUL')
    order = ['SESSION_CLAIMED', 'MQTT_CONNECTED', 'MQTT_SUBSCRIBED', 'SUBSCRIPTIONS_READY', 'WIRE_RECEIVED:COMMAND',
             'COMMAND_ADMITTED', 'WIRE_PUBLISH_QUEUED:COMMAND_ACK', 'PUBLISH_QUEUED:COMMAND_ACK',
             'WAIT_STARTED', 'RESULT_CACHED', 'WIRE_PUBLISH_QUEUED:STEP_RESULT',
             'PUBLISH_QUEUED:STEP_RESULT', 'RESULT_ACK_MATCHED', 'SESSION_END', 'MOCK_EXIT']
    require([indexes[k] for k in order] == sorted(indexes[k] for k in order)
            and indexes['RESULT_CACHED'] < indexes['WIRE_RECEIVED:RESULT_ACK'] < indexes['RESULT_ACK_MATCHED'], 'EVENT_ORDER')
    if 'MQTT_DISCONNECTED' in indexes:
        require(indexes['SESSION_END'] < indexes['MQTT_DISCONNECTED'] < indexes['MOCK_EXIT'], 'EARLY_DISCONNECT')
    require(len(rows) == 16 + int('MQTT_DISCONNECTED' in indexes), 'UNEXPECTED_EVENT_COUNT')
    return dict(expected, brokerUri=URI, sessionId=h['sessionId'], executionCount=1,
                waitElapsedMillis=int(Decimal(str(elapsed)) * 1000), waitElapsedSeconds=elapsed,
                messages=messages, events=rows, sourceJsonlSha256=hashlib.sha256(raw).hexdigest())


def adapt(handoff, source, output):
    h = load_handoff(handoff)
    summary = convert(h, private(source).read_bytes())
    atomic(output, summary)
