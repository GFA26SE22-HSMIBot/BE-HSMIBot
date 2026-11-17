"""The guard that keeps database integration tests on a loopback throwaway database.

Two independent dangers, both proven here: a *_TEST_URL that resolves somewhere other than
loopback, and a SUPABASE_* variable that the PG_AUTH_* credential fallback could reach.
"""
import importlib.util
import io
import contextlib
import os
from pathlib import Path
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location(
    "check_ci_database_env", Path(__file__).parents[1] / "check-ci-database-env.py")
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)

GOOD = "jdbc:postgresql://127.0.0.1:55440/flyway_full_test"


def run(environment):
    out = io.StringIO()
    with patch.dict(os.environ, environment, clear=True), contextlib.redirect_stdout(out):
        code = guard.main([])
    return code, out.getvalue()


class LoopbackAllowlistTests(unittest.TestCase):
    def test_a_loopback_throwaway_database_passes(self):
        for host in ("127.0.0.1", "localhost", "[::1]"):
            with self.subTest(host=host):
                url = "jdbc:postgresql://" + host + ":55440/flyway_full_test"
                code, output = run({"PG_AUTH_TEST_URL": url})
                self.assertEqual(code, 0, output)
                self.assertIn("CI_DB_ENV=PASS", output)

    def test_a_remote_host_is_refused_even_though_the_junit_gate_would_accept_it(self):
        """The JUnit gate on sixteen classes is `matches = ".+"`, so it would happily start these
        tests against a production pooler. Non-empty is not the same as safe."""
        for host in ("aws-0-ap-southeast-1.pooler.supabase.com", "db.example.supabase.co",
                     "10.0.0.5", "127.0.0.1.evil.example"):
            with self.subTest(host=host):
                code, output = run({"PG_AUTH_TEST_URL": "jdbc:postgresql://" + host + ":55440/flyway_full_test"})
                self.assertEqual(code, 1)
                self.assertIn("is not loopback", output)

    def test_the_wrong_port_or_database_is_refused(self):
        code, output = run({"PG_AUTH_TEST_URL": "jdbc:postgresql://127.0.0.1:5432/flyway_full_test"})
        self.assertEqual(code, 1)
        self.assertIn("port 5432 is not 55440", output)
        code, output = run({"PG_AUTH_TEST_URL": "jdbc:postgresql://127.0.0.1:55440/postgres"})
        self.assertEqual(code, 1)
        self.assertIn("database postgres is not one of flyway_full_test", output)

    def test_only_the_named_disposable_databases_are_allowed(self):
        """Each gated class pins its own database name, so the tier needs several -- but the list is
        exact names, never a pattern that could widen by accident."""
        out = io.StringIO()
        allowed = ("flyway_full_test", "hsmibot_env_migration_ci")
        with patch.dict(os.environ, {"PG_AUTH_TEST_URL": "jdbc:postgresql://127.0.0.1:55440/hsmibot_env_migration_ci"},
                        clear=True), contextlib.redirect_stdout(out):
            self.assertEqual(guard.main(["55440", *allowed]), 0, out.getvalue())
        out = io.StringIO()
        with patch.dict(os.environ, {"PG_AUTH_TEST_URL": "jdbc:postgresql://127.0.0.1:55440/hsmibot_env_migration_evil"},
                        clear=True), contextlib.redirect_stdout(out):
            self.assertEqual(guard.main(["55440", *allowed]), 1)
        self.assertIn("is not one of", out.getvalue())

    def test_a_url_that_is_not_jdbc_postgresql_is_refused(self):
        for url in ("postgres://127.0.0.1:55440/flyway_full_test", "jdbc:h2:mem:test", "yes"):
            with self.subTest(url=url):
                code, output = run({"PG_AUTH_TEST_URL": url})
                self.assertEqual(code, 1)
                self.assertIn("is not a jdbc:postgresql:// URL", output)

    def test_every_gate_is_checked_not_just_the_first_one(self):
        code, output = run({"PG_AUTH_TEST_URL": GOOD,
                            "MISSION_MIGRATION_TEST_URL": "jdbc:postgresql://db.example.com:55440/flyway_full_test"})
        self.assertEqual(code, 1)
        self.assertIn("MISSION_MIGRATION_TEST_URL host db.example.com is not loopback", output)

    def test_no_gate_configured_fails_rather_than_reporting_a_green_tier(self):
        """A tier that skips every test must not look like a tier that passed."""
        code, output = run({})
        self.assertEqual(code, 1)
        self.assertIn("no database gate is configured", output)


class ProductionCredentialFallbackTests(unittest.TestCase):
    def test_any_supabase_variable_refuses_the_job(self):
        for name in ("SUPABASE_DB_PASSWORD", "SUPABASE_DB_USERNAME", "SUPABASE_URL",
                     "SUPABASE_RUNTIME_DB_URL"):
            with self.subTest(name=name):
                code, output = run({"PG_AUTH_TEST_URL": GOOD, name: "whatever"})
                self.assertEqual(code, 1)
                self.assertIn(name + " is present", output)

    def test_the_refusal_never_prints_the_credential(self):
        secret = "s3cr3t-production-password"
        code, output = run({"PG_AUTH_TEST_URL": GOOD, "SUPABASE_DB_PASSWORD": secret})
        self.assertEqual(code, 1)
        self.assertNotIn(secret, output)

    def test_explicit_test_credentials_are_what_the_tests_are_meant_to_use(self):
        code, output = run({"PG_AUTH_TEST_URL": GOOD, "PG_AUTH_TEST_USERNAME": "postgres",
                            "PG_AUTH_TEST_PASSWORD": "ci-throwaway"})
        self.assertEqual(code, 0, output)


if __name__ == "__main__":
    unittest.main()
