import ast
import hashlib
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from c8_source import DEFAULT_SOURCE, ROOT, agent_requirements, verify


class C8SourceReviewTest(unittest.TestCase):
    def test_minimal_manifest_is_derived_from_verified_staging_command_and_direct_imports(self):
        requirements=agent_requirements()
        manifest=(ROOT/'docs/c8-agent-source-export.txt').read_text().splitlines()
        self.assertEqual(manifest,requirements['missing'])
        self.assertEqual(len(manifest),9)
        self.assertEqual(len(requirements['directImports']),3)
        self.assertTrue(set(requirements['directImports'])<=set(manifest))
        self.assertEqual(len(requirements['declaredStagingClosure']),10)

    def test_upstream_pipeline_test_has_two_demonstrably_missing_test_only_dependencies(self):
        path=DEFAULT_SOURCE/'ros2_ws/src/robot_mqtt_gateway/test/test_c8.py'
        tree=ast.parse(path.read_text())
        self.assertTrue(any(isinstance(n,ast.ImportFrom) and n.module=='helpers' for n in ast.walk(tree)))
        self.assertTrue(any(isinstance(n,ast.Call) and isinstance(n.func,ast.Name) and n.func.id=='load_source'
                            and len(n.args)>1 and isinstance(n.args[1],ast.Constant)
                            and n.args[1].value=='ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py' for n in ast.walk(tree)))
        for name in ['ros2_ws/src/robot_mqtt_gateway/test/helpers.py','ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py']:
            self.assertFalse((DEFAULT_SOURCE/name).exists())

    def test_archive_files_and_backend_schema_match_reviewed_export(self):
        proof=verify()
        self.assertEqual(proof['filesVerified'],27)
        self.assertFalse(proof['live_ready'])
        self.assertEqual(len(proof['missingAgentClosure']),9)

    def test_source_integrity_failure_is_closed_without_executing_export(self):
        original=Path.read_bytes
        def changed(path):
            value=original(path)
            if path.name=='c8-agent.sh': return value+b'\n'
            return value
        with patch.object(Path,'read_bytes',changed):
            with self.assertRaisesRegex(ValueError,'C8_SOURCE_HASH_MISMATCH'):
                verify()

    def test_report_has_no_native_timestamp_or_ack_event_and_preflight_never_grants_go(self):
        module=DEFAULT_SOURCE/'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/__main__.py'
        text=module.read_text();ast.parse(text)
        self.assertIn('node.create_timer(5.0, report)',text)
        self.assertIn("event='ROS_WAIT_RESULT_ACCEPTED'",text)
        self.assertNotIn("event='RESULT_ACK",text)
        self.assertNotIn('sessionId',text)
        status=(DEFAULT_SOURCE/'ops/mqtt/c8_preflight.py').read_text()
        self.assertIn('live_ready=False',status)
        self.assertIn('return 2',status)

    def test_export_review_does_not_substitute_for_missing_agent_import_closure(self):
        node=DEFAULT_SOURCE/'ros2_ws/src/robot_agent/robot_agent/wait_only_test_node.py'
        imports=[n.module for n in ast.walk(ast.parse(node.read_text())) if isinstance(n,ast.ImportFrom)]
        for name in ['robot_agent.isolated_wait','robot_agent.registry','robot_agent.request_pipeline']:
            self.assertIn(name,imports)
            self.assertFalse((DEFAULT_SOURCE/'ros2_ws/src/robot_agent'/Path(*name.split('.'))).with_suffix('.py').exists())

    def test_v38_v39_source_and_historical_readonly_audit_agree_without_connecting_db(self):
        migration=ROOT/'src/main/resources/db/migration'
        self.assertEqual(hashlib.sha256((migration/'V38__gateway_mqtt_transport.sql').read_bytes()).hexdigest(),
                         '8d5821765e43095817fbfb0cf17c7dc511f51faeb5a277628a04d6def737235d')
        self.assertEqual(hashlib.sha256((migration/'V39__seed_core_workflow_flow1.sql').read_bytes()).hexdigest(),
                         '42e31b9a75081038109efc142e0f383918e30ce97248180193788d8a7c573b26')
        audit=(ROOT/'docs/flyway-v34-c41.md').read_text()
        self.assertIn('prepared through V39',audit)
        self.assertIn('V35–V38 are unchanged',audit)
        self.assertIn('V34 Flow 1 seed',audit)
