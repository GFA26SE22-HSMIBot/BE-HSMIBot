"""Run the real Robot capture step against an isolated Backend; camera bytes are a fixture."""
import json
import sys
from pathlib import Path
from robot_agent.adapters.media_upload import MediaUploader
from robot_agent.models import StepRequest, StepStatus, WorkflowContext
from robot_agent.steps.execute_action import ExecuteActionStep
from robot_mqtt_gateway import full_protocol

origin, robot_id, media_id, directory = sys.argv[1:]
media_id = int(media_id)
path = Path(directory) / "robot-capture.jpg"

class Camera:
    def snapshot(self, **_kwargs):
        data = bytes(range(256)) * 32
        path.write_bytes(data)
        return {"file_path": str(path), "size_bytes": len(data), "width": 640, "height": 480}

uploader = MediaUploader(origin, int(robot_id), "retention-test-key", timeout=10)
result = ExecuteActionStep(Camera(), uploader=uploader).execute(
    StepRequest("step", "EXECUTE_ACTION", "CAPTURE_MEDIA", {"mode": "SNAPSHOT", "media_id": media_id}),
    WorkflowContext("mission"),
)
if result.status != StepStatus.SUCCEEDED or path.exists():
    raise RuntimeError("Robot capture/upload failed or temporary capture survived: " + str(result.error))
wire_output = full_protocol.compact(
    {"action": "CAPTURE_MEDIA", "input": {"mode": "SNAPSHOT", "media_id": media_id}}, result.output
)
print(json.dumps(wire_output))
