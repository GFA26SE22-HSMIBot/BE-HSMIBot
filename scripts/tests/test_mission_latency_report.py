import importlib.util
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "mission_latency_report.py"
SPEC = importlib.util.spec_from_file_location("mission_latency_report", SCRIPT)
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


class MissionLatencyReportTest(unittest.TestCase):
    def test_matches_only_committed_start_to_first_publish(self):
        lines = [
            "mission_start_timing missionId=7 source=API outcome=COMMITTED status=RUNNING committedAtEpochMs=1000 totalMs=42 routeMs=9",
            "mission_start_timing missionId=8 source=API outcome=REJECTED elapsedMs=6",
            "mission_outbox_timing missionId=7 firstCommandId=9 attempt=1 publishedAtEpochMs=1012",
            "mission_outbox_timing missionId=7 firstCommandId=9 attempt=2 publishedAtEpochMs=6020",
            "mission_outbox_timing missionId=8 firstCommandId=10 attempt=1 publishedAtEpochMs=1020",
        ]
        result = module.report(lines)
        self.assertEqual(result["committed_missions"], 1)
        self.assertEqual(result["totalMs"]["p95_ms"], 42)
        self.assertEqual(result["routeMs"]["p50_ms"], 9)
        self.assertEqual(result["commit_to_local_publish_enqueue_ms"]["p95_ms"], 12)
        self.assertEqual(result["matched_first_publications"], 1)


if __name__ == "__main__":
    unittest.main()
