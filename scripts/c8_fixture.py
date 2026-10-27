#!/usr/bin/env python3
"""Prepare/review a staging-only C8 fixture. No services are started; apply requires explicit approval."""
import argparse
import getpass
import json
import os
from pathlib import Path
import subprocess
import urllib.request
import urllib.parse
import uuid
from c7_evidence import private, decode, require

ROOT = Path(__file__).resolve().parents[1]


def save_new(path, value):
    path = Path(path)
    require(path.is_absolute() and path.parent.resolve() == path.parent, 'C8_EXTERNAL_PRIVATE_PATH_REQUIRED')
    require(not any((p/'.git').exists() for p in (path.parent, *path.parent.parents)), 'C8_EXTERNAL_PRIVATE_PATH_REQUIRED')
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), 'w') as stream:
        stream.write(value); stream.flush(); os.fsync(stream.fileno())


def prepare(directory, db_properties):
    directory = Path(directory)
    require(directory.is_absolute() and directory.resolve() == directory and not directory.is_symlink(), 'C8_PRIVATE_DIRECTORY_REQUIRED')
    require(directory.stat().st_uid == os.getuid() and directory.stat().st_mode & 0o077 == 0 and not any(directory.iterdir()), 'C8_EMPTY_PRIVATE_DIRECTORY_REQUIRED')
    private(db_properties)  # metadata only; never read/print DB credentials here
    email = input('Existing verified staging USER email (not logged): ').strip().lower()
    password = getpass.getpass('Existing password (hidden): ')
    require(email and password, 'C8_EXISTING_LOGIN_REQUIRED')
    save_new(directory/'login.json', json.dumps(dict(email=email, password=password))+'\n')
    save_new(directory/'provision.json', json.dumps(dict(stateDirectory=str(directory), dbProperties=str(Path(db_properties)),
        loginFile=str(directory/'login.json'), scope=str(uuid.uuid4())))+'\n')
    print('C8_FIXTURE_INPUTS_PREPARED: no DB connection or writes; review plan before approving apply')


def provision(mode, config, approved=False):
    require(mode in ('plan', 'apply'), 'C8_FIXTURE_MODE')
    require(mode != 'apply' or approved, 'C8_STAGING_WRITE_APPROVAL_REQUIRED')
    config = private(config)
    classpath = str(ROOT/'target/test-classes')+os.pathsep+str(ROOT/'target/classes')+os.pathsep+(ROOT/'target/c7-classpath.txt').read_text().strip()
    args = ['java', '-Duser.timezone=UTC', '-cp', classpath, 'com.hsmibot.c7.C8StagingFixture', mode, str(config)]
    if approved: args.append('--approve-staging-writes')
    env = {k:v for k,v in os.environ.items() if k in ('PATH','HOME','JAVA_HOME','LANG','LC_ALL','TMPDIR')}
    return subprocess.run(args, cwd=ROOT, env=env, check=False).returncode


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise ValueError('C8_AUTH_REDIRECT_REFUSED')


def token(config, base_url, destination):
    destination = Path(destination)
    require(destination.is_absolute() and destination.parent.resolve() == destination.parent
            and not destination.exists() and not destination.is_symlink(), 'C8_FRESH_TOKEN_DESTINATION_REQUIRED')
    require(not any((p/'.git').exists() for p in (destination.parent, *destination.parent.parents)), 'C8_EXTERNAL_PRIVATE_PATH_REQUIRED')
    cfg = decode(private(config).read_text())
    fixture = decode(private(Path(cfg['stateDirectory'])/'fixture.json').read_text())
    raw = private(cfg['loginFile']).read_bytes()
    url = urllib.parse.urlsplit(base_url)
    require(url.scheme == 'https' or (url.scheme == 'http' and url.hostname in ('127.0.0.1','localhost','::1')), 'C8_AUTH_SECURE_OR_LOOPBACK_REQUIRED')
    require(url.hostname and not url.username and not url.password and url.path in ('','/') and not url.query and not url.fragment, 'C8_AUTH_BASE_URL_REQUIRED')
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    request = urllib.request.Request(base_url.rstrip('/')+'/api/auth/login', data=raw, headers={'Content-Type':'application/json','X-Client-Type':'mobile'}, method='POST')
    with client.open(request, timeout=5) as response:
        value = json.load(response)['data']['accessToken']
    require(isinstance(value,str) and value and '\n' not in value, 'C8_NORMAL_LOGIN_TOKEN_REQUIRED')
    request = urllib.request.Request(base_url.rstrip('/')+'/api/accounts/me', headers={'Authorization':'Bearer '+value})
    with client.open(request, timeout=5) as response:
        require(json.load(response)['data']['accountId'] == fixture['ownerAccountId'], 'C8_AUTHENTICATED_OWNER_MISMATCH')
    save_new(destination, value)
    print('C8_NORMAL_LOGIN_TOKEN_SAVED: owner matched; token not printed; no workflow created')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='mode', required=True)
    prep = sub.add_parser('prepare'); prep.add_argument('--directory', type=Path, required=True); prep.add_argument('--db-properties', type=Path, required=True)
    for mode in ('plan','apply'):
        parser = sub.add_parser(mode); parser.add_argument('--config', type=Path, required=True)
        if mode == 'apply': parser.add_argument('--approve-staging-writes', action='store_true')
    auth = sub.add_parser('token'); auth.add_argument('--config', type=Path, required=True); auth.add_argument('--base-url', required=True); auth.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if a.mode == 'prepare': prepare(a.directory,a.db_properties); return 0
    if a.mode == 'token': token(a.config,a.base_url,a.output); return 0
    return provision(a.mode,a.config,getattr(a,'approve_staging_writes',False))


if __name__ == '__main__':
    try: raise SystemExit(main())
    except (Exception, KeyboardInterrupt):
        print('C8_FIXTURE_PREP_BLOCKED: check private inputs/normal authentication; no secret response printed; preserve scope and any receipt', file=__import__('sys').stderr)
        raise SystemExit(2)
