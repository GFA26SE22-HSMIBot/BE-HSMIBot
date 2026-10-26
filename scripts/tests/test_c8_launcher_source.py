import ast
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from c8_source import DEFAULT_LAUNCHER, LAUNCHER_LOCK, verify_launcher


class LauncherSourceTest(unittest.TestCase):
    def test_reviewed_four_file_overlay_is_pinned_without_claiming_an_absent_archive(self):
        proof = verify_launcher()
        self.assertEqual(proof['launcherCommit'], '2cb10262faff7060747d91398a734ca988cba530')
        self.assertEqual((proof['filesVerified'], proof['effectiveFiles']), (50, 43))
        self.assertFalse(proof['live_ready'])
        lock = json.loads(LAUNCHER_LOCK.read_text())
        self.assertIsNone(lock['archiveSha256'])
        self.assertEqual(len(lock['files']), 4)

    def test_changed_launcher_source_fails_before_import_or_execution(self):
        original = Path.read_bytes
        def changed(path):
            value = original(path)
            return value + b'\n' if path == DEFAULT_LAUNCHER/'ops/mqtt/c8_run.py' else value
        with patch.object(Path, 'read_bytes', changed):
            with self.assertRaisesRegex(ValueError, 'C8_SOURCE_HASH_MISMATCH'):
                verify_launcher()

    def test_actual_launcher_cli_and_collector_use_explicit_raw_frame_paths(self):
        tree = ast.parse((DEFAULT_LAUNCHER/'ops/mqtt/c8_run.py').read_text())
        functions = {n.name: n for n in tree.body if isinstance(n, ast.FunctionDef)}
        self.assertEqual([a.arg for a in functions['collect'].args.args],
                         ['directory', 'command_path', 'result_path', 'ack_path', 'journal_path', 'namespace'])
        text = ast.unparse(functions['main'])
        for flag in ('--live-approved', '--ros-container', '--gateway-container', '--ids', '--evidence-dir'):
            self.assertIn(flag, text)
        for name in ('backend-command', 'backend-result', 'backend-ack', 'journal-inspection'):
            self.assertIn(name, text)
        result = ast.unparse(functions['collect'])
        self.assertIn('backend_database_success_verified=False', result)
        self.assertIn('c8_live_go=False', result)
