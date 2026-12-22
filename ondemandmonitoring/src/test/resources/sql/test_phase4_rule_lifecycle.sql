-- Run only on an isolated upgraded copy with psql. Exercise the rule projections and roll back.
\set ON_ERROR_STOP on
BEGIN;
DO $$
DECLARE
    target uuid;
    original_count bigint;
    policy_data jsonb := '{"mode":"REQUIRED","count":{"min":1,"standard":2,"max":4}}';
BEGIN
    IF current_database() <> 'odms_p2_copy' OR current_setting('odms.isolated_test', true) IS DISTINCT FROM 'on' THEN
        RAISE EXCEPTION 'Expected isolated copy';
    END IF;
    SELECT count(*) INTO original_count FROM service_checklists;
    SELECT id INTO STRICT target FROM object_service_profiles WHERE code='AREA_MONITORING';
    INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
    VALUES (target,'GEN01',1,NULL,'PUBLISHED',policy_data,'test'),
           (target,'GEN01',1,'BUILDING','PUBLISHED',policy_data,'test'),
           (target,'GEN01',1,'BUILDING','DRAFT',policy_data,'test');
    IF (SELECT count(*) FROM published_service_checklist_rules WHERE profile_id=target AND code='GEN01') <> 2
       OR EXISTS (SELECT FROM published_service_checklist_rules WHERE state='DRAFT') THEN
        RAISE EXCEPTION 'Draft changed publication';
    END IF;
    BEGIN
        INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
        VALUES (target,'GEN01',1,NULL,'PUBLISHED',jsonb_set(policy_data,'{count,min}','3'),'test');
        RAISE EXCEPTION 'Invalid bounds accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
    VALUES (target,'GEN01',1,'BUILDING','RETIRED',policy_data,'test');
    IF (SELECT count(*) FROM published_service_checklist_rules WHERE profile_id=target AND code='GEN01') <> 1
        OR NOT EXISTS (SELECT FROM published_service_checklist_rules WHERE profile_id=target AND code='GEN01' AND type_code IS NULL)
        OR (SELECT count(*) FROM service_checklists) <> original_count THEN
        RAISE EXCEPTION 'Retirement changed another scope';
    END IF;
END $$;
ROLLBACK;
