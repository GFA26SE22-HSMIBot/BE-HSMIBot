"""Disposable PostgreSQL probe: row-trigger -> Media lock ordering and new-Media phantom.

Runs only against a caller-provided disposable Docker container prefixed hsmibot-probe-.
Synthetic schema only; never applies a project migration or contacts production.
"""
import argparse
import importlib.util
from pathlib import Path
import sys
import subprocess
import time
import uuid

spec=importlib.util.spec_from_file_location('g1_probe',Path(__file__).with_name('g1-ownership-boundary-probe.py'))
g1=importlib.util.module_from_spec(spec)
sys.modules[spec.name]=g1
spec.loader.exec_module(g1)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--container',required=True)
    args=parser.parse_args()
    if not args.container.startswith('hsmibot-probe-'):
        raise SystemExit('Refusing container without disposable hsmibot-probe- prefix')
    container=args.container; db='postgres'; user='postgres'
    schema='rowprobe_'+uuid.uuid4().hex[:12]
    lock_id=885501772
    sql=f'''
CREATE SCHEMA {schema};
CREATE TABLE {schema}.event(id bigint primary key, robot_id bigint);
CREATE TABLE {schema}.media(id bigint primary key, event_id bigint references {schema}.event(id));
CREATE TABLE {schema}.operation(id bigint primary key, media_id bigint references {schema}.media(id), status text);
INSERT INTO {schema}.event VALUES (1,10),(2,20);
INSERT INTO {schema}.media VALUES (1,1);
CREATE FUNCTION {schema}.guard_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE ids bigint[];
BEGIN
 SELECT array_agg(id ORDER BY id) INTO ids FROM {schema}.media WHERE event_id=OLD.id;
 IF OLD.id=2 THEN PERFORM pg_advisory_xact_lock({lock_id}); END IF;
 PERFORM id FROM {schema}.media WHERE id=ANY(ids) ORDER BY id FOR UPDATE;
 IF EXISTS (SELECT 1 FROM {schema}.operation WHERE media_id=ANY(ids) AND status NOT IN ('FINALIZED','ABORTED'))
 THEN RAISE EXCEPTION 'active operation' USING ERRCODE='P0001'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER event_guard BEFORE UPDATE OF robot_id ON {schema}.event FOR EACH ROW EXECUTE FUNCTION {schema}.guard_event();
'''
    g1.run_sql(container,db,user,sql)
    a=b=c=None
    try:
        a=g1.start_session(container,db,'rowprobe_admission')
        b=g1.start_session(container,db,'rowprobe_writer')
        g1.send(a,f"\\set VERBOSITY verbose\nBEGIN; SELECT id FROM {schema}.media WHERE id=1 FOR UPDATE; SELECT 'A_MEDIA_LOCKED';")
        g1.wait_for(a,'A_MEDIA_LOCKED')
        g1.send(b,f"\\set VERBOSITY verbose\nBEGIN; UPDATE {schema}.event SET robot_id=11 WHERE id=1; SELECT 'B_UPDATED';")
        deadline=time.monotonic()+10
        while time.monotonic()<deadline:
            out=g1.run_sql(container,db,user,"SELECT count(*) FROM pg_stat_activity WHERE application_name='rowprobe_writer' AND wait_event_type='Lock'").stdout.strip()
            if out=='1': break
            time.sleep(.05)
        else: raise AssertionError('writer did not wait for Media lock')
        g1.send(a,f"SELECT id FROM {schema}.event WHERE id=1 FOR UPDATE; SELECT 'A_EVENT_LOCKED';")
        # PostgreSQL chooses either transaction as the victim.
        deadline=time.monotonic()+10; output=''
        while time.monotonic()<deadline:
            for session in (a,b):
                try: line=session.lines.get_nowait()
                except Exception: continue
                if line: output+=line
            if '40P01' in output: break
            time.sleep(.05)
        assert '40P01' in output, f'expected deadlock SQLSTATE 40P01, got: {output}'
        print('PASS: Media-first admission versus Event-row-first trigger can deadlock (40P01).')
        g1.close_session(a); a=None
        g1.close_session(b); b=None
        # A configured lock timeout is distinct from an actual deadlock.
        a=g1.start_session(container,db,'rowprobe_timeout_holder')
        g1.send(a,f"BEGIN; SELECT id FROM {schema}.media WHERE id=1 FOR UPDATE; SELECT 'TIMEOUT_LOCKED';")
        g1.wait_for(a,'TIMEOUT_LOCKED')
        timed=subprocess.run(g1.psql_args(container,db,user)+['-v','VERBOSITY=verbose','-c',
            f"SET lock_timeout='200ms'; SELECT id FROM {schema}.media WHERE id=1 FOR UPDATE"],
            text=True,capture_output=True,timeout=10)
        assert timed.returncode!=0 and '55P03' in timed.stderr,timed.stderr
        g1.send(a,"ROLLBACK; SELECT 'TIMEOUT_RELEASED';")
        g1.wait_for(a,'TIMEOUT_RELEASED');g1.close_session(a);a=None
        print('PASS: row lock timeout returns 55P03 and rollback releases the lock.')
        # A real serializable conflict: both transactions first read the same row.
        a=g1.start_session(container,db,'rowprobe_serial_a')
        b=g1.start_session(container,db,'rowprobe_serial_b')
        g1.send(a,f"\\set VERBOSITY verbose\nBEGIN ISOLATION LEVEL SERIALIZABLE; SELECT robot_id FROM {schema}.event WHERE id=1; SELECT 'SERIAL_A_READY';")
        g1.send(b,f"\\set VERBOSITY verbose\nBEGIN ISOLATION LEVEL SERIALIZABLE; SELECT robot_id FROM {schema}.event WHERE id=1; SELECT 'SERIAL_B_READY';")
        g1.wait_for(a,'SERIAL_A_READY');g1.wait_for(b,'SERIAL_B_READY')
        g1.send(a,f"UPDATE {schema}.event SET robot_id=12 WHERE id=1; COMMIT; SELECT 'SERIAL_A_COMMITTED';")
        g1.wait_for(a,'SERIAL_A_COMMITTED')
        g1.send(b,f"UPDATE {schema}.event SET robot_id=13 WHERE id=1; COMMIT; SELECT 'SERIAL_B_COMMITTED';")
        serial_output=''; deadline=time.monotonic()+10
        while time.monotonic()<deadline:
            try: line=b.lines.get(timeout=.2)
            except Exception: continue
            if line is None: break
            serial_output+=line
            if '40001' in serial_output: break
        assert '40001' in serial_output,serial_output
        g1.close_session(a);a=None;g1.close_session(b);b=None
        assert g1.run_sql(container,db,user,f"SELECT robot_id FROM {schema}.event WHERE id=1").stdout.strip()=='12'
        print('PASS: conflicting SERIALIZABLE update returns 40001 and leaves only the committed change.')
        # A primitive two-key advisory lock isolates different House keys. This
        # does not connect the primitive to application writers or quota rows.
        a=g1.start_session(container,db,'rowprobe_house_one')
        b=g1.start_session(container,db,'rowprobe_house_two')
        g1.send(a,"BEGIN; SELECT pg_advisory_xact_lock(889021,1); SELECT 'HOUSE_ONE_HELD';")
        g1.wait_for(a,'HOUSE_ONE_HELD')
        g1.send(b,"BEGIN; SET LOCAL lock_timeout='500ms'; SELECT pg_advisory_xact_lock(889021,2); SELECT 'HOUSE_TWO_HELD';")
        g1.wait_for(b,'HOUSE_TWO_HELD')
        same=subprocess.run(g1.psql_args(container,db,user)+['-v','VERBOSITY=verbose','-c',
            "BEGIN; SET LOCAL lock_timeout='200ms'; SELECT pg_advisory_xact_lock(889021,1); COMMIT"],
            text=True,capture_output=True,timeout=10)
        assert same.returncode!=0 and '55P03' in same.stderr,same.stderr
        g1.send(a,"ROLLBACK; SELECT 'HOUSE_ONE_RELEASED';")
        g1.send(b,"ROLLBACK; SELECT 'HOUSE_TWO_RELEASED';")
        g1.wait_for(a,'HOUSE_ONE_RELEASED');g1.wait_for(b,'HOUSE_TWO_RELEASED')
        g1.close_session(a);a=None;g1.close_session(b);b=None
        print('PASS: advisory-lock primitive allows unrelated keys and blocks the same key across sessions.')
        # Start with Event 2 having no Media. Pause the writer after it captures the
        # empty affected set. INSERT acquires a compatible FK key-share lock.
        c=g1.start_session(container,db,'rowprobe_barrier')
        g1.send(c,f"SELECT pg_advisory_lock({lock_id}); SELECT 'BARRIER_HELD';")
        g1.wait_for(c,'BARRIER_HELD')
        b=g1.start_session(container,db,'rowprobe_phantom_writer')
        g1.send(b,f"BEGIN; UPDATE {schema}.event SET robot_id=21 WHERE id=2; COMMIT; SELECT 'WRITER_COMMITTED';")
        deadline=time.monotonic()+10
        while time.monotonic()<deadline:
            out=g1.run_sql(container,db,user,"SELECT count(*) FROM pg_stat_activity WHERE application_name='rowprobe_phantom_writer' AND wait_event_type='Lock'").stdout.strip()
            if out=='1': break
            time.sleep(.05)
        else: raise AssertionError('writer did not reach barrier')
        g1.run_sql(container,db,user,f"BEGIN; INSERT INTO {schema}.media VALUES(2,2); INSERT INTO {schema}.operation VALUES(2,2,'RECEIVING'); COMMIT;")
        g1.send(c,f"SELECT pg_advisory_unlock({lock_id}); SELECT 'BARRIER_RELEASED';")
        g1.wait_for(c,'BARRIER_RELEASED');g1.wait_for(b,'WRITER_COMMITTED')
        state=g1.run_sql(container,db,user,f"SELECT e.robot_id||':'||o.status FROM {schema}.event e JOIN {schema}.media m ON m.event_id=e.id JOIN {schema}.operation o ON o.media_id=m.id WHERE e.id=2").stdout.strip()
        assert state=='21:RECEIVING',state
        print('PASS: empty affected-Media discovery misses a concurrently inserted Media and active operation.')
    finally:
        for session in (a,b,c):
            if session is not None:
                try:g1.close_session(session)
                except Exception:pass
        g1.run_sql(container,db,user,f'DROP SCHEMA {schema} CASCADE')

if __name__=='__main__':main()
