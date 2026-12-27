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
    IF TG_OP='UPDATE' AND OLD.scope_revision_id IS NOT NULL THEN
      IF TG_TABLE_NAME='order_checklist_revisions'
         OR NEW.order_id IS DISTINCT FROM OLD.order_id
         OR NEW.checklist_revision IS DISTINCT FROM OLD.checklist_revision
         OR NEW.scope_revision_id IS DISTINCT FROM OLD.scope_revision_id
         OR NEW.object_id IS DISTINCT FROM OLD.object_id
         OR NEW.item_key IS DISTINCT FROM OLD.item_key THEN
        RAISE EXCEPTION 'Frozen revision' USING ERRCODE='23514';
      END IF;
    END IF;
    IF (NEW.scope_revision_id IS NOT NULL) IS DISTINCT FROM
      (SELECT checklist_model='OBJECT_BASED' FROM orders WHERE id=NEW.order_id) THEN
      RAISE EXCEPTION 'Checklist model mismatch' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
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
END $$;
