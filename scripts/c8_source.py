"""Read-only review of the pinned, non-sensitive Robot source export. Never import/execute it."""
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import tarfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_SOURCE = Path(os.environ.get('C8_ROBOT_SOURCE', ROOT.parent / 'C8-robot-source-handoff' / 'source'))
LOCK = ROOT / 'docs/c8-robot-source-lock.json'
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


def verify(source=DEFAULT_SOURCE):
    source = Path(source)
    require(not source.is_symlink() and source.is_dir(), 'C8_SOURCE_DIRECTORY_REQUIRED')
    source = source.resolve()
    require(not source.is_relative_to(ROOT), 'C8_SOURCE_MUST_REMAIN_EXTERNAL')
    lock = json.loads(LOCK.read_text())
    entries = list(source.rglob('*'))
    require(not any(p.is_symlink() for p in entries), 'C8_SOURCE_SYMLINK')
    files = {str(p.relative_to(source)): p for p in entries if p.is_file()}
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
    archive = source.parent / 'hsmibot-c8-source-d4bb6548.tar.gz'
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
    schema = 'ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/schema/mqtt-v1.schema.json'
    require(files[schema].read_bytes() == (ROOT / 'docs/mqtt-v1.schema.json').read_bytes(), 'C8_MQTT_SCHEMA_MISMATCH')
    missing = agent_requirements(source)['missing']
    return dict(commit=lock['commit'], archiveSha256=lock['archiveSha256'], filesVerified=len(files),
                missingAgentClosure=missing, live_ready=False)
