-- PROTOTYPE ONLY: execute solely in a newly created disposable PostgreSQL cluster.
-- This script creates cluster-wide roles and must never run against a shared database.
-- The schema is deliberately minimal and does not enforce the HSMIBot production model.
\set ON_ERROR_STOP on
CREATE ROLE proto_owner NOLOGIN;
CREATE ROLE proto_runtime NOLOGIN NOINHERIT;
CREATE SCHEMA proto AUTHORIZATION proto_owner;
REVOKE ALL ON SCHEMA proto FROM PUBLIC;
GRANT USAGE ON SCHEMA proto TO proto_runtime;
SET ROLE proto_owner;
CREATE TABLE proto.house(id bigint PRIMARY KEY);
INSERT INTO proto.house VALUES(1);
CREATE TABLE proto.event(id bigint PRIMARY KEY, robot_id bigint NOT NULL, house_id bigint NOT NULL DEFAULT 1 REFERENCES proto.house(id));
CREATE TABLE proto.media(id bigint PRIMARY KEY, event_id bigint NOT NULL REFERENCES proto.event(id));
CREATE TABLE proto.operation(id bigint PRIMARY KEY, media_id bigint NOT NULL REFERENCES proto.media(id), status text NOT NULL);
CREATE TABLE proto.quota(id bigint PRIMARY KEY, max_bytes bigint NOT NULL, reserved_bytes bigint NOT NULL CHECK(reserved_bytes>=0 AND reserved_bytes<=max_bytes));
INSERT INTO proto.quota VALUES(1,10000,0);
CREATE TABLE proto.reservation(operation_id bigint PRIMARY KEY REFERENCES proto.operation(id), bytes bigint NOT NULL, account_id bigint NOT NULL DEFAULT 1 REFERENCES proto.quota(id));
INSERT INTO proto.event VALUES (1,10),(2,20);
INSERT INTO proto.media VALUES (1,1),(2,2);
CREATE FUNCTION proto.admit(p_media bigint,p_robot bigint,p_operation bigint) RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE r bigint;
BEGIN
 PERFORM pg_catalog.pg_advisory_xact_lock(874231001);
 SELECT e.robot_id INTO r FROM proto.media m JOIN proto.event e ON e.id=m.event_id WHERE m.id=p_media FOR NO KEY UPDATE OF m,e;
 IF r IS DISTINCT FROM p_robot THEN RETURN false; END IF;
 UPDATE proto.quota SET reserved_bytes=reserved_bytes+100 WHERE id=1 AND reserved_bytes+100<=max_bytes;
 IF NOT FOUND THEN RAISE EXCEPTION 'quota exceeded'; END IF;
 INSERT INTO proto.operation VALUES(p_operation,p_media,'RECEIVING');
 INSERT INTO proto.reservation VALUES(p_operation,100);
 RETURN true;
END $$;
CREATE FUNCTION proto.set_robot(p_event bigint,p_robot bigint) RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
BEGIN
 PERFORM pg_catalog.pg_advisory_xact_lock(874231001);
 PERFORM 1 FROM proto.event WHERE id=p_event FOR NO KEY UPDATE;
 IF EXISTS (SELECT 1 FROM proto.media m JOIN proto.operation o ON o.media_id=m.id WHERE m.event_id=p_event AND o.status NOT IN ('FINALIZED','ABORTED')) THEN RETURN false; END IF;
 UPDATE proto.event SET robot_id=p_robot WHERE id=p_event;
 RETURN FOUND;
END $$;
CREATE FUNCTION proto.set_pair(p_first bigint,p_second bigint,p_value bigint) RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
BEGIN
 PERFORM pg_catalog.pg_advisory_xact_lock(874231001);
 PERFORM 1 FROM proto.event WHERE id IN (p_first,p_second) ORDER BY id FOR NO KEY UPDATE;
 IF EXISTS (SELECT 1 FROM proto.media m JOIN proto.operation o ON o.media_id=m.id WHERE m.event_id IN (p_first,p_second) AND o.status NOT IN ('FINALIZED','ABORTED')) THEN RETURN false; END IF;
 UPDATE proto.event SET robot_id=p_value WHERE id IN (p_first,p_second);
 RETURN true;
END $$;
REVOKE ALL ON ALL TABLES IN SCHEMA proto FROM PUBLIC,proto_runtime;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA proto FROM PUBLIC,proto_runtime;
GRANT SELECT ON ALL TABLES IN SCHEMA proto TO proto_runtime;
GRANT EXECUTE ON FUNCTION proto.admit(bigint,bigint,bigint),proto.set_robot(bigint,bigint),proto.set_pair(bigint,bigint,bigint) TO proto_runtime;
RESET ROLE;
SELECT 'privileges' AS test,has_table_privilege('proto_runtime','proto.event','UPDATE') AS direct_update,pg_has_role('proto_runtime','proto_owner','MEMBER') AS owner_member,has_function_privilege('proto_runtime','proto.set_robot(bigint,bigint)','EXECUTE') AS execute_allowed;
SET ROLE proto_runtime;
DO $$ BEGIN BEGIN UPDATE proto.event SET robot_id=99 WHERE id=1; RAISE EXCEPTION 'unexpected direct update'; EXCEPTION WHEN insufficient_privilege THEN RAISE NOTICE 'direct update denied'; END; END $$;
SELECT 'admission first' AS test,proto.admit(1,10,1001) AS admitted;
SELECT 'writer after admission' AS test,proto.set_robot(1,99) AS mutated;
SELECT 'writer first' AS test,proto.set_robot(2,21) AS mutated;
SELECT 'stale admission' AS test,proto.admit(2,20,1002) AS admitted;
SELECT 'state' AS test,(SELECT robot_id FROM proto.event WHERE id=1) AS robot1,(SELECT robot_id FROM proto.event WHERE id=2) AS robot2,(SELECT count(*) FROM proto.operation) AS operations,(SELECT count(*) FROM proto.reservation) AS reservations;

-- Deliberately add an inherited read-only role and alternate objects; do not assume
-- denial on a single table implies denial through a view or SECURITY DEFINER helper.
RESET ROLE;
CREATE ROLE proto_reader NOLOGIN;
GRANT proto_reader TO proto_runtime;
SET ROLE proto_owner;
CREATE VIEW proto.event_view AS SELECT id,robot_id FROM proto.event;
CREATE FUNCTION proto.unapproved_write() RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
BEGIN UPDATE proto.event SET robot_id=999 WHERE id=1; END $$;
REVOKE ALL ON proto.event_view FROM PUBLIC,proto_runtime,proto_reader;
REVOKE ALL ON FUNCTION proto.unapproved_write() FROM PUBLIC,proto_runtime,proto_reader;
GRANT SELECT ON proto.event_view TO proto_reader;
RESET ROLE;
DO $$ DECLARE obj text; privilege text; BEGIN
 FOREACH obj IN ARRAY ARRAY['house','event','media','operation','reservation','quota'] LOOP
  FOREACH privilege IN ARRAY ARRAY['INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER'] LOOP
   IF has_table_privilege('proto_runtime','proto.'||obj,privilege) OR
      (privilege IN ('INSERT','UPDATE','REFERENCES') AND has_any_column_privilege('proto_runtime','proto.'||obj,privilege)) THEN
     RAISE EXCEPTION 'unexpected runtime % on %',privilege,obj;
   END IF;
  END LOOP;
 END LOOP;
 IF pg_has_role('proto_runtime','proto_owner','MEMBER') OR has_schema_privilege('proto_runtime','proto','CREATE') OR
    has_function_privilege('proto_runtime','proto.unapproved_write()','EXECUTE') OR
    has_table_privilege('proto_runtime','proto.event_view','UPDATE') THEN
   RAISE EXCEPTION 'unexpected inherited or alternate-object privilege';
 END IF;
 RAISE NOTICE 'privilege metadata checks passed';
END $$;
SET ROLE proto_runtime;
DO $$ DECLARE obj text; sqltext text; BEGIN
 FOREACH obj IN ARRAY ARRAY['house','event','media','operation','reservation','quota'] LOOP
  FOREACH sqltext IN ARRAY ARRAY[format('INSERT INTO proto.%I DEFAULT VALUES',obj),format('UPDATE proto.%I SET id=id WHERE false',obj),format('DELETE FROM proto.%I WHERE false',obj),format('TRUNCATE proto.%I',obj)] LOOP
   -- reservation has no id column; UPDATE uses its actual PK to ensure privilege is checked.
   IF obj='reservation' AND sqltext LIKE 'UPDATE%' THEN sqltext:='UPDATE proto.reservation SET operation_id=operation_id WHERE false'; END IF;
   BEGIN EXECUTE sqltext; RAISE EXCEPTION 'unexpected DML success: %',sqltext;
   EXCEPTION WHEN insufficient_privilege THEN NULL; END;
  END LOOP;
 END LOOP;
 BEGIN UPDATE proto.event_view SET robot_id=999 WHERE false; RAISE EXCEPTION 'unexpected view update';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 BEGIN PERFORM proto.unapproved_write(); RAISE EXCEPTION 'unexpected function execution';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 RAISE NOTICE 'direct DML, view and unapproved function denied';
END $$;
RESET ROLE;
SET ROLE proto_runtime;
SET ROLE proto_reader;
DO $$ BEGIN
 BEGIN UPDATE proto.event SET robot_id=999 WHERE false; RAISE EXCEPTION 'unexpected inherited role update';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 BEGIN PERFORM proto.unapproved_write(); RAISE EXCEPTION 'unexpected inherited role function execution';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 RAISE NOTICE 'SET ROLE inherited reader cannot mutate';
END $$;
RESET ROLE;
