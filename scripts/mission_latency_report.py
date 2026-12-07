#!/usr/bin/env python3
"""Summarize Mission startup timing logs without querying a live Robot or database."""

import argparse
import json
import math
import re
from pathlib import Path


FIELDS = re.compile(r"([A-Za-z][A-Za-z0-9]*)=([^\s]+)")
METRICS = ("totalMs", "routeMs", "entryToHouseMs", "houseToRobotMs",
           "robotToMissionMs", "missionToValidationMs", "routeToPreparedMs",
           "preparedToCommitMs")


def fields(line, event):
    marker = event + " "
    offset = line.find(marker)
    return dict(FIELDS.findall(line[offset + len(marker):])) if offset >= 0 else None


def summary(values):
    ordered = sorted(values)
    if not ordered:
        return {"count": 0}
    return {"count": len(ordered), "p50_ms": ordered[math.ceil(0.50 * len(ordered)) - 1],
            "p95_ms": ordered[math.ceil(0.95 * len(ordered)) - 1], "max_ms": ordered[-1]}


def report(lines):
    starts = {}
    first_publish = {}
    for line in lines:
        start = fields(line, "mission_start_timing")
        if start and start.get("outcome") == "COMMITTED" and start.get("missionId"):
            starts[start["missionId"]] = start
        publish = fields(line, "mission_outbox_timing")
        if publish and publish.get("attempt") == "1" and publish.get("missionId"):
            mission_id = publish["missionId"]
            if mission_id not in first_publish or int(publish["publishedAtEpochMs"]) < int(first_publish[mission_id]["publishedAtEpochMs"]):
                first_publish[mission_id] = publish
    result = {metric: summary([int(row[metric]) for row in starts.values()
                               if row.get(metric, "-1").lstrip("-").isdigit() and int(row.get(metric, "-1")) >= 0])
              for metric in METRICS}
    intervals = []
    for mission_id, start in starts.items():
        publish = first_publish.get(mission_id)
        if publish and start.get("committedAtEpochMs"):
            delta = int(publish["publishedAtEpochMs"]) - int(start["committedAtEpochMs"])
            if delta >= 0:
                intervals.append(delta)
    result["commit_to_local_publish_enqueue_ms"] = summary(intervals)
    result["committed_missions"] = len(starts)
    result["matched_first_publications"] = len(intervals)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="Backend application log")
    args = parser.parse_args()
    with args.log.open(encoding="utf-8", errors="replace") as stream:
        print(json.dumps(report(stream), indent=2))


if __name__ == "__main__":
    main()
