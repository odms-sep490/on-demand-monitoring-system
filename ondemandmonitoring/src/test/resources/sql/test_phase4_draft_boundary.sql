-- P4-01. Test the actual V1/V2 CHECKs without inserting any row into the source table.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
  IF current_database() NOT IN ('odms_p2_copy','odms_p2_empty')
      OR current_setting('odms.isolated_test', true) IS DISTINCT FROM 'on' THEN
    RAISE EXCEPTION 'Use an isolated test database';
  END IF;
END $$;
CREATE TEMP TABLE p401_draft (LIKE public.order_drafts INCLUDING DEFAULTS INCLUDING CONSTRAINTS);
INSERT INTO p401_draft(id,user_id,version,schema_version,body) VALUES
  (gen_random_uuid(),'fixture',1,1,'{"step":"OBJECTS","objects":[]}'),
  (gen_random_uuid(),'fixture',2,2,'{"step":"SERVICES","objects":[],"schemaVersion":2,
   "serviceConfigVersion":1,"serviceApplications":[],"customServiceRequests":[],"pairReasons":[]}');

DO $$
DECLARE
  failed_check text;
BEGIN
  BEGIN
    UPDATE p401_draft SET schema_version=3,
      body=body || '{"schemaVersion":3,"checklistConfigVersion":1,"checklists":[]}'::jsonb
      WHERE schema_version=2;
    RAISE EXCEPTION 'Unexpected V3 write support before P4-06';
  EXCEPTION WHEN check_violation THEN
    GET STACKED DIAGNOSTICS failed_check = CONSTRAINT_NAME;
    IF failed_check <> 'order_drafts_versioned_body' THEN RAISE; END IF;
  END;
  IF (SELECT count(*) FROM p401_draft WHERE schema_version IN (1,2)) <> 2 THEN
    RAISE EXCEPTION 'Unexpected side effect on existing rows';
  END IF;
END $$;
ROLLBACK;
