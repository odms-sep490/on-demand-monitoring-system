-- P4-13. Run after P4-10. No conversion or backfill of historical items.
ALTER TABLE orders ADD COLUMN IF NOT EXISTS checklist_model text NOT NULL DEFAULT 'LEGACY'
 CHECK(checklist_model IN ('LEGACY','OBJECT_BASED'));
ALTER TABLE order_checklist_revisions
 ADD COLUMN IF NOT EXISTS scope_revision_id uuid,
 ADD COLUMN IF NOT EXISTS snapshot jsonb,
 ADD COLUMN IF NOT EXISTS draft_id uuid,
 ADD COLUMN IF NOT EXISTS draft_version bigint,
 ADD COLUMN IF NOT EXISTS operation_id uuid;
ALTER TABLE order_checklist_items ADD COLUMN IF NOT EXISTS item_key uuid,
 ADD COLUMN IF NOT EXISTS scope_revision_id uuid, ADD COLUMN IF NOT EXISTS object_id uuid;
ALTER TABLE order_checklist_items DROP CONSTRAINT IF EXISTS uk_order_checklist_source;
CREATE UNIQUE INDEX IF NOT EXISTS uk_order_checklist_source ON order_checklist_items(order_id,checklist_revision,source_checklist_id)
 WHERE item_key IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_order_checklist_key ON order_checklist_items(order_id,checklist_revision,item_key);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_snapshot_operation ON order_checklist_revisions(draft_id,operation_id);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_snapshot_draft ON order_checklist_revisions(draft_id,draft_version);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_snapshot_scope ON order_checklist_revisions(scope_revision_id);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_revision_pair ON order_checklist_revisions(order_id,revision,scope_revision_id);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_item_pair ON order_checklist_items(order_id,checklist_revision,id);
CREATE UNIQUE INDEX IF NOT EXISTS checklist_scope_key ON order_checklist_items(scope_revision_id,object_id,item_key);

DO $$
DECLARE c text;
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conname='checklist_scope_fk' AND conrelid='order_checklist_revisions'::regclass) THEN
   ALTER TABLE orders ADD CONSTRAINT checklist_model_service CHECK (checklist_model='LEGACY' OR service_model='OBJECT_SERVICES');
   ALTER TABLE order_checklist_revisions ADD CONSTRAINT checklist_scope_fk FOREIGN KEY(order_id,scope_revision_id)
     REFERENCES order_scope_revisions(order_id,id),
     ADD CHECK(num_nonnulls(scope_revision_id,snapshot,draft_id,draft_version,operation_id) IN (0,5)),
     ADD CHECK(scope_revision_id IS NULL OR (snapshot->>'schemaVersion'='3' AND snapshot->>'step'='CHECKLISTS_READY' AND draft_version>0) IS TRUE);
   FOR c IN SELECT conname FROM pg_constraint WHERE conrelid='order_checklist_items'::regclass AND contype='c'
     AND pg_get_constraintdef(oid) LIKE '%source_checklist_id%' AND pg_get_constraintdef(oid) LIKE '%display_order%'
   LOOP EXECUTE format('ALTER TABLE order_checklist_items DROP CONSTRAINT %I',c); END LOOP;
   ALTER TABLE order_checklist_items ADD CHECK(display_order>=0 AND (
       (source_type IN ('SERVICE_TEMPLATE','CUSTOMER_SELECTED') AND (source_checklist_id IS NOT NULL OR item_key IS NOT NULL))
       OR (source_type='CUSTOMER_CUSTOM' AND source_checklist_id IS NULL))),
     ADD CHECK(num_nonnulls(item_key,object_id,scope_revision_id) IN (0,3)),
     ADD FOREIGN KEY(order_id,checklist_revision,scope_revision_id) REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id),
     ADD FOREIGN KEY(scope_revision_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id);
 END IF;
END $$;
CREATE TABLE IF NOT EXISTS order_checklist_item_sources(
 scope_id uuid NOT NULL REFERENCES order_checklist_revisions(scope_revision_id),
 object_id uuid NOT NULL, application_id uuid NOT NULL, code text NOT NULL, item_key uuid,
 source jsonb NOT NULL, policy jsonb NOT NULL, original jsonb NOT NULL,
 PRIMARY KEY(scope_id,application_id,code),
 CHECK((source->>'selected')::boolean IS NOT DISTINCT FROM (item_key IS NOT NULL)),
 FOREIGN KEY(scope_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id),
 FOREIGN KEY(scope_id,object_id,item_key) REFERENCES order_checklist_items(scope_revision_id,object_id,item_key)
);
CREATE TABLE IF NOT EXISTS order_checklist_evidence_requirements(
 scope_id uuid NOT NULL, object_id uuid NOT NULL, item_key uuid NOT NULL, group_key text NOT NULL, requirement jsonb NOT NULL,
 PRIMARY KEY(scope_id,item_key,group_key),
 FOREIGN KEY(scope_id,object_id,item_key) REFERENCES order_checklist_items(scope_revision_id,object_id,item_key)
);
CREATE TABLE IF NOT EXISTS order_checklist_poi_requirements(
 scope_id uuid NOT NULL, object_id uuid NOT NULL,item_key uuid NOT NULL,poi_id uuid NOT NULL,requirement jsonb NOT NULL,
 PRIMARY KEY(scope_id,item_key,poi_id),
 FOREIGN KEY(scope_id,object_id,item_key) REFERENCES order_checklist_items(scope_revision_id,object_id,item_key),
 FOREIGN KEY(scope_id,object_id,poi_id) REFERENCES order_monitoring_poi_versions(revision_id,object_id,poi_id)
);
CREATE TABLE IF NOT EXISTS order_custom_checklist_requests(
 scope_id uuid NOT NULL REFERENCES order_checklist_revisions(scope_revision_id),
 request_id uuid NOT NULL, request jsonb NOT NULL, PRIMARY KEY(scope_id,request_id)
);
CREATE TABLE IF NOT EXISTS order_custom_checklist_targets(
 scope_id uuid NOT NULL,request_id uuid NOT NULL,position integer NOT NULL,object_id uuid,application_id uuid,
 poi_id uuid,code text,target jsonb NOT NULL,PRIMARY KEY(scope_id,request_id,position),
 FOREIGN KEY(scope_id,request_id) REFERENCES order_custom_checklist_requests(scope_id,request_id),
 FOREIGN KEY(scope_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(scope_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id),
 FOREIGN KEY(scope_id,object_id,poi_id) REFERENCES order_monitoring_poi_versions(revision_id,object_id,poi_id),
 FOREIGN KEY(scope_id,application_id,code) REFERENCES order_checklist_item_sources(scope_id,application_id,code)
);
CREATE TABLE IF NOT EXISTS order_checklist_reference_links(
 scope_id uuid NOT NULL REFERENCES order_checklist_revisions(scope_revision_id),file_id uuid NOT NULL,position integer NOT NULL,
 object_id uuid NOT NULL,application_id uuid,code text,poi_id uuid,request_id uuid,link jsonb NOT NULL,
 PRIMARY KEY(scope_id,file_id,position),
 FOREIGN KEY(scope_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id),
 FOREIGN KEY(scope_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(scope_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id),
 FOREIGN KEY(scope_id,application_id,code) REFERENCES order_checklist_item_sources(scope_id,application_id,code),
 FOREIGN KEY(scope_id,object_id,poi_id) REFERENCES order_monitoring_poi_versions(revision_id,object_id,poi_id),
 FOREIGN KEY(scope_id,request_id) REFERENCES order_custom_checklist_requests(scope_id,request_id)
);
CREATE TABLE IF NOT EXISTS order_checklist_item_lineage(
 order_id varchar(255) NOT NULL,from_revision bigint NOT NULL,from_id varchar(255) NOT NULL,
 to_revision bigint NOT NULL,to_id varchar(255) NOT NULL,relation text NOT NULL,
 PRIMARY KEY(from_id,to_id),CHECK(from_revision<to_revision),
 CHECK(relation IN ('CONTINUED','SPLIT','MERGED','REPLACED','RESTORED')),
 FOREIGN KEY(order_id,from_revision,from_id) REFERENCES order_checklist_items(order_id,checklist_revision,id),
 FOREIGN KEY(order_id,to_revision,to_id) REFERENCES order_checklist_items(order_id,checklist_revision,id)
);
CREATE OR REPLACE FUNCTION odms_check_item_model() RETURNS trigger LANGUAGE plpgsql AS $$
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
END $$;
CREATE OR REPLACE FUNCTION odms_check_snapshot_head() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE k varchar;
BEGIN
 k:=coalesce(to_jsonb(NEW)->>TG_ARGV[0],to_jsonb(OLD)->>TG_ARGV[0]);
 IF EXISTS(SELECT FROM orders o WHERE o.id=k AND o.checklist_model='OBJECT_BASED'
    AND NOT EXISTS(SELECT FROM order_scope_heads h JOIN order_checklist_revisions r
      ON r.order_id=h.order_id AND r.scope_revision_id=h.current_id
      WHERE h.order_id=o.id AND r.revision=o.checklist_revision)) THEN
    RAISE EXCEPTION 'Checklist and scope heads do not agree' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE OR REPLACE TRIGGER checklist_model_fixed BEFORE UPDATE OF checklist_model ON orders
 FOR EACH ROW WHEN (OLD.checklist_model IS DISTINCT FROM NEW.checklist_model)
 EXECUTE FUNCTION odms_reject_service_history_edit();
DROP TRIGGER IF EXISTS checklist_order_head ON orders;
CREATE CONSTRAINT TRIGGER checklist_order_head AFTER INSERT OR UPDATE OF checklist_revision ON orders
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_check_snapshot_head('id');
DROP TRIGGER IF EXISTS checklist_scope_head ON order_scope_heads;
CREATE CONSTRAINT TRIGGER checklist_scope_head AFTER INSERT OR UPDATE OR DELETE ON order_scope_heads
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_check_snapshot_head('order_id');
DO $$
DECLARE tab text;
BEGIN
 FOREACH tab IN ARRAY ARRAY['order_checklist_revisions','order_checklist_items'] LOOP
   EXECUTE format('CREATE OR REPLACE TRIGGER check_item_model BEFORE INSERT OR UPDATE ON %I
    FOR EACH ROW EXECUTE FUNCTION odms_check_item_model()',tab);
   EXECUTE format('CREATE OR REPLACE TRIGGER block_snapshot_delete BEFORE DELETE ON %I
    FOR EACH ROW WHEN (OLD.scope_revision_id IS NOT NULL) EXECUTE FUNCTION odms_reject_service_history_edit()',tab);
 END LOOP;
 FOREACH tab IN ARRAY ARRAY['order_checklist_item_sources','order_custom_checklist_requests','order_custom_checklist_targets',
   'order_checklist_evidence_requirements','order_checklist_poi_requirements','order_checklist_reference_links','order_checklist_item_lineage']
 LOOP
  EXECUTE format('CREATE OR REPLACE TRIGGER checklist_history_frozen BEFORE UPDATE OR DELETE ON %I
   FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit()',tab);
 END LOOP;
END $$;
