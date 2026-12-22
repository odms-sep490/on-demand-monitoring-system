-- M04. A revision owns its frozen service metadata. Older rows stay untouched.
ALTER TABLE order_scope_revisions ADD COLUMN IF NOT EXISTS service_snapshot jsonb;
ALTER TABLE order_scope_revisions ADD COLUMN IF NOT EXISTS fingerprint_version smallint NOT NULL DEFAULT 1;
DO $$
BEGIN
 IF EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_scope_object_photos'::regclass
            AND contype='p' AND cardinality(conkey)=2) THEN
   ALTER TABLE order_scope_object_photos DROP CONSTRAINT order_scope_object_photos_pkey,
     ADD PRIMARY KEY(revision_id,object_id,file_id);
 END IF;
END $$;
CREATE INDEX IF NOT EXISTS scope_object_photo_file ON order_scope_object_photos(file_id);
CREATE TABLE IF NOT EXISTS order_service_request_ids (
 request_id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, UNIQUE(order_id,request_id)
);
CREATE TABLE IF NOT EXISTS order_service_application_ids (
 application_id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, selection_key text NOT NULL,
 UNIQUE(order_id,application_id,selection_key)
);
CREATE TABLE IF NOT EXISTS order_custom_service_requests (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, request_id uuid NOT NULL, request jsonb NOT NULL,
 PRIMARY KEY(revision_id,request_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(order_id,request_id) REFERENCES order_service_request_ids(order_id,request_id),
 CHECK ((request->>'requestId')::uuid IS NOT DISTINCT FROM request_id)
);
CREATE TABLE IF NOT EXISTS order_object_services (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, application_id uuid NOT NULL, object_id uuid NOT NULL,
 source_type text NOT NULL, service_id uuid, custom_request_id uuid, application jsonb NOT NULL,
 selection_key text GENERATED ALWAYS AS (source_type||':'||coalesce(service_id,custom_request_id)::text) STORED,
 PRIMARY KEY(revision_id,application_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(order_id,application_id,selection_key) REFERENCES order_service_application_ids(order_id,application_id,selection_key),
 FOREIGN KEY(revision_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(revision_id,custom_request_id) REFERENCES order_custom_service_requests(revision_id,request_id),
 CHECK ((source_type='CATALOG' AND service_id IS NOT NULL AND custom_request_id IS NULL)
     OR (source_type='CUSTOM' AND service_id IS NULL AND custom_request_id IS NOT NULL)),
 CHECK ((application->>'applicationId')::uuid IS NOT DISTINCT FROM application_id
    AND (application->>'objectId')::uuid IS NOT DISTINCT FROM object_id
    AND application->>'sourceType' IS NOT DISTINCT FROM source_type
    AND (application->>'serviceId')::uuid IS NOT DISTINCT FROM service_id
    AND (application->>'customRequestId')::uuid IS NOT DISTINCT FROM custom_request_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS scope_catalog_once ON order_object_services(revision_id,object_id,service_id) WHERE service_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS scope_request_once ON order_object_services(revision_id,object_id,custom_request_id) WHERE custom_request_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS scope_service_history ON order_object_services(order_id,object_id,revision_id);
CREATE INDEX IF NOT EXISTS scope_service_lookup ON order_object_services(service_id,revision_id);
CREATE TABLE IF NOT EXISTS order_object_service_deliverables (
 revision_id uuid NOT NULL, application_id uuid NOT NULL, output_id uuid NOT NULL,
 snapshot jsonb NOT NULL, source_type text NOT NULL CHECK(source_type IN ('CATALOG','CUSTOM')),
 PRIMARY KEY(revision_id,application_id,output_id),
 FOREIGN KEY(revision_id,application_id) REFERENCES order_object_services(revision_id,application_id),
 CHECK ((snapshot->>'id')::uuid IS NOT DISTINCT FROM output_id)
);
CREATE TABLE IF NOT EXISTS order_object_service_focus_points (
 revision_id uuid NOT NULL, application_id uuid NOT NULL, point_id uuid NOT NULL, description text,
 sort_index int NOT NULL CHECK(sort_index>=0), location public.geometry(Point,4326) NOT NULL,
 PRIMARY KEY(revision_id,point_id), UNIQUE(revision_id,application_id,sort_index),
 FOREIGN KEY(revision_id,application_id) REFERENCES order_object_services(revision_id,application_id)
);
CREATE OR REPLACE FUNCTION odms_check_service_point() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NOT EXISTS (SELECT FROM order_object_services a JOIN order_monitoring_object_versions v USING(revision_id,object_id)
   WHERE a.revision_id=NEW.revision_id AND a.application_id=NEW.application_id AND ST_Covers(v.boundary,NEW.location))
 THEN RAISE EXCEPTION 'Point outside service object' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER scope_service_point BEFORE INSERT OR UPDATE ON order_object_service_focus_points
 FOR EACH ROW EXECUTE FUNCTION odms_check_service_point();
CREATE TABLE IF NOT EXISTS order_object_service_photos (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, application_id uuid NOT NULL, file_id uuid NOT NULL,
 PRIMARY KEY(revision_id,application_id,file_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(revision_id,application_id) REFERENCES order_object_services(revision_id,application_id),
 FOREIGN KEY(order_id,file_id) REFERENCES order_scope_files(order_id,file_id),
 FOREIGN KEY(revision_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id)
);
CREATE TABLE IF NOT EXISTS order_custom_service_request_photos (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, request_id uuid NOT NULL, file_id uuid NOT NULL,
 PRIMARY KEY(revision_id,request_id,file_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(revision_id,request_id) REFERENCES order_custom_service_requests(revision_id,request_id),
 FOREIGN KEY(order_id,file_id) REFERENCES order_scope_files(order_id,file_id),
 FOREIGN KEY(revision_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id)
);
CREATE INDEX IF NOT EXISTS scope_application_file ON order_object_service_photos(file_id);
CREATE INDEX IF NOT EXISTS scope_request_file ON order_custom_service_request_photos(file_id);

-- Submitted revisions are append-only. Do not affect legacy updates or file promotion.
CREATE OR REPLACE FUNCTION odms_reject_service_history_edit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 RAISE EXCEPTION 'Submitted service scope is immutable' USING ERRCODE='23514';
END $$;
CREATE OR REPLACE TRIGGER scope_services_frozen BEFORE UPDATE OR DELETE ON order_scope_revisions
 FOR EACH ROW WHEN (OLD.fingerprint_version=2) EXECUTE FUNCTION odms_reject_service_history_edit();
DO $$
DECLARE tab text;
BEGIN
 FOREACH tab IN ARRAY ARRAY['order_object_services','order_custom_service_requests',
     'order_object_service_deliverables','order_object_service_focus_points',
     'order_object_service_photos','order_custom_service_request_photos'] LOOP
   EXECUTE format('CREATE OR REPLACE TRIGGER service_history_frozen BEFORE UPDATE OR DELETE ON %I
                   FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit()',tab);
 END LOOP;
END $$;
