import importlib.util
import io
import os
import sys
from pathlib import Path
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "c8.py"
sys.path.insert(0,str(SCRIPT.parent))
spec = importlib.util.spec_from_file_location("c8", SCRIPT)
c8 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(c8)


class C8InterlockTest(unittest.TestCase):
    def test_export_list_prints_only_the_verified_nine_source_paths_without_launch(self):
        with patch.object(c8.subprocess,"run") as launch, patch('sys.stdout',new_callable=io.StringIO) as output:
            self.assertEqual(c8.main(['export-list']),0)
            self.assertEqual(output.getvalue().splitlines(),(c8.ROOT/'docs/c8-agent-source-export.txt').read_text().splitlines())
            launch.assert_not_called()

    def test_all_runtime_operations_refuse_without_starting_any_process(self):
        for mode in ("check", "run", "cancel", "fenced"):
            with patch.object(c8.subprocess, "run") as launch:
                self.assertEqual(c8.main([mode]), 2)
                launch.assert_not_called()

    def test_offline_is_network_offline_and_does_not_inherit_staging_overrides(self):
        with patch.dict(os.environ, {"DB_URL": "forbidden", "MQTT_ENABLED": "true",
                                    "MAVEN_OPTS": "forbidden", "JAVA_TOOL_OPTIONS": "forbidden"}):
            with patch.object(c8.subprocess, "run") as launch, patch('c8_runtime.stamp') as stamp:
                c8.offline()
                self.assertEqual(launch.call_count, 3)
                stamp.assert_called_once_with()
                for call in launch.call_args_list:
                    self.assertTrue(call.kwargs["check"])
                    for key in ("DB_URL", "MQTT_ENABLED", "MAVEN_OPTS", "JAVA_TOOL_OPTIONS"):
                        self.assertNotIn(key, call.kwargs["env"])
                upstream = launch.call_args_list[1].args[0]
                self.assertIn('scripts/c8_upstream.py',upstream)
                self.assertIn('--agent-supplement',upstream)
                maven = launch.call_args_list[2].args[0]
                self.assertIn("-o", maven)
                self.assertIn("-Dspring.config.import=", maven)
                self.assertFalse(any("Postgres" in arg or "Tls" in arg for arg in maven))
                self.assertNotIn("MqttIntegrationTest", c8.JAVA_TESTS.split(","))
                self.assertNotIn("MqttRestartTest", c8.JAVA_TESTS.split(","))

    def test_offline_failure_does_not_continue_to_later_checks(self):
        with patch.object(c8.subprocess, "run", side_effect=RuntimeError("offline failure")) as launch, patch('c8_runtime.stamp') as stamp:
            with self.assertRaises(RuntimeError):
                c8.offline()
            self.assertEqual(launch.call_count, 1)
            stamp.assert_not_called()
