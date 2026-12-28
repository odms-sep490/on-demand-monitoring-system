-- P4-05. Test published JSONB and a future snapshot without writing to an order.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
 IF current_database() <> 'odms_p2_copy' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on' THEN
   RAISE EXCEPTION 'Expected isolated copy';
 END IF;
END $$;
INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
SELECT p.id,'GEN01',1,'BUILDING','PUBLISHED',
'{"mode":"REQUIRED","count":{"min":4,"standard":4,"max":12},"groups":[
 {"key":"OVERVIEW","media":"IMAGE","images":{"min":4,"standard":4,"max":6},
  "angle":"REQUIRED","angles":["FRONT","LEFT"],"perPoint":3,"sharePoints":true},
 {"key":"DETAIL","media":"IMAGE","images":{"min":4,"standard":4,"max":6},
  "angle":"FREE","angles":[],"perPoint":0,"sharePoints":false}
]}'::jsonb,'fixture-p405' FROM object_service_profiles p WHERE p.code='AREA_MONITORING';
CREATE TEMP TABLE evidence_snapshot ON COMMIT DROP AS
SELECT id AS rule_id,code,revision,policy->'groups' AS groups
FROM published_service_checklist_rules WHERE actor_id='fixture-p405';
INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
SELECT profile_id,code,revision,type_code,'RETIRED',policy,actor_id FROM service_checklist_object_rules
WHERE id IN (SELECT rule_id FROM evidence_snapshot);
DO $$
BEGIN
 IF (SELECT count(*) FROM evidence_snapshot)<>1 OR
    (SELECT sum((g->'images'->>'min')::int) FROM evidence_snapshot, jsonb_array_elements(groups) g)<>8 OR
    (SELECT groups#>>'{0,perPoint}' FROM evidence_snapshot)<>'3' OR
    (SELECT groups#>>'{0,angles,1}' FROM evidence_snapshot)<>'LEFT' THEN
    RAISE EXCEPTION 'Unexpected group snapshot';
 END IF;
END $$;
ROLLBACK;
