import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import c8_fixture as fixture


class FixturePreparationTest(unittest.TestCase):
    def file(self, path, value):
        path.write_text(json.dumps(value));path.chmod(0o600);return path

    def inputs(self, root):
        self.file(root/'login.json', {'email':'offline@example.test','password':'offline-password'})
        self.file(root/'fixture.json', {'ownerAccountId':7})
        return self.file(root/'provision.json', {'stateDirectory':str(root),'loginFile':str(root/'login.json')})

    def test_apply_without_approval_never_reads_inputs_or_starts_java(self):
        with patch.object(fixture.subprocess,'run') as process:
            with self.assertRaisesRegex(ValueError,'STAGING_WRITE_APPROVAL'):
                fixture.provision('apply',None)
            process.assert_not_called()

    def test_prepare_creates_private_inputs_without_database_or_token(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as directory:
            root=Path(directory);state=root/'fixture';state.mkdir(mode=0o700)
            db=self.file(root/'db.properties',{})
            with patch('builtins.input',return_value='offline@example.test'),patch.object(fixture.getpass,'getpass',return_value='offline-password'),patch.object(fixture.subprocess,'run') as process:
                fixture.prepare(state,db)
                self.assertEqual(set(p.name for p in state.iterdir()),{'login.json','provision.json'})
                self.assertEqual((state/'login.json').stat().st_mode & 0o777,0o600)
                process.assert_not_called()

    def test_normal_login_and_owner_get_are_required_before_private_token_save(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as directory:
            root=Path(directory);cfg=self.inputs(root)
            with patch.object(fixture.urllib.request,'build_opener') as build:
                client=build.return_value
                replies=[io.BytesIO(b'{"data":{"accessToken":"offline-http-response"}}'),io.BytesIO(b'{"data":{"accountId":7}}')]
                client.open.side_effect=replies
                fixture.token(cfg,'http://127.0.0.1:18088',root/'token')
                self.assertEqual((root/'token').read_text(),'offline-http-response')
                self.assertEqual((root/'token').stat().st_mode & 0o777,0o600)
                requests=[call.args[0] for call in client.open.call_args_list]
                self.assertTrue(requests[0].full_url.endswith('/api/auth/login'))
                self.assertEqual(requests[0].get_header('X-client-type'),'mobile')
                self.assertTrue(requests[1].full_url.endswith('/api/accounts/me'))

    def test_wrong_owner_or_unsafe_url_cannot_save_a_token(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as directory:
            root=Path(directory);cfg=self.inputs(root)
            with patch.object(fixture.urllib.request,'build_opener') as build:
                with self.assertRaisesRegex(ValueError,'SECURE_OR_LOOPBACK'):
                    fixture.token(cfg,'http://example.test',root/'token')
                build.assert_not_called()
                build.return_value.open.side_effect=[io.BytesIO(b'{"data":{"accessToken":"offline"}}'),io.BytesIO(b'{"data":{"accountId":8}}')]
                with self.assertRaisesRegex(ValueError,'OWNER_MISMATCH'):
                    fixture.token(cfg,'http://127.0.0.1:18088',root/'token')
                self.assertFalse((root/'token').exists())

    def test_private_output_cannot_overwrite_or_follow_symlink_and_redirect_is_refused(self):
        with tempfile.TemporaryDirectory(dir='/private/tmp') as directory:
            root=Path(directory);fixture.save_new(root/'original','original')
            with self.assertRaises(FileExistsError):fixture.save_new(root/'original','changed')
            (root/'link').symlink_to(root/'original')
            with self.assertRaises(FileExistsError):fixture.save_new(root/'link','changed')
            self.assertEqual((root/'original').read_text(),'original')
            with self.assertRaisesRegex(ValueError,'REDIRECT_REFUSED'):fixture.NoRedirect().redirect_request()
