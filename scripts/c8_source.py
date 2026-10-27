"""Read-only review of the pinned, non-sensitive Robot source export. Never import/execute it."""
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import sys
import tarfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_SOURCE = Path(os.environ.get('C8_ROBOT_SOURCE', ROOT.parent / 'C8-robot-source-handoff' / 'source'))
DEFAULT_SUPPLEMENT = Path(os.environ.get('C8_AGENT_SUPPLEMENT', ROOT.parent / 'C8-robot-source-handoff' / 'agent-supplement-source'))
DEFAULT_OBSERVATION = Path(os.environ.get('C8_OBSERVATION_SOURCE', ROOT.parent / 'C8-robot-source-handoff' / 'observation-source'))
DEFAULT_LAUNCHER = Path(os.environ.get('C8_LAUNCHER_SOURCE', ROOT.parent / 'C8-robot-source-handoff' / 'launcher-source'))
LOCK = ROOT / 'docs/c8-robot-source-lock.json'
SUPPLEMENT_LOCK = ROOT / 'docs/c8-agent-supplement-lock.json'
OBSERVATION_LOCK = ROOT / 'docs/c8-observation-source-lock.json'
LAUNCHER_LOCK = ROOT / 'docs/c8-launcher-source-lock.json'
AGENT = 'ros2_ws/src/robot_agent/robot_agent/'


def require(value, code):
    if not value:
        raise ValueError(code)


def agent_requirements(source=DEFAULT_SOURCE):
    """Derive the allowlist from the pinned runbook, not guessed import edges in absent modules."""
    source = Path(source)
    lines = (source / 'ops/mqtt/C8-WAIT-GATEWAY.md').read_text().splitlines()
    commands = [shlex.split(line.strip()) for line in lines
                if line.strip().startswith('git archive --format=tar HEAD:ros2_ws/src/robot_agent ')]
    require(len(commands) == 1, 'C8_AGENT_STAGING_COMMAND_REQUIRED')
    command = commands[0]
    paths = command[4:command.index('|')]
    require(len(paths) == len(set(paths)) and all(p.startswith('robot_agent/') and p.endswith('.py')
            and '..' not in Path(p).parts for p in paths), 'C8_AGENT_ALLOWLIST_INVALID')
    staged = ['ros2_ws/src/robot_agent/' + p for p in paths]
    node = source / AGENT / 'wait_only_test_node.py'
    imports = sorted({'ros2_ws/src/robot_agent/' + n.module.replace('.', '/') + '.py'
                      for n in ast.walk(ast.parse(node.read_text()))
                      if isinstance(n, ast.ImportFrom) and n.module and n.module.startswith('robot_agent.')})
    require(set(imports) <= set(staged), 'C8_AGENT_DIRECT_IMPORT_NOT_STAGED')
    missing = [p for p in staged if not (source / p).is_file()]
    return dict(missing=missing, directImports=imports, declaredStagingClosure=staged)


def _verify_export(source,lock_path,archive_name,extra_source=None):
    roots = [Path(source)] + ([] if extra_source is None else [Path(extra_source)])
    files = {}
    for root in roots:
        require(not root.is_symlink() and root.is_dir(), 'C8_SOURCE_DIRECTORY_REQUIRED')
        root = root.resolve()
        require(not root.is_relative_to(ROOT), 'C8_SOURCE_MUST_REMAIN_EXTERNAL')
        entries = list(root.rglob('*'))
        require(not any(p.is_symlink() for p in entries), 'C8_SOURCE_SYMLINK')
        layer = {str(p.relative_to(root)): p for p in entries if p.is_file()}
        require(not set(files).intersection(layer), 'C8_SOURCE_DUPLICATE_FILE')
        files.update(layer)
    source = roots[0].resolve()
    lock = json.loads(lock_path.read_text())
    require(set(files) == set(lock['files']), 'C8_SOURCE_INVENTORY_CHANGED')
    for name, path in files.items():
        require(path.stat().st_size <= 300000, 'C8_SOURCE_SIZE_LIMIT')
        require(hashlib.sha256(path.read_bytes()).hexdigest() == lock['files'][name], 'C8_SOURCE_HASH_MISMATCH')
        content = path.read_text()
        # Report fixed codes only; never expose matched content. Source export only, no private paths.
        for pattern in (r'-----BEGIN [A-Z ]*PRIVATE KEY-----',
                        r'eyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}',
                        r'(?:postgres(?:ql)?|mqtts?|https?)://[^\s/:]+:[^\s/@]+@'):
            require(not re.search(pattern, content), 'C8_SOURCE_SENSITIVE_CONTENT')
        if name.endswith('.py'):
            tree = ast.parse(content)
            for node in ast.walk(tree):
                if isinstance(node, ast.Assign) and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
                    for target in node.targets:
                        sensitive = isinstance(target, ast.Name) and re.search(r'(?i)(password|secret|token|private_key)$', target.id)
                        require(not sensitive or not node.value.value, 'C8_SOURCE_SENSITIVE_LITERAL_REVIEW')
    if archive_name is None:
        require(lock['archiveSha256'] is None,'C8_SOURCE_ARCHIVE_PROVENANCE')
        return lock,files
    archive = source.parent / archive_name
    require(archive.is_file() and not archive.is_symlink(), 'C8_SOURCE_ARCHIVE_REQUIRED')
    require(hashlib.sha256(archive.read_bytes()).hexdigest() == lock['archiveSha256'], 'C8_ARCHIVE_HASH_MISMATCH')
    archived = set()
    with tarfile.open(archive) as bundle:
        for entry in bundle.getmembers():
            require(not Path(entry.name).is_absolute() and '..' not in Path(entry.name).parts, 'C8_ARCHIVE_UNSAFE_PATH')
            if entry.isdir():
                continue
            require(entry.isfile() and entry.name in files and entry.name not in archived, 'C8_ARCHIVE_UNSAFE_MEMBER')
            archived.add(entry.name)
            require(hashlib.sha256(bundle.extractfile(entry).read()).hexdigest() == lock['files'][entry.name], 'C8_ARCHIVE_SOURCE_MISMATCH')
    require(archived == set(files), 'C8_ARCHIVE_INVENTORY_MISMATCH')
    return lock,files


def verify(source=DEFAULT_SOURCE):
    source = Path(source)
    lock,files = _verify_export(source,LOCK,'hsmibot-c8-source-d4bb6548.tar.gz')
    schema = 'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/schema/mqtt-v1.schema.json'
    require(files[schema].read_bytes() == (ROOT / 'docs/mqtt-v1.schema.json').read_bytes(), 'C8_MQTT_SCHEMA_MISMATCH')
    missing = agent_requirements(source)['missing']
    return dict(commit=lock['commit'], archiveSha256=lock['archiveSha256'], filesVerified=len(files),
                missingAgentClosure=missing, live_ready=False)


def verify_pair(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT):
    original=verify(source)
    lock,extra=_verify_export(supplement,SUPPLEMENT_LOCK,'hsmibot-c8-agent-supplement-d4bb6548.tar.gz')
    require(lock['commit']==original['commit'],'C8_SOURCE_COMMIT_MISMATCH')
    expected=set((ROOT/'docs/c8-agent-source-export.txt').read_text().splitlines())|{
        'ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py','ros2_ws/src/robot_mqtt_gateway/test/helpers.py'}
    require(set(extra)==expected,'C8_AGENT_SUPPLEMENT_INVENTORY')
    files={name:Path(source)/name for name in json.loads(LOCK.read_text())['files']}
    require(not set(extra)&set(files),'C8_SOURCE_OVERLAP')
    files.update(extra)
    modules={}
    prefix='ros2_ws/src/robot_agent/'
    for name,path in files.items():
        if name.startswith(AGENT) and name.endswith('.py'):
            module=name[len(prefix):-3].replace('/','.')
            if module.endswith('.__init__'):module=module[:-9]
            modules[module]=path
    pending=['robot_agent.wait_only_test_node'];visited=set();edges={};externals=set()
    while pending:
        module=pending.pop()
        if module in visited:continue
        require(module in modules,'C8_AGENT_IMPORT_MISSING')
        visited.add(module);tree=ast.parse(modules[module].read_text());imports=set()
        for n in ast.walk(tree):
            if isinstance(n,ast.ImportFrom):
                require(n.level==0 and n.module is not None,'C8_AGENT_RELATIVE_IMPORT_REVIEW')
                imports.add(n.module)
            elif isinstance(n,ast.Import):imports.update(a.name for a in n.names)
            elif isinstance(n,ast.Call):
                require(not (isinstance(n.func,ast.Name) and n.func.id in ('exec','eval','__import__')),'C8_AGENT_DYNAMIC_IMPORT_REVIEW')
        internal=sorted(name for name in imports if name=='robot_agent' or name.startswith('robot_agent.'))
        for name in imports:
            if name not in internal:
                root=name.split('.')[0];externals.add(root)
                require(root in sys.stdlib_module_names or root in ('rclpy','std_msgs'),'C8_AGENT_EXTERNAL_IMPORT_REVIEW')
        edges[module]=internal
        pending.extend(internal)
        parts=module.split('.')
        pending.extend('.'.join(parts[:i]) for i in range(1,len(parts)))
    require(visited==set(modules),'C8_AGENT_UNREVIEWED_STAGING_MODULE')
    return dict(commit=original['commit'],filesVerified=original['filesVerified']+len(extra),
                archiveSha256=original['archiveSha256'],supplementArchiveSha256=lock['archiveSha256'],
                missingAgentClosure=[],agentImportGraph=edges,agentExternalImports=sorted(externals),live_ready=False)


def verify_all(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT,observation=DEFAULT_OBSERVATION):
    proof=verify_pair(source,supplement)
    lock,files=_verify_export(observation,OBSERVATION_LOCK,'hsmibot-c8-observation-3785029.tar.gz')
    require(lock['baseCommit']==proof['commit'],'C8_OBSERVATION_BASE_MISMATCH')
    base=set(json.loads(LOCK.read_text())['files'])|set(json.loads(SUPPLEMENT_LOCK.read_text())['files'])
    superseded=sorted(base&set(files))
    require(superseded==sorted(('ops/mqtt/C8-WAIT-GATEWAY.md','ops/mqtt/compose.c8.yaml',
        'ops/mqtt/c8_agent_owner.py','ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/__main__.py',
        'ros2_ws/src/robot_mqtt_gateway/test/test_c8.py')),'C8_OBSERVATION_OVERLAY_MISMATCH')
    return dict(proof,observationCommit=lock['commit'],observationArchiveSha256=lock['archiveSha256'],
                filesVerified=proof['filesVerified']+len(files),effectiveFiles=len(base|set(files)),
                supersededFiles=superseded)


LAUNCHER_SUPPORT_FILES = {
    'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/__main__.py',
    'docker/robot-mqtt-gateway.Dockerfile',
    'docker/robot-mqtt-gateway.Dockerfile.dockerignore',
}


def launcher_source_path(launcher,name):
    root = Path(str(launcher)+'-offline-support') if name in LAUNCHER_SUPPORT_FILES else Path(launcher)
    return root/name


def verify_launcher(source=DEFAULT_SOURCE,supplement=DEFAULT_SUPPLEMENT,observation=DEFAULT_OBSERVATION,launcher=DEFAULT_LAUNCHER):
    proof=verify_all(source,supplement,observation)
    support = Path(str(launcher)+'-offline-support')
    lock,files=_verify_export(launcher,LAUNCHER_LOCK,None,extra_source=support)
    require(lock['supportGitArchiveCommit']==lock['commit'],'C8_SUPPORT_COMMIT_MISMATCH')
    require({str(p.relative_to(support)) for p in support.rglob('*') if p.is_file()}==LAUNCHER_SUPPORT_FILES,
            'C8_SUPPORT_INVENTORY')
    require(lock['baseObservationCommit']==proof['observationCommit'],'C8_LAUNCHER_BASE_MISMATCH')
    require(set(files)=={'ops/mqtt/c8_run.py','ops/mqtt/c8_agent_owner.py','ops/mqtt/C8-WAIT-GATEWAY.md',
                        'ops/mqtt/entrypoint.sh',
                        'ros2_ws/src/robot_agent/robot_agent/wait_only_test_node.py',
                        'ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py',
                        'ros2_ws/src/robot_mqtt_gateway/test/test_c8.py',
                        'ros2_ws/src/robot_mqtt_gateway/test/test_c8_run.py',
                        'ros2_ws/src/robot_mqtt_gateway/test/test_entrypoint.py'}|LAUNCHER_SUPPORT_FILES,'C8_LAUNCHER_INVENTORY')
    base=set().union(*(json.loads(p.read_text())['files'] for p in (LOCK,SUPPLEMENT_LOCK,OBSERVATION_LOCK)))
    return dict(proof,launcherCommit=lock['commit'],filesVerified=proof['filesVerified']+len(files),
                effectiveFiles=len(base|set(files)),live_ready=False)
