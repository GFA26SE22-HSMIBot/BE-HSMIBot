from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from c7_evidence import URI
import c8_runtime as runtime


class RuntimeActivationTest(unittest.TestCase):
    def private(self,path,value):
        path.write_text(json.dumps(value));path.chmod(0o600);return path

    def test_no_approval_or_disabled_config_never_starts_process_or_reads_secrets(self):
        with patch.object(runtime.subprocess,'Popen') as process:
            with self.assertRaisesRegex(ValueError,'EXPLICIT_LIVE_APPROVAL'):
                runtime.activate('run',None,False)
            with tempfile.TemporaryDirectory(dir='/private/tmp') as root:
                cfg=self.private(Path(root)/'config.json',dict(enabled=False))
                with self.assertRaisesRegex(ValueError,'RUNTIME_DISABLED'):
                    runtime.activate('run',cfg,True)
            process.assert_not_called()

    def test_one_launch_release_copies_actual_handoff_tuple_without_executing_robot(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as root:
            root=Path(root);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            cfg=self.private(root/'config.json',dict(enabled=True,stateDirectory=str(state)))
            now=datetime.now(timezone.utc)
            h=dict(schemaVersion=1,robotId='hsmibot',brokerUri='ssl://hsmibot.tailefcec3.ts.net:8883',
                   sessionId='explicit-unit-simulation',commandId=3,workflowRunId=1,stepRunId=2,
                   at=now.isoformat(),expiresAt=(now+timedelta(seconds=120)).isoformat())
            self.private(state/'c8-handoff.json',h)
            with patch.object(runtime.subprocess,'Popen') as process:
                self.assertEqual(runtime.activate('launch',cfg,True),0)
                marker=state/'request-launch.json';value=json.loads(marker.read_text())
                self.assertEqual(value['commandId'],h['commandId']);self.assertEqual(value['sessionId'],h['sessionId'])
                self.assertEqual(value['action'],'LAUNCH_ONCE');self.assertEqual(marker.stat().st_mode & 0o777,0o600)
                with self.assertRaises(FileExistsError):runtime.activate('launch',cfg,True)
                process.assert_not_called()

    def test_expiring_handoff_never_releases_launcher(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as root:
            root=Path(root);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            cfg=self.private(root/'config.json',dict(enabled=True,stateDirectory=str(state)))
            now=datetime.now(timezone.utc)
            self.private(state/'c8-handoff.json',dict(schemaVersion=1,robotId='hsmibot',brokerUri=URI,
                sessionId='explicit-unit-simulation',commandId=3,workflowRunId=1,stepRunId=2,at=now.isoformat(),expiresAt=(now+timedelta(seconds=2)).isoformat()))
            with self.assertRaisesRegex(ValueError,'HANDOFF_EXPIRING'):runtime.activate('launch',cfg,True)
            self.assertFalse((state/'request-launch.json').exists())

    def test_java_child_uses_reviewed_interface_and_sanitized_environment(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as root:
            root=Path(root);state=root/'hsmibot-c8-unit';state.mkdir(mode=0o700)
            cfg=self.private(root/'config.json',dict(enabled=True,stateDirectory=str(state)))
            with patch.object(runtime.subprocess,'Popen') as start,patch.dict(os.environ,{'MQTT_ENABLED':'true','JAVA_TOOL_OPTIONS':'forbidden','DB_PASSWORD':'forbidden'}):
                start.return_value.wait.return_value=2
                self.assertEqual(runtime.activate('run',cfg,True),2)
                args=start.call_args.args[0]
                self.assertEqual(args[-4:],[runtime.MAIN,'run','--live-approved',str(cfg)])
                for name in ('MQTT_ENABLED','JAVA_TOOL_OPTIONS','DB_PASSWORD'):self.assertNotIn(name,start.call_args.kwargs['env'])
                self.assertEqual((root/'hsmibot-c8-unit-run.log').stat().st_mode & 0o777,0o600)

    def test_fingerprint_tracks_runtime_and_compiled_artifacts_without_secret_paths(self):
        baseline=runtime.fingerprint();original=Path.read_bytes
        def changed(path):
            value=original(path)
            return value+b'changed' if path==runtime.ROOT/'scripts/c8_runtime.py' else value
        with patch.object(Path,'read_bytes',changed):self.assertNotEqual(runtime.fingerprint(),baseline)
