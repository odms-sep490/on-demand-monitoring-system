DO $$
BEGIN
 IF to_regclass('order_workflows') IS NOT NULL THEN
   CREATE OR REPLACE FUNCTION odms_validate_workflow() RETURNS trigger LANGUAGE plpgsql AS $fn$
   DECLARE k varchar; model text; status text; step text; kind text;
   BEGIN
    IF TG_TABLE_NAME='orders' THEN k:=NEW.id; ELSE k:=NEW.order_id; END IF;
    SELECT o.service_model,o.order_status,w.stage,w.request_kind INTO model,status,step,kind
    FROM orders o LEFT JOIN order_workflows w ON w.order_id=o.id WHERE o.id=k;
    IF NOT FOUND THEN RETURN NULL; END IF;
    IF step IS NULL THEN
      IF TG_TABLE_NAME='orders' AND TG_OP='INSERT' AND model='OBJECT_SERVICES' THEN
        RAISE EXCEPTION 'New object order requires workflow' USING ERRCODE='23514';
      END IF;
      RETURN NULL;
    END IF;
    IF model<>'OBJECT_SERVICES' THEN
      RAISE EXCEPTION 'Order status incompatible with workflow' USING ERRCODE='23514';
    END IF;
    IF TG_TABLE_NAME='orders' AND TG_OP='UPDATE' THEN
      RETURN NULL;
    END IF;
    IF NOT (CASE
       WHEN step='SUBMITTED' THEN status='PENDING'
       WHEN step='FINISHED' THEN status IN ('CANCELLED','REJECTED')
       WHEN kind='INFORMATION' THEN status='NEEDS_INFO'
       ELSE status IN ('UNDER_REVIEW','APPROVED','IN_PROGRESS','COMPLETED') END)
    THEN RAISE EXCEPTION 'Order status incompatible with workflow' USING ERRCODE='23514'; END IF;
    RETURN NULL;
   END $fn$;
 END IF;
 IF to_regclass('order_checklist_items') IS NOT NULL THEN
   CREATE OR REPLACE FUNCTION odms_check_item_model() RETURNS trigger LANGUAGE plpgsql AS $fn$
   BEGIN
    IF TG_TABLE_NAME='order_checklist_revisions' THEN
      IF TG_OP='UPDATE' AND OLD.scope_revision_id IS NOT NULL THEN
        RAISE EXCEPTION 'Frozen revision' USING ERRCODE='23514';
      END IF;
      IF (NEW.scope_revision_id IS NOT NULL) IS DISTINCT FROM
        (SELECT checklist_model='OBJECT_BASED' FROM orders WHERE id=NEW.order_id) THEN
        RAISE EXCEPTION 'Checklist model mismatch' USING ERRCODE='23514';
      END IF;
      RETURN NEW;
    END IF;
    IF TG_OP='UPDATE' AND OLD.scope_revision_id IS NOT NULL THEN
      IF NEW.order_id IS DISTINCT FROM OLD.order_id
         OR NEW.checklist_revision IS DISTINCT FROM OLD.checklist_revision
         OR NEW.scope_revision_id IS DISTINCT FROM OLD.scope_revision_id
         OR NEW.object_id IS DISTINCT FROM OLD.object_id
         OR NEW.item_key IS DISTINCT FROM OLD.item_key THEN
        RAISE EXCEPTION 'Frozen revision' USING ERRCODE='23514';
      END IF;
    END IF;
    IF (NEW.source_type <> 'CUSTOMER_CUSTOM' OR NEW.object_id IS NOT NULL)
      AND (NEW.scope_revision_id IS NOT NULL) IS DISTINCT FROM
      (SELECT checklist_model='OBJECT_BASED' FROM orders WHERE id=NEW.order_id) THEN
      RAISE EXCEPTION 'Checklist model mismatch' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
   END $fn$;
 END IF;
 IF to_regproc('odms_validate_live_order') IS NOT NULL
    AND to_regclass('order_scope_heads') IS NOT NULL
    AND to_regclass('order_custom_checklist_requests') IS NOT NULL THEN
   CREATE OR REPLACE FUNCTION odms_validate_live_order(k character varying) RETURNS void LANGUAGE plpgsql AS $fn$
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
    OR EXISTS (
      SELECT FROM (
        SELECT (meta->>'objectId')::uuid object_id,(meta->>'itemKey')::uuid item_key
        FROM jsonb_array_elements(doc#>'{preview,tasks}') WITH ORDINALITY t(task,pos)
        JOIN jsonb_array_elements(doc->'checklists') WITH ORDINALITY m(meta,pos) USING(pos)
        WHERE EXISTS (SELECT FROM jsonb_array_elements(task->'sources') x WHERE (x->>'selected')::boolean)
      ) expected FULL JOIN (
        SELECT object_id,item_key FROM order_checklist_items
        WHERE scope_revision_id=sid AND source_type<>'CUSTOMER_CUSTOM'
      ) actual USING(object_id,item_key)
      WHERE expected.item_key IS NULL OR actual.item_key IS NULL)
    THEN RAISE EXCEPTION 'Incomplete order scope or checklist projection' USING ERRCODE='23514'; END IF;
   END $fn$;
 END IF;
 INSERT INTO order_flight_area_reviews(id, order_id, created_at, version, legal_review_status)
 SELECT gen_random_uuid()::text, o.id, now(), 0, 'NOT_REVIEWED'
 FROM orders o
 WHERE NOT EXISTS (SELECT 1 FROM order_flight_area_reviews r WHERE r.order_id = o.id);

 INSERT INTO order_flight_compliance(id, order_id, created_at, version, monitoring_authorization_confirmed)
 SELECT gen_random_uuid()::text, o.id, now(), 0, false
 FROM orders o
 WHERE NOT EXISTS (SELECT 1 FROM order_flight_compliance c WHERE c.order_id = o.id);

 INSERT INTO order_execution_plans(id, order_id, status, revision, version, created_at)
 SELECT gen_random_uuid()::text, o.id, 'DRAFT', 0, 0, now()
 FROM orders o
 WHERE NOT EXISTS (SELECT 1 FROM order_execution_plans p WHERE p.order_id = o.id);

 UPDATE order_checklist_items
 SET custom_guidance = NULL, guidance_version = 0, execution_steps_snapshot = NULL
 WHERE id LIKE 'obj-cust:%'
   AND guidance_updated_by IS NULL
   AND guidance_confirmed_version IS NULL
   AND guidance_version = 1;

 IF to_regclass('monitoring_object_field_definitions') IS NOT NULL THEN
   UPDATE monitoring_object_field_definitions
   SET minimum = COALESCE(minimum, 0),
       maximum = 120
   WHERE code IN ('HEIGHT', 'TREE_HEIGHT') AND (maximum IS NULL OR maximum > 120);
 END IF;

 IF to_regclass('review_region_policies') IS NOT NULL THEN
   UPDATE review_region_policies
   SET max_monitoring_area_m2 = 200000
   WHERE max_monitoring_area_m2 > 200000;
 END IF;

 IF to_regclass('services') IS NOT NULL
    AND to_regclass('object_service_profiles') IS NOT NULL
    AND to_regclass('monitoring_object_type_services') IS NOT NULL
    AND to_regclass('monitoring_object_types') IS NOT NULL THEN
   UPDATE services
   SET is_active = false, updated_at = now()
   WHERE code IN ('PHOTO_CAPTURE', 'VIDEO_RECORDING', 'PHOTO_AND_VIDEO', 'PHOTO_VIDEO_REPORT')
     AND is_active = true;

   UPDATE services
   SET is_active = true, updated_at = now()
   WHERE code IN ('CONSTRUCTION_MONITORING', 'FACTORY_INSPECTION', 'AREA_MONITORING', 'FOREST_MONITORING')
     AND is_active = false;

   IF to_regclass('deliverable_types') IS NOT NULL AND to_regclass('service_deliverables') IS NOT NULL THEN
     UPDATE deliverable_types
     SET is_active = false, updated_at = now()
     WHERE (upper(coalesce(default_format, '')) = 'REPORT' OR lower(name) = lower('Báo cáo kết quả'))
       AND is_active = true;

     DELETE FROM service_deliverables sd
     USING deliverable_types dt
     WHERE sd.deliverable_type_id = dt.id
       AND (upper(coalesce(dt.default_format, '')) = 'REPORT' OR lower(dt.name) = lower('Báo cáo kết quả'));
   END IF;

   UPDATE object_service_profiles
   SET active = false, pilot = false
   WHERE code NOT IN ('AREA_MONITORING', 'CONSTRUCTION_PROGRESS', 'EXTERIOR_INSPECTION', 'FOREST_MONITORING')
     AND (active = true OR pilot = true);

   WITH restored(profile_code, service_code, vi) AS (VALUES
     ('AREA_MONITORING', 'AREA_MONITORING', 'Giám sát khu vực'),
     ('CONSTRUCTION_PROGRESS', 'CONSTRUCTION_MONITORING', 'Giám sát công trình'),
     ('EXTERIOR_INSPECTION', 'FACTORY_INSPECTION', 'Kiểm tra nhà xưởng'),
     ('FOREST_MONITORING', 'FOREST_MONITORING', 'Giám sát rừng')
   )
   UPDATE object_service_profiles p
   SET catalog_service_id = s.id,
       name_vi = r.vi,
       pilot = true,
       active = true
   FROM restored r
   JOIN services s ON s.code = r.service_code
   WHERE p.code = r.profile_code;

   INSERT INTO monitoring_object_type_services(object_type_code, service_id, compatibility, display_order)
   SELECT t.code, p.id, 'AVAILABLE',
          CASE p.code
            WHEN 'AREA_MONITORING' THEN 1
            WHEN 'CONSTRUCTION_PROGRESS' THEN 2
            WHEN 'EXTERIOR_INSPECTION' THEN 3
            ELSE 4
          END
   FROM monitoring_object_types t
   JOIN object_service_profiles p ON p.code IN ('AREA_MONITORING', 'CONSTRUCTION_PROGRESS', 'EXTERIOR_INSPECTION', 'FOREST_MONITORING')
   ON CONFLICT (object_type_code, service_id) DO UPDATE
   SET compatibility = 'AVAILABLE',
       display_order = EXCLUDED.display_order;

   IF to_regclass('order_service_settings') IS NOT NULL THEN
     UPDATE order_service_settings
     SET default_service_id = (SELECT id FROM object_service_profiles WHERE code = 'AREA_MONITORING')
     WHERE singleton
       AND (default_service_id IS NULL
            OR default_service_id NOT IN (SELECT id FROM object_service_profiles WHERE active = true));
   END IF;
 END IF;

 IF to_regclass('monitoring_object_type_fields') IS NOT NULL
    AND to_regclass('monitoring_object_types') IS NOT NULL
    AND to_regclass('monitoring_object_field_definitions') IS NOT NULL THEN
   IF EXISTS (SELECT 1 FROM monitoring_object_field_definitions WHERE code = 'HEIGHT') THEN
     INSERT INTO monitoring_object_type_fields(type_code, field_code, required, position)
     SELECT t.code, 'HEIGHT', true,
            coalesce((SELECT max(tf.position) + 1 FROM monitoring_object_type_fields tf WHERE tf.type_code = t.code), 0)
     FROM monitoring_object_types t
     WHERE NOT EXISTS (
         SELECT 1 FROM monitoring_object_type_fields tf
         WHERE tf.type_code = t.code AND tf.field_code IN ('HEIGHT', 'TREE_HEIGHT')
       );

     UPDATE monitoring_object_type_fields
     SET required = true
     WHERE field_code IN ('HEIGHT', 'TREE_HEIGHT') AND required = false;
   END IF;
 END IF;
END $$;
