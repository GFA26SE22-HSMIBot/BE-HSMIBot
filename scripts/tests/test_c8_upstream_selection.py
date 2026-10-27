import ast
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from c8_source import DEFAULT_SOURCE, DEFAULT_OBSERVATION, DEFAULT_LAUNCHER
from c8_upstream import DEPENDENCIES, GATEWAY_EXCLUSIONS, GATEWAY_MODULES, dependency_status


class UpstreamSelectionTest(unittest.TestCase):
    def test_missing_or_wrong_dependency_version_cannot_satisfy_pinned_gate(self):
        with patch('c8_upstream.importlib.metadata.version',side_effect=lambda name:DEPENDENCIES[name]):
            self.assertTrue(all(row['ok'] for row in dependency_status().values()))
        with patch('c8_upstream.importlib.metadata.version',return_value='wrong'):
            self.assertFalse(any(row['ok'] for row in dependency_status().values()))
        from importlib.metadata import PackageNotFoundError
        with patch('c8_upstream.importlib.metadata.version',side_effect=PackageNotFoundError):
            self.assertFalse(any(row['ok'] for row in dependency_status().values()))

    def test_mac_selection_covers_exported_gateway_suites_and_names_every_exclusion(self):
        inventory=set()
        for name in GATEWAY_MODULES:
            relative=Path('ros2_ws/src/robot_mqtt_gateway/test')/(name+'.py')
            path=DEFAULT_LAUNCHER/relative
            if not path.exists():path=DEFAULT_OBSERVATION/relative
            if not path.exists():path=DEFAULT_SOURCE/relative
            tree=ast.parse(path.read_text())
            for cls in tree.body:
                if isinstance(cls,ast.ClassDef):
                    inventory.update(f'{name}.{cls.name}.{n.name}' for n in cls.body
                                     if isinstance(n,ast.FunctionDef) and n.name.startswith('test_'))
        self.assertEqual(len(inventory),119)
        self.assertEqual(len(GATEWAY_EXCLUSIONS),6)
        self.assertTrue(set(GATEWAY_EXCLUSIONS)<=inventory)
        self.assertEqual(len(inventory-set(GATEWAY_EXCLUSIONS)),113)
        self.assertIn('test_transport',GATEWAY_MODULES)
        self.assertIn('test_c8_observation',GATEWAY_MODULES)
        self.assertIn('test_c8_run',GATEWAY_MODULES)
        self.assertIn('test_c8.C8Tests.test_actual_wait_pipeline_full_ack_lifecycle_and_lossless_id_mapping',
                      inventory-set(GATEWAY_EXCLUSIONS))
