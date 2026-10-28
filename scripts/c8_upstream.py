#!/usr/bin/env python3
"""Reviewed upstream Gateway and WAIT Agent tests under an offline I/O guard; no live runner."""
import argparse
import importlib.util
import importlib.metadata
import os
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

from c8_source import DEFAULT_SOURCE, DEFAULT_SUPPLEMENT, DEFAULT_OBSERVATION, DEFAULT_LAUNCHER, LOCK, SUPPLEMENT_LOCK, OBSERVATION_LOCK, LAUNCHER_LOCK, verify_launcher, launcher_source_path
import json

DEPENDENCIES={'jsonschema':'4.19.2','PyYAML':'6.0.2','paho-mqtt':'2.1.0'}
# These upstream tests cannot run unchanged under this Mac/offline guard. Never add Linux API stubs.
GATEWAY_EXCLUSIONS={
    'test_c8.C8Tests.test_agent_down_signals_only_verified_pidfd_and_status_never_signals': 'Linux pidfd APIs absent on Mac',
    'test_c8.C8Tests.test_agent_duplicate_lock_precedes_ros_init_and_sigterm_closes_worker': 'fixed Agent owner path and real /proc; needs reviewed isolated Linux fixture environment',
    'test_c8_observation.ObservationTests.test_ready_snapshot_binds_freshness_process_scope_and_instance': 'Linux pidfd APIs absent on Mac',
    'test_c8_observation.ObservationTests.test_owned_exit_observation_waits_for_same_pidfd_without_signaling': 'Linux pidfd APIs absent on Mac',
    'test_c8_observation.ObservationTests.test_owner_change_missing_pidfd_poll_error_and_timeout_never_prove_exit': 'Linux pidfd APIs absent on Mac',
    'test_c8_observation.ObservationTests.test_gateway_snapshot_lifecycle_and_cleanup_preserve_original_failure': 'actual /proc process metadata unavailable on Mac and blocked by offline guard',
}
GATEWAY_MODULES=('test_protocol','test_engine','test_config_and_ros','test_transport','test_c8','test_c8_observation','test_c8_run')


def dependency_status():
    result={}
    for name,expected in DEPENDENCIES.items():
        try:actual=importlib.metadata.version(name)
        except importlib.metadata.PackageNotFoundError:actual=None
        result[name]=dict(expected=expected,actual=actual,ok=actual==expected)
    return result


def gateway_selection(staged):
    sys.path[:0]=[str(staged/'ros2_ws/src/robot_mqtt_gateway'),str(staged/'ros2_ws/src/robot_mqtt_gateway/test')]
    suite=unittest.TestSuite();excluded={}
    for name in GATEWAY_MODULES:
        module=importlib.import_module(name)
        for cls in vars(module).values():
            if not isinstance(cls,type) or not issubclass(cls,unittest.TestCase) or cls.__module__!=name:continue
            for method in unittest.defaultTestLoader.getTestCaseNames(cls):
                key=f'{name}.{cls.__name__}.{method}'
                if key in GATEWAY_EXCLUSIONS:excluded[key]=GATEWAY_EXCLUSIONS[key]
                else:suite.addTest(cls(method))
    # Missing deployment templates are not synthesized; all five tests remain unselected.
    return suite,excluded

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
    'test_idle_wait_is_bounded_and_sigterm_drains_and_destroys_node':
        'requires Linux /proc and the real isolated Agent lock; run unchanged on Pi, not with Mac API stubs',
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


def run(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT,observation=DEFAULT_OBSERVATION,require_gateway=False,launcher=DEFAULT_LAUNCHER):
    verify_launcher(source,supplement,observation,launcher)
    sys.dont_write_bytecode=True
    dependencies=dependency_status();gateway_result=None
    # Newest reviewed layer wins in this temporary tree; no .git/credentials/runtime state.
    # Fixture __file__/ROOT resolve naturally without modifying the source exports.
    with tempfile.TemporaryDirectory(prefix='c8-reviewed-upstream-',dir='/private/tmp') as directory:
        staged=Path(directory)
        for root,lock in ((Path(source),LOCK),(Path(supplement),SUPPLEMENT_LOCK),(Path(observation),OBSERVATION_LOCK),(Path(launcher),LAUNCHER_LOCK)):
            for name in json.loads(lock.read_text())['files']:
                target=staged/name;target.parent.mkdir(parents=True,exist_ok=True)
                origin = launcher_source_path(root,name) if lock == LAUNCHER_LOCK else root/name
                shutil.copyfile(origin,target)
        # Upstream schema-compatibility test uses the actual Backend contract as its reference.
        # verify_all already requires these bytes equal the pinned Robot packaged schema.
        reference=staged/'docs/contracts/mqtt-v1/mqtt-v1.schema.json'
        reference.parent.mkdir(parents=True)
        shutil.copyfile(Path(__file__).resolve().parents[1]/'docs/mqtt-v1.schema.json',reference)
        path=staged/'ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py'
        spec=importlib.util.spec_from_file_location('c8_reviewed_agent_upstream',path)
        module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        cls=module.IsolatedWaitAgentTests
        actual=set(unittest.defaultTestLoader.getTestCaseNames(cls))
        if actual != set(AGENT_TESTS)|set(EXCLUDED_AGENT_TESTS):
            raise RuntimeError('C8_UPSTREAM_TEST_INVENTORY_CHANGED')
        suite=unittest.TestSuite(cls(name) for name in AGENT_TESTS)
        result=unittest.TextTestRunner(verbosity=2).run(suite)
        if all(value['ok'] for value in dependencies.values()):
            # Journal fixtures require canonical temp paths (Mac /tmp resolves to /private/tmp).
            tempfile.tempdir='/private/tmp'
            gateway,excluded=gateway_selection(staged)
            gateway_result=unittest.TextTestRunner(verbosity=2).run(gateway)
            print('UPSTREAM_GATEWAY_SELECTED',gateway_result.testsRun,'failures',len(gateway_result.failures),
                  'errors',len(gateway_result.errors),'skipped',len(gateway_result.skipped))
            for name,reason in excluded.items():print('GATEWAY_NOT_SELECTED',name,reason)
            if not gateway_result.wasSuccessful():return 1
    for name,reason in EXCLUDED_AGENT_TESTS.items():print('UPSTREAM_NOT_SELECTED',name,reason)
    print('GATEWAY_DEPENDENCIES',json.dumps(dependencies,sort_keys=True))
    if gateway_result is None:print('GATEWAY_UPSTREAM_NOT_RUN: exact pinned dependencies unavailable')
    print('GATEWAY_NOT_SELECTED: five test_deployment tests (six deployment templates not exported); test_journal.py not exported')
    print('UPSTREAM_AGENT_SELECTED',result.testsRun,'failures',len(result.failures),'errors',len(result.errors),'skipped',len(result.skipped))
    if not result.wasSuccessful():return 1
    if require_gateway:
        print('NO_GO: full Gateway regression incomplete (Linux/owner-path tests and missing deployment source)')
        return 2
    return 0


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--robot-source',type=Path,default=DEFAULT_SOURCE)
    parser.add_argument('--agent-supplement',type=Path,default=DEFAULT_SUPPLEMENT)
    parser.add_argument('--observation-source',type=Path,default=DEFAULT_OBSERVATION)
    parser.add_argument('--launcher-source',type=Path,default=DEFAULT_LAUNCHER)
    parser.add_argument('--require-gateway',action='store_true',help='Exit 2 if full Gateway verification remains blocked')
    args=parser.parse_args()
    sys.addaudithook(forbid_runtime)
    try:raise SystemExit(run(args.robot_source,args.agent_supplement,args.observation_source,args.require_gateway,args.launcher_source))
    except Exception:
        print('NO_GO: reviewed upstream verification failed.',file=sys.stderr)
        raise SystemExit(1)
