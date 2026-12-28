-- P5-01. Only included by phase5_order_foundation.sql after the V3 projection.
ALTER TABLE orders DROP CONSTRAINT odms_order_service_model,
 ALTER COLUMN service_id DROP NOT NULL,
 ALTER COLUMN service_model SET NOT NULL,
 ALTER COLUMN checklist_model SET NOT NULL,
 ADD CONSTRAINT odms_order_service_model CHECK (
   (service_model='SINGLE_SERVICE' AND service_id IS NOT NULL AND checklist_model='LEGACY')
   OR (service_model='OBJECT_SERVICES' AND service_id IS NULL AND checklist_model='OBJECT_BASED'));
ALTER TABLE orders DROP CONSTRAINT IF EXISTS odms_live_order;
ALTER TABLE orders ADD CONSTRAINT odms_live_order CHECK (id NOT LIKE 'sandbox-%');

CREATE OR REPLACE FUNCTION odms_validate_live_order(k varchar) RETURNS void LANGUAGE plpgsql AS $$
DECLARE model text; sid uuid; v smallint; body_ jsonb; manifest jsonb; doc jsonb;
BEGIN
 SELECT o.service_model,h.current_id,s.fingerprint_version,s.body,s.service_snapshot,c.snapshot
 INTO model,sid,v,body_,manifest,doc
 FROM orders o LEFT JOIN order_scope_heads h ON h.order_id=o.id
 LEFT JOIN order_scope_revisions s ON (s.order_id,s.id)=(o.id,h.current_id)
 LEFT JOIN order_checklist_revisions c ON (c.order_id,c.revision,c.scope_revision_id)=(o.id,o.checklist_revision,h.current_id)
 WHERE o.id=k;
 IF NOT FOUND THEN RETURN; END IF;
 IF model='SINGLE_SERVICE' THEN
   IF v=2 THEN RAISE EXCEPTION 'Legacy order with V2 head' USING ERRCODE='23514'; END IF;
   RETURN;
 END IF;
 IF (v=2 AND body_->>'schemaVersion'='2' AND body_->>'step'='SERVICES_READY'
     AND jsonb_array_length(body_->'objects')>0
     AND jsonb_array_length(body_->'objects')=(SELECT count(*) FROM order_monitoring_object_versions WHERE revision_id=sid)
     AND jsonb_array_length(body_->'serviceApplications')=(SELECT count(*) FROM order_object_services WHERE revision_id=sid)
     AND jsonb_typeof(manifest->'applications')='object'
     AND (jsonb_array_length(doc->'checklists')>0 OR jsonb_array_length(doc->'checklistRequests')>0
          OR jsonb_array_length(doc#>'{preview,advice}')>0)
     AND jsonb_array_length(doc->'checklists')=jsonb_array_length(doc->'preview'->'tasks')
     AND coalesce(jsonb_array_length(doc->'checklistRequests'),0)=
         (SELECT count(*) FROM order_custom_checklist_requests WHERE scope_id=sid)
     AND (SELECT count(*) FROM jsonb_array_elements(doc#>'{preview,tasks}') task,
           jsonb_array_elements(task->'sources'))=(SELECT count(*) FROM order_checklist_item_sources WHERE scope_id=sid)) IS NOT TRUE
 OR EXISTS (SELECT FROM order_monitoring_object_versions obj WHERE obj.revision_id=sid
     AND NOT EXISTS (SELECT FROM order_object_services a WHERE a.revision_id=sid AND a.object_id=obj.object_id))
 OR EXISTS (SELECT FROM order_object_services a WHERE a.revision_id=sid AND
     ((body_->'serviceApplications' @> jsonb_build_array(a.application)) IS NOT TRUE OR
       NOT (manifest->'applications' ? a.application_id::text)))
 -- Like odms_project_checklist, keep unselected sources without creating work for them.
 OR EXISTS (
   SELECT FROM (
     SELECT (meta->>'objectId')::uuid object_id,(meta->>'itemKey')::uuid item_key
     FROM jsonb_array_elements(doc#>'{preview,tasks}') WITH ORDINALITY t(task,pos)
     JOIN jsonb_array_elements(doc->'checklists') WITH ORDINALITY m(meta,pos) USING(pos)
     WHERE EXISTS (SELECT FROM jsonb_array_elements(task->'sources') x WHERE (x->>'selected')::boolean)
   ) expected FULL JOIN (SELECT object_id,item_key FROM order_checklist_items WHERE scope_revision_id=sid) actual
     USING(object_id,item_key)
   WHERE expected.item_key IS NULL OR actual.item_key IS NULL)
 THEN RAISE EXCEPTION 'Incomplete order scope or checklist projection' USING ERRCODE='23514'; END IF;
END $$;

CREATE OR REPLACE FUNCTION odms_validate_live_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE old_id varchar; new_id varchar;
BEGIN
 IF TG_TABLE_NAME IN ('order_checklist_items','order_checklist_revisions') THEN
   IF TG_OP='DELETE' THEN RETURN NULL; END IF;
   IF NEW.scope_revision_id IS NULL THEN RETURN NULL; END IF;
 END IF;
 IF TG_OP<>'INSERT' THEN old_id:=to_jsonb(OLD)->>TG_ARGV[0]; END IF;
 IF TG_OP<>'DELETE' THEN new_id:=to_jsonb(NEW)->>TG_ARGV[0]; END IF;
 IF old_id IS NOT NULL AND old_id IS DISTINCT FROM new_id THEN PERFORM odms_validate_live_order(old_id); END IF;
 IF new_id IS NOT NULL THEN PERFORM odms_validate_live_order(new_id); END IF;
 RETURN NULL;
END $$;
DO $$
DECLARE tab text;
BEGIN
 FOREACH tab IN ARRAY ARRAY['orders','order_scope_heads','order_scope_revisions','order_monitoring_object_versions',
   'order_object_services','order_checklist_revisions','order_checklist_items'] LOOP
   EXECUTE format('DROP TRIGGER IF EXISTS odms_model_integrity ON %I',tab);
   EXECUTE format('CREATE CONSTRAINT TRIGGER odms_model_integrity AFTER %s ON %I
     DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_validate_live_change(%L)',
     CASE WHEN tab='orders' THEN 'INSERT OR UPDATE OF service_model,service_id,checklist_model,checklist_revision'
          ELSE 'INSERT OR UPDATE OR DELETE' END,tab,
     CASE WHEN tab='orders' THEN 'id' ELSE 'order_id' END);
 END LOOP;
 PERFORM odms_validate_live_order(id) FROM orders;
END $$;
