-- M05b. Manual integration-test migration only. Never registered in application bootstrap.
BEGIN;
DO $$
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
    OR EXISTS (SELECT FROM pg_constraint WHERE conrelid='orders'::regclass AND conname='odms_live_order')
 THEN RAISE EXCEPTION 'Requires a disposable database copy'; END IF;
END $$;
ALTER TABLE orders DROP CONSTRAINT odms_order_service_model,
 ALTER COLUMN service_id DROP NOT NULL,
 ADD CONSTRAINT odms_order_service_model CHECK (
   (service_model='SINGLE_SERVICE' AND service_id IS NOT NULL)
   OR (service_model='OBJECT_SERVICES' AND service_id IS NULL));
CREATE OR REPLACE FUNCTION odms_verify_service_head(k varchar) RETURNS void LANGUAGE plpgsql AS $$
DECLARE model text; rev uuid; version_no smallint;
BEGIN
 SELECT o.service_model,h.current_id,r.fingerprint_version INTO model,rev,version_no
 FROM orders o LEFT JOIN order_scope_heads h ON h.order_id=o.id
 LEFT JOIN order_scope_revisions r ON r.order_id=h.order_id AND r.id=h.current_id WHERE o.id=k;
 IF NOT FOUND THEN RETURN; END IF;
 IF model='SINGLE_SERVICE' THEN
   IF version_no=2 THEN RAISE EXCEPTION 'Single service cannot use a V2 head' USING ERRCODE='23514'; END IF;
   RETURN;
 END IF;
 IF version_no IS DISTINCT FROM 2
    OR NOT EXISTS (SELECT FROM order_scope_revisions r WHERE r.id=rev AND r.body->>'schemaVersion'='2'
       AND r.body->>'step'='SERVICES_READY' AND r.service_snapshot IS NOT NULL
       AND jsonb_array_length(r.body->'objects')>0
       AND jsonb_array_length(r.body->'objects')=(SELECT count(*) FROM order_monitoring_object_versions v WHERE v.revision_id=rev)
       AND jsonb_array_length(r.body->'serviceApplications')=(SELECT count(*) FROM order_object_services a WHERE a.revision_id=rev))
    OR EXISTS (SELECT FROM order_monitoring_object_versions v WHERE v.revision_id=rev
       AND NOT EXISTS (SELECT FROM order_object_services a WHERE a.revision_id=rev AND a.object_id=v.object_id))
    OR EXISTS (SELECT FROM order_object_services a JOIN order_scope_revisions r ON r.id=a.revision_id
       WHERE a.revision_id=rev AND (NOT (r.body->'serviceApplications' @> jsonb_build_array(a.application))
           OR (r.service_snapshot->'applications' ? a.application_id::text) IS NOT TRUE)) THEN
   RAISE EXCEPTION 'Incomplete object-service scope' USING ERRCODE='23514';
 END IF;
END $$;
CREATE OR REPLACE FUNCTION odms_check_service_head() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE col text := TG_ARGV[0];
BEGIN
 IF TG_OP<>'INSERT' THEN PERFORM odms_verify_service_head((to_jsonb(OLD)->>col)::varchar); END IF;
 IF TG_OP<>'DELETE' THEN PERFORM odms_verify_service_head((to_jsonb(NEW)->>col)::varchar); END IF;
 RETURN NULL;
END $$;
DO $$
DECLARE tab text;
BEGIN
 FOREACH tab IN ARRAY ARRAY['orders','order_scope_heads','order_scope_revisions','order_monitoring_object_versions','order_object_services'] LOOP
   EXECUTE format('DROP TRIGGER IF EXISTS odms_model_integrity ON %I',tab);
   EXECUTE format('CREATE CONSTRAINT TRIGGER odms_model_integrity AFTER INSERT OR UPDATE OR DELETE ON %I
       DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_check_service_head(%L)',tab,
       CASE WHEN tab='orders' THEN 'id' ELSE 'order_id' END);
 END LOOP;
END $$;
SELECT odms_verify_service_head(id) FROM orders;
COMMIT;
