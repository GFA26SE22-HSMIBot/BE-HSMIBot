"""Disposable PostgreSQL probe for a serialized admission/ownership boundary.

This is a protocol primitive test, not an application migration or proof that
the Backend's writers or configured runtime role use the boundary.
"""

from __future__ import annotations

import argparse
import queue
import re
import subprocess
import sys
import threading
import time
import uuid
from dataclasses import dataclass


IDENTIFIER = re.compile(r"[a-z][a-z0-9_]{0,62}\Z")
CONTAINER_PREFIXES = ("g1-", "hsmibot-g1-")
TIMEOUT_SECONDS = 15


@dataclass
class PsqlSession:
    process: subprocess.Popen[str]
    lines: queue.Queue[str | None]


def psql_args(container: str, database: str, user: str, app_name: str | None = None) -> list[str]:
    args = ["docker", "exec", "-i"]
    if app_name:
        args.extend(["-e", f"PGAPPNAME={app_name}"])
    args.extend(
        [
            container,
            "psql",
            "-X",
            "-qAt",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            user,
            "-d",
            database,
        ]
    )
    return args


def run_sql(
    container: str,
    database: str,
    user: str,
    sql: str,
    app_name: str | None = None,
    expect_success: bool = True,
) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(
        psql_args(container, database, user, app_name) + ["-c", sql],
        capture_output=True,
        text=True,
        timeout=TIMEOUT_SECONDS,
        check=False,
    )
    if expect_success and result.returncode:
        raise RuntimeError(result.stderr.strip() or "psql command failed")
    if not expect_success and result.returncode == 0:
        raise RuntimeError("expected SQL statement to be denied, but it succeeded")
    return result


def start_session(container: str, database: str, app_name: str) -> PsqlSession:
    process = subprocess.Popen(
        psql_args(container, database, "postgres", app_name),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )
    if process.stdout is None:
        process.terminate()
        raise RuntimeError("psql session stdout is unavailable")
    lines: queue.Queue[str | None] = queue.Queue()

    def collect() -> None:
        for line in process.stdout:
            lines.put(line)
        lines.put(None)

    threading.Thread(target=collect, daemon=True).start()
    return PsqlSession(process, lines)


def send(session: PsqlSession, sql: str) -> None:
    process = session.process
    if process.stdin is None:
        raise RuntimeError("psql session stdin is unavailable")
    process.stdin.write(sql + "\n")
    process.stdin.flush()


def wait_for(session: PsqlSession, marker: str, timeout: int = TIMEOUT_SECONDS) -> str:
    lines: list[str] = []
    deadline = time.monotonic() + timeout
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError(f"timed out waiting for {marker}; output={''.join(lines)}")
        try:
            line = session.lines.get(timeout=remaining)
        except queue.Empty as error:
            raise RuntimeError(f"timed out waiting for {marker}; output={''.join(lines)}") from error
        if line is None:
            raise RuntimeError(f"psql exited before {marker}; output={''.join(lines)}")
        lines.append(line)
        if marker in line:
            return "".join(lines)


def close_session(session: PsqlSession) -> None:
    process = session.process
    if process.stdin is not None and not process.stdin.closed:
        process.stdin.close()
    try:
        process.wait(timeout=TIMEOUT_SECONDS)
    except subprocess.TimeoutExpired:
        process.terminate()
        process.wait(timeout=TIMEOUT_SECONDS)


def setup_sql(schema: str, guard: str, backend: str, writer: str, lock_a: int, lock_b: int) -> str:
    return f"""
CREATE ROLE {guard} NOLOGIN;
CREATE ROLE {backend} NOLOGIN;
CREATE ROLE {writer} NOLOGIN;
CREATE SCHEMA {schema} AUTHORIZATION {guard};
SET ROLE {guard};
CREATE TABLE {schema}.media(id bigint PRIMARY KEY, owner_id bigint NOT NULL);
CREATE TABLE {schema}.operation(
    id bigserial PRIMARY KEY,
    media_id bigint NOT NULL REFERENCES {schema}.media(id),
    state text NOT NULL
);
INSERT INTO {schema}.media VALUES (1, 10);
-- Independent synthetic House fixtures use a House-keyed boundary and do not
-- prove the original single-boundary admit/change_owner functions are scoped.
CREATE TABLE {schema}.house_fixture(id int PRIMARY KEY, value int NOT NULL);
INSERT INTO {schema}.house_fixture VALUES (1,10),(2,20);
CREATE VIEW {schema}.house_fixture_view AS SELECT id,value FROM {schema}.house_fixture;
CREATE FUNCTION {schema}.change_house_fixture(p_house int,p_value int)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $function$
BEGIN
    PERFORM pg_catalog.pg_advisory_xact_lock({lock_a},p_house);
    UPDATE {schema}.house_fixture SET value=p_value WHERE id=p_house;
    IF NOT FOUND THEN RAISE EXCEPTION 'house missing'; END IF;
END $function$;
CREATE FUNCTION {schema}.admit(p_media bigint, p_expected_owner bigint)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
DECLARE v_owner bigint;
BEGIN
    PERFORM pg_advisory_xact_lock({lock_a}, {lock_b});
    SELECT owner_id INTO v_owner FROM {schema}.media WHERE id = p_media FOR UPDATE;
    IF NOT FOUND OR v_owner IS DISTINCT FROM p_expected_owner THEN
        RAISE EXCEPTION 'owner changed; rediscover' USING ERRCODE = '40001';
    END IF;
    IF EXISTS (
        SELECT 1 FROM {schema}.operation
        WHERE media_id = p_media AND state IN ('RECEIVING', 'PREPARED', 'CONFLICT')
    ) THEN
        RAISE EXCEPTION 'unresolved media operation';
    END IF;
    INSERT INTO {schema}.operation(media_id, state) VALUES (p_media, 'RECEIVING');
END
$function$;
CREATE FUNCTION {schema}.change_owner(p_media bigint, p_new_owner bigint)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
BEGIN
    PERFORM pg_advisory_xact_lock({lock_a}, {lock_b});
    PERFORM 1 FROM {schema}.media WHERE id = p_media FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'media not found'; END IF;
    IF EXISTS (
        SELECT 1 FROM {schema}.operation
        WHERE media_id = p_media AND state IN ('RECEIVING', 'PREPARED', 'CONFLICT')
    ) THEN
        RAISE EXCEPTION 'ownership change blocked by unresolved operation';
    END IF;
    UPDATE {schema}.media SET owner_id = p_new_owner WHERE id = p_media;
END
$function$;
RESET ROLE;
REVOKE ALL ON SCHEMA {schema} FROM PUBLIC;
REVOKE ALL ON ALL TABLES IN SCHEMA {schema} FROM PUBLIC, {backend}, {writer};
REVOKE ALL ON ALL SEQUENCES IN SCHEMA {schema} FROM PUBLIC, {backend}, {writer};
REVOKE ALL ON FUNCTION {schema}.admit(bigint, bigint) FROM PUBLIC;
REVOKE ALL ON FUNCTION {schema}.change_owner(bigint, bigint) FROM PUBLIC;
REVOKE ALL ON FUNCTION {schema}.change_house_fixture(int, int) FROM PUBLIC;
GRANT USAGE ON SCHEMA {schema} TO {backend}, {writer};
GRANT EXECUTE ON FUNCTION {schema}.admit(bigint, bigint) TO {backend};
GRANT EXECUTE ON FUNCTION {schema}.change_owner(bigint, bigint) TO {writer};
GRANT EXECUTE ON FUNCTION {schema}.change_house_fixture(int, int) TO {writer};
"""


def run_probe(container: str, database: str) -> None:
    version = run_sql(container, database, "postgres", "SHOW server_version_num").stdout.strip()
    if not version.startswith("16"):
        raise RuntimeError(f"expected PostgreSQL 16, got server_version_num={version}")

    suffix = uuid.uuid4().hex[:12]
    schema = f"g1_probe_{suffix}"
    guard = f"g1_guard_{suffix}"
    backend = f"g1_backend_{suffix}"
    writer_role = f"g1_writer_{suffix}"
    lock_a = int(suffix[:8], 16) % 2_000_000_000
    lock_b = int(suffix[4:12], 16) % 2_000_000_000
    app_base = f"g1_probe_{suffix}"
    sessions: list[PsqlSession] = []

    try:
        run_sql(
            container,
            database,
            "postgres",
            setup_sql(schema, guard, backend, writer_role, lock_a, lock_b),
        )

        writer = start_session(container, database, f"{app_base}_writer_hold")
        sessions.append(writer)
        send(
            writer,
            f"SET ROLE {writer_role}; BEGIN; "
            f"SELECT {schema}.change_owner(1, 20); "
            f"SELECT pg_sleep(5); SELECT 'WRITER_HELD';",
        )
        wait_for(writer, "WRITER_HELD")

        admission = start_session(container, database, f"{app_base}_admission_wait")
        sessions.append(admission)
        send(
            admission,
            f"SET ROLE {backend}; BEGIN; SELECT {schema}.admit(1, 10); "
            "SELECT 'ADMISSION_DONE'; COMMIT;",
        )

        blocker = ""
        for _ in range(100):
            result = run_sql(
                container,
                database,
                "postgres",
                "SELECT a.pid || ':' || pg_blocking_pids(a.pid)::text "
                "FROM pg_stat_activity a "
                f"WHERE a.application_name = '{app_base}_admission_wait' "
                "AND cardinality(pg_blocking_pids(a.pid)) > 0",
            )
            blocker = result.stdout.strip()
            if blocker:
                break
            time.sleep(0.05)
        if not blocker:
            raise RuntimeError("pg_blocking_pids did not show the admission wait")

        send(writer, "COMMIT; SELECT 'WRITER_COMMITTED';")
        wait_for(writer, "WRITER_COMMITTED")
        close_session(writer)
        admission_output = wait_for(admission, "owner changed; rediscover")
        if "ADMISSION_DONE" in admission_output:
            raise RuntimeError("stale admission unexpectedly succeeded")
        close_session(admission)
        print(f"PASS writer-first: pg_blocking_pids={blocker}; stale admission rejected")

        admission_first = start_session(container, database, f"{app_base}_admission_first")
        sessions.append(admission_first)
        send(
            admission_first,
            f"SET ROLE {backend}; BEGIN; SELECT {schema}.admit(1, 20); "
            "COMMIT; SELECT 'ADMISSION_COMMITTED';",
        )
        wait_for(admission_first, "ADMISSION_COMMITTED")
        close_session(admission_first)

        later_writer = run_sql(
            container,
            database,
            "postgres",
            f"SET ROLE {writer_role}; SELECT {schema}.change_owner(1, 30)",
            expect_success=False,
        )
        if "ownership change blocked by unresolved operation" not in later_writer.stderr:
            raise RuntimeError("ownership writer was rejected for an unexpected reason")
        print("PASS admission-first: unresolved operation rejects ownership mutation")

        direct_dml = run_sql(
            container,
            database,
            "postgres",
            f"SET ROLE {writer_role}; UPDATE {schema}.media SET owner_id = 30 WHERE id = 1",
            expect_success=False,
        )
        if "permission denied" not in direct_dml.stderr:
            raise RuntimeError("direct UPDATE was rejected for an unexpected reason")
        print("PASS role boundary: direct UPDATE denied to synthetic writer role")

        wrong_procedure = run_sql(
            container,
            database,
            "postgres",
            f"SET ROLE {backend}; SELECT {schema}.change_owner(1, 30)",
            expect_success=False,
        )
        if "permission denied" not in wrong_procedure.stderr:
            raise RuntimeError("Backend role was rejected from the ownership function unexpectedly")
        print("PASS role boundary: Backend role cannot execute ownership function")

        # Separate sessions call a guarded synthetic writer on two House keys.
        house_one = start_session(container, database, f"{app_base}_house1")
        house_two = start_session(container, database, f"{app_base}_house2")
        sessions.extend([house_one, house_two])
        send(house_one, f"SET ROLE {writer_role}; BEGIN; SELECT {schema}.change_house_fixture(1, 11); SELECT 'HOUSE1_HELD';")
        wait_for(house_one, "HOUSE1_HELD")
        send(house_two, f"SET ROLE {writer_role}; BEGIN; SET LOCAL lock_timeout='500ms'; SELECT {schema}.change_house_fixture(2, 21); COMMIT; SELECT 'HOUSE2_COMMITTED';")
        wait_for(house_two, "HOUSE2_COMMITTED")
        blocked = subprocess.run(
            psql_args(container,database,"postgres") + ["-v","VERBOSITY=verbose","-c",
                f"SET ROLE {writer_role}; BEGIN; SET LOCAL lock_timeout='200ms'; SELECT {schema}.change_house_fixture(1,12); COMMIT"],
            capture_output=True,text=True,timeout=TIMEOUT_SECONDS,check=False)
        if blocked.returncode == 0 or "55P03" not in blocked.stderr:
            raise RuntimeError(f"same-House writer did not time out as expected: {blocked.stderr}")
        send(house_one,"COMMIT; SELECT 'HOUSE1_COMMITTED';")
        wait_for(house_one,"HOUSE1_COMMITTED")
        close_session(house_one); close_session(house_two)
        values=run_sql(container,database,"postgres",f"SELECT string_agg(id||':'||value,',' ORDER BY id) FROM {schema}.house_fixture").stdout.strip()
        if values != "1:11,2:21": raise RuntimeError(f"unexpected House fixture values: {values}")
        print("PASS independent houses: guarded House 2 commits while House 1 is held; same House times out (55P03)")

        # Verify synthetic role properties as well as direct and alternate paths.
        metadata=run_sql(container,database,"postgres",f"""
            SELECT pg_has_role('{writer_role}','{guard}','MEMBER'),
                   pg_has_role('{backend}','{guard}','MEMBER'),
                   has_schema_privilege('{writer_role}','{schema}','CREATE'),
                   has_table_privilege('{writer_role}','{schema}.house_fixture_view','UPDATE'),
                   has_table_privilege('{backend}','{schema}.operation','UPDATE'),
                   EXISTS (SELECT 1 FROM pg_proc p CROSS JOIN LATERAL aclexplode(COALESCE(p.proacl,acldefault('f',p.proowner))) acl WHERE p.oid='{schema}.change_house_fixture(integer,integer)'::regprocedure AND acl.grantee=0 AND acl.privilege_type='EXECUTE')
        """).stdout.strip()
        if metadata != "f|f|f|f|f|f": raise RuntimeError(f"unexpected synthetic privileges: {metadata}")
        for statement in [
            f"SET ROLE {writer_role}; UPDATE {schema}.house_fixture_view SET value=99 WHERE id=1",
            f"SET ROLE {backend}; UPDATE {schema}.operation SET state='FINALIZED' WHERE false",
            f"SET SESSION AUTHORIZATION {writer_role}; SET ROLE {guard}",
        ]:
            denied=run_sql(container,database,"postgres",statement,expect_success=False)
            if not any(msg in denied.stderr.lower() for msg in ("permission denied", "must be member")):
                raise RuntimeError(f"unexpected denial: {denied.stderr}")
        print("PASS role bypass checks: synthetic roles lack owner membership, schema CREATE, ledger UPDATE and view UPDATE")

        final_state = run_sql(
            container,
            database,
            "postgres",
            f"SELECT owner_id || ':' || (SELECT string_agg(state, ',') "
            f"FROM {schema}.operation) FROM {schema}.media WHERE id = 1",
        ).stdout.strip()
        if final_state != "20:RECEIVING":
            raise RuntimeError(f"unexpected final probe state: {final_state}")
        print("PASS final state: owner=20, operation=RECEIVING")
    finally:
        for process in sessions:
            if process.process.poll() is None:
                close_session(process)
        run_sql(
            container,
            database,
            "postgres",
            f"DROP SCHEMA IF EXISTS {schema} CASCADE",
        )
        run_sql(
            container,
            database,
            "postgres",
            f"DROP ROLE IF EXISTS {backend}; DROP ROLE IF EXISTS {writer_role}; "
            f"DROP ROLE IF EXISTS {guard}",
        )


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Probe a candidate ownership/admission boundary on disposable PostgreSQL 16."
    )
    parser.add_argument("--container", required=True, help="Disposable Docker container name")
    parser.add_argument("--database", required=True, help="Disposable database name, prefixed g1_")
    parser.add_argument(
        "--confirm-disposable",
        action="store_true",
        help="Required acknowledgement: this script creates and drops test schema/roles",
    )
    args = parser.parse_args()
    if not args.confirm_disposable:
        parser.error("--confirm-disposable is required")
    if not args.container.startswith(CONTAINER_PREFIXES):
        parser.error("container name must start with g1- or hsmibot-g1-")
    if not IDENTIFIER.fullmatch(args.database) or not args.database.startswith("g1_"):
        parser.error("database must be a PostgreSQL identifier prefixed with g1_")
    try:
        run_probe(args.container, args.database)
        return 0
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
