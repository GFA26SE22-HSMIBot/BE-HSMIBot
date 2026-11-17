#!/usr/bin/env python3
"""Refuse to run database integration tests against anything but a loopback throwaway database.

The gated PostgreSQL tests read their credentials straight from the environment, and the sixteen
classes behind `PG_AUTH_TEST_URL` fall back to `SUPABASE_DB_USERNAME` / `SUPABASE_DB_PASSWORD` when
their own variables are unset:

    env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres"))

Their JUnit gate is only `matches = ".+"`, so a non-empty URL is enough to start them -- it says
nothing about where that URL points. Two things therefore have to be checked before any test runs,
and neither is implied by the other:

  * every `*_TEST_URL` resolves to a loopback host, the agreed port and the agreed database, so a
    pooler or any other remote host cannot be reached even by accident; and
  * no production database variable exists in the environment at all, so the fallback above has
    nothing to fall back to.

Exits non-zero with the reason on the first problem, so the job fails before it can connect.
"""
import os
import re
import sys

LOOPBACK = ("127.0.0.1", "localhost", "::1", "[::1]")
# Every gate the migration tier needs. `MISSION_MIGRATION_TEST_URL` pins :55440 in its own JUnit
# regex, which is why that is the port the whole tier agrees on.
URL_VARIABLES = ("PG_AUTH_TEST_URL", "ISOLATED_SCHEMA_TEST_URL", "CAPTURE_PG_TEST_URL",
                 "MQTT_MIGRATION_TEST_URL", "ENV_MIGRATION_TEST_URL",
                 "GALLERY_MIGRATION_TEST_URL", "MISSION_MIGRATION_TEST_URL")
JDBC = re.compile(r"^jdbc:postgresql://(?P<host>\[[^]]+\]|[^/:]+)(?::(?P<port>[0-9]+))?/(?P<database>[^?]+)")


def problems(environment, port, databases):
    """Every reason this environment must not run database tests, in reporting order."""
    found = []
    for name in sorted(environment):
        if name.startswith("SUPABASE_"):
            # Never print the value: these are production credentials where they exist at all.
            found.append(name + " is present; the PG_AUTH_* fallback could reach production"
                                " credentials, so this variable must not exist in a test job")
    for name in URL_VARIABLES:
        url = environment.get(name)
        if not url:
            continue  # a gate left closed on purpose; the tests behind it simply stay skipped
        match = JDBC.match(url)
        if not match:
            found.append(name + " is not a jdbc:postgresql:// URL")
            continue
        if match.group("host") not in LOOPBACK:
            found.append(name + " host " + match.group("host") + " is not loopback"
                         + " (allowed: " + ", ".join(LOOPBACK) + ")")
        if match.group("port") != port:
            found.append(name + " port " + str(match.group("port")) + " is not " + port)
        if match.group("database") not in databases:
            found.append(name + " database " + match.group("database") + " is not one of "
                         + ", ".join(databases))
    return found


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    port = argv[0] if argv else "55440"
    # Each gated class pins its own disposable database name in its own assertions, so the tier
    # needs several. They are listed explicitly rather than pattern-matched: an allowlist of exact
    # names cannot be widened by accident.
    databases = tuple(argv[1:]) or ("flyway_full_test",)
    if not any(os.environ.get(name) for name in URL_VARIABLES):
        print("CI_DB_ENV=FAIL reason=no database gate is configured;"
              " the tier would report success while skipping every test", flush=True)
        return 1
    found = problems(os.environ, port, databases)
    for problem in found:
        print("CI_DB_ENV=FAIL reason=" + problem, flush=True)
    if found:
        return 1
    print("CI_DB_ENV=PASS loopback port=" + port + " databases=" + ",".join(databases), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
