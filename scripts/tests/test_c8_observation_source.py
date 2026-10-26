import ast
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from c8_source import DEFAULT_OBSERVATION, OBSERVATION_LOCK, verify_all


class ObservationSourceTest(unittest.TestCase):
    def test_latest_eight_files_are_pinned_and_supersede_only_verified_five_paths(self):
        proof=verify_all()
        self.assertEqual(proof['observationCommit'],'3785029b1d63d8b1bbbddebf7e98803b89bdae22')
        self.assertEqual(proof['observationArchiveSha256'],'4803f74764475e4641eb9a45f74a2659c5f5a17595ae4bcda85e8b3d7b19df7c')
        self.assertEqual((proof['filesVerified'],proof['effectiveFiles']),(46,41))
        self.assertEqual(len(proof['supersededFiles']),5)
        self.assertIn('ops/mqtt/c8_agent_owner.py',proof['supersededFiles'])
        self.assertEqual(len(json.loads(OBSERVATION_LOCK.read_text())['files']),8)
        self.assertFalse(proof['live_ready'])

    def test_changed_observation_fails_before_any_upstream_import(self):
        original=Path.read_bytes
        def changed(path):
            value=original(path)
            return value+b'\n' if path==DEFAULT_OBSERVATION/'ops/mqtt/c8_observe.py' else value
        with patch.object(Path,'read_bytes',changed):
            with self.assertRaisesRegex(ValueError,'C8_SOURCE_HASH_MISMATCH'):verify_all()

    def test_new_source_exposes_exact_reviewed_cli_options_and_post_stop_ack_contract(self):
        source=(DEFAULT_OBSERVATION/'ops/mqtt/c8_observe.py').read_text()
        tree=ast.parse(source)
        options={n.args[0].value for n in ast.walk(tree) if isinstance(n,ast.Call)
                 and isinstance(n.func,ast.Attribute) and n.func.attr=='add_argument'
                 and n.args and isinstance(n.args[0],ast.Constant)}
        self.assertEqual(options,{'action','--directory','--ids','--instance','--namespace','--metadata-file','--container-id','--started-at'})
        main=(DEFAULT_OBSERVATION/'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/__main__.py').read_text()
        self.assertIn("snapshot.write(**fields)",main)
        self.assertIn("authority_valid=authority.permits()",main)
        self.assertIn("clock_consistent=engine.clock_consistent()",main)
        observation=(DEFAULT_OBSERVATION/'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/observation.py').read_text()
        self.assertIn('?mode=ro&immutable=1',observation)
        self.assertIn('WAL_PRESENT_REQUIRES_REVIEW',observation)
        self.assertIn('live_execution_verified=False',observation)
