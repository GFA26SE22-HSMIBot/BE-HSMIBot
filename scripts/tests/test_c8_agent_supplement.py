import ast
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, verify_pair
from c8_upstream import AGENT_TESTS, EXCLUDED_AGENT_TESTS, forbid_runtime


class AgentSupplementTest(unittest.TestCase):
    def test_archive_pair_closes_all_ten_runtime_modules_and_no_other_project_import(self):
        proof=verify_pair()
        self.assertEqual(proof['filesVerified'],38)
        self.assertEqual(proof['missingAgentClosure'],[])
        self.assertEqual(len(proof['agentImportGraph']),10)
        self.assertEqual(proof['agentImportGraph']['robot_agent.wait_only_test_node'],
                         ['robot_agent.isolated_wait','robot_agent.registry','robot_agent.request_pipeline'])
        self.assertEqual(proof['agentImportGraph']['robot_agent.request_pipeline'],['robot_agent.dispatcher','robot_agent.models'])
        self.assertEqual(proof['agentImportGraph']['robot_agent.isolated_wait'],['robot_agent.models','robot_agent.steps.condition'])
        for targets in proof['agentImportGraph'].values():
            self.assertTrue(set(targets)<=set(proof['agentImportGraph']))
        self.assertEqual(set(proof['agentExternalImports'])-set(sys.stdlib_module_names),{'rclpy','std_msgs'})
        self.assertFalse(proof['live_ready'])

    def test_changed_supplement_fails_before_any_agent_import(self):
        original=Path.read_bytes
        def changed(path):
            value=original(path)
            return value+b'\n' if path==DEFAULT_SUPPLEMENT/'ros2_ws/src/robot_agent/robot_agent/models.py' else value
        with patch.object(Path,'read_bytes',changed):
            with self.assertRaisesRegex(ValueError,'C8_SOURCE_HASH_MISMATCH'):
                verify_pair()

    def test_upstream_selection_excludes_only_demonstrated_unavailable_historical_tests(self):
        from c8_source import DEFAULT_LAUNCHER
        path=DEFAULT_LAUNCHER/'ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py'
        tree=ast.parse(path.read_text())
        case=next(n for n in tree.body if isinstance(n,ast.ClassDef) and n.name=='IsolatedWaitAgentTests')
        methods={n.name for n in case.body if isinstance(n,ast.FunctionDef) and n.name.startswith('test_')}
        self.assertEqual(methods,set(AGENT_TESTS)|set(EXCLUDED_AGENT_TESTS))
        self.assertEqual(len(AGENT_TESTS),11)
        for name in ['ros2_ws/src/robot_agent/robot_agent/agent_node.py','ros2_ws/src/robot_agent/setup.py',
                     'ros2_ws/src/robot_gateway/robot_gateway/realtime_protocol.py']:
            self.assertFalse((DEFAULT_SOURCE/name).exists() or (DEFAULT_SUPPLEMENT/name).exists())

    def test_runtime_guard_blocks_network_process_devices_and_private_state(self):
        for event in ['socket.__new__','socket.connect','socket.bind','subprocess.Popen','os.system','os.fork','os.posix_spawn']:
            with self.assertRaisesRegex(RuntimeError,'C8_UPSTREAM_RUNTIME_IO_FORBIDDEN'):forbid_runtime(event,())
        for path in ['/dev/ttyUSB0',b'/dev/i2c-1','/proc/self/stat','/etc/hsmibot-c8/gateway.json','/var/lib/hsmibot-c8/journal']:
            with self.assertRaisesRegex(RuntimeError,'C8_UPSTREAM_PRIVATE_OR_DEVICE_IO_FORBIDDEN'):forbid_runtime('open',(path,))
        forbid_runtime('open',('/private/tmp/c8-reviewed-upstream-fixture/source.py',))
