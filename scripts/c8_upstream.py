#!/usr/bin/env python3
"""Selected actual upstream WAIT Agent tests, with supplied fake ROS/executor; no runtime runner."""
import argparse
import importlib.util
import os
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, LOCK, SUPPLEMENT_LOCK, verify_pair
import json

AGENT_TESTS = (
    'test_no_optional_imports_adapters_nav2_tf_or_hardware_construction',
    'test_one_second_wait_runs_real_dispatcher_and_preserves_result_contract',
    'test_oversized_missing_malformed_and_nonfinite_durations_are_failed_before_submit',
    'test_every_hardware_step_and_condition_check_if_rejected',
    'test_unknown_payload_params_and_invalid_reason_rejected',
    'test_existing_optional_reason_and_default_workflow_semantics_preserved',
    'test_busy_and_duplicate_correlation_remain_real_pipeline_behavior',
    'test_cancellation_does_not_fabricate_wait_termination',
    'test_malformed_ambiguous_and_oversized_json_uses_existing_failed_error_contract',
    'test_malformed_cancellation_retains_explicit_failure_contract',
    'test_direct_dispatch_cannot_bypass_wait_guard_or_fake_success_on_sleep_failure',
)
EXCLUDED_AGENT_TESTS = {
    'test_every_gateway_allowlisted_operation_except_wait_is_rejected':
        'requires unexported historical robot_gateway/realtime_protocol.py',
    'test_normal_default_still_constructs_original_adapters_and_dispatch_rules':
        'requires unexported normal robot_agent/agent_node.py; outside WAIT closure',
    'test_standard_main_and_test_selection_are_distinct_without_real_ros':
        'requires normal agent_node.py/setup.py and Linux ownership entrypoint',
}


def forbid_runtime(event,args):
    if event in ('socket.__new__','socket.connect','socket.bind','subprocess.Popen','os.system','os.fork','os.posix_spawn'):
        raise RuntimeError('C8_UPSTREAM_RUNTIME_IO_FORBIDDEN')
    if event == 'open' and args and isinstance(args[0],(str,bytes)):
        path=os.fsdecode(args[0])
        if path.startswith(('/dev/','/proc/','/etc/hsmibot','/var/lib/hsmibot')):
            raise RuntimeError('C8_UPSTREAM_PRIVATE_OR_DEVICE_IO_FORBIDDEN')


def run(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT):
    verify_pair(source,supplement)
    sys.dont_write_bytecode=True
    # Copies only the 38 reviewed files into an ephemeral external tree. No source patching,
    # .git, credentials or runtime state. Fixture __file__/ROOT then resolve naturally.
    with tempfile.TemporaryDirectory(prefix='c8-reviewed-upstream-',dir='/private/tmp') as directory:
        staged=Path(directory)
        for root,lock in ((Path(source),LOCK),(Path(supplement),SUPPLEMENT_LOCK)):
            for name in json.loads(lock.read_text())['files']:
                target=staged/name;target.parent.mkdir(parents=True,exist_ok=True)
                shutil.copyfile(root/name,target)
        path=staged/'ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py'
        spec=importlib.util.spec_from_file_location('c8_reviewed_agent_upstream',path)
        module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        cls=module.IsolatedWaitAgentTests
        actual=set(unittest.defaultTestLoader.getTestCaseNames(cls))
        if actual != set(AGENT_TESTS)|set(EXCLUDED_AGENT_TESTS):
            raise RuntimeError('C8_UPSTREAM_TEST_INVENTORY_CHANGED')
        suite=unittest.TestSuite(cls(name) for name in AGENT_TESTS)
        result=unittest.TextTestRunner(verbosity=2).run(suite)
    for name,reason in EXCLUDED_AGENT_TESTS.items():print('UPSTREAM_NOT_SELECTED',name,reason)
    missing=[name for name in ('jsonschema','yaml','paho') if importlib.util.find_spec(name) is None]
    print('GATEWAY_UPSTREAM_NOT_RUN: missing local dependencies='+','.join(missing)
          if missing else 'GATEWAY_UPSTREAM_NOT_RUN: selected runner covers Agent only; use reviewed Gateway test selection')
    print('UPSTREAM_AGENT_SELECTED',result.testsRun,'failures',len(result.failures),'errors',len(result.errors),'skipped',len(result.skipped))
    return 0 if result.wasSuccessful() else 1


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--robot-source',type=Path,default=DEFAULT_SOURCE)
    parser.add_argument('--agent-supplement',type=Path,default=DEFAULT_SUPPLEMENT)
    args=parser.parse_args()
    sys.addaudithook(forbid_runtime)
    try:raise SystemExit(run(args.robot_source,args.agent_supplement))
    except Exception:
        print('NO_GO: reviewed upstream Agent verification failed.',file=sys.stderr)
        raise SystemExit(1)
