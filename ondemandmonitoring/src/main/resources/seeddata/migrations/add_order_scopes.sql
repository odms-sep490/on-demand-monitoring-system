-- Sidecar head keeps orders without a submitted scope unchanged.
CREATE TABLE IF NOT EXISTS order_scope_revisions (
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL,
 revision integer NOT NULL CHECK(revision>0),
 actor_id text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 reason text NOT NULL, fingerprint char(64) NOT NULL,
 area public.geometry(Polygon,4326) NOT NULL, point public.geometry(Point,4326) NOT NULL,
 body jsonb NOT NULL, catalog jsonb NOT NULL, assessment jsonb NOT NULL,
 report jsonb NOT NULL, changes jsonb NOT NULL,
 UNIQUE(order_id,revision), UNIQUE(order_id,id)
);
CREATE TABLE IF NOT EXISTS order_scope_heads (
 order_id varchar(255) PRIMARY KEY, current_id uuid NOT NULL,
 FOREIGN KEY(order_id,current_id) REFERENCES order_scope_revisions(order_id,id)
);
DO $$
BEGIN
 IF to_regclass(format('%I.orders',current_schema())) IS NOT NULL AND
 NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_scope_revisions'::regclass AND conname='scope_order_fk') THEN
  ALTER TABLE order_scope_revisions ADD CONSTRAINT scope_order_fk FOREIGN KEY(order_id) REFERENCES orders(id);
 END IF;
END $$;
CREATE TABLE IF NOT EXISTS order_monitoring_objects (
 object_id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, UNIQUE(order_id,object_id)
);
CREATE TABLE IF NOT EXISTS order_monitoring_object_versions (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, object_id uuid NOT NULL,
 parent_id uuid, sort_index int NOT NULL, item jsonb NOT NULL, origin jsonb,
 boundary public.geometry(Geometry,4326) NOT NULL, area_m2 double precision NOT NULL, perimeter_m double precision NOT NULL,
 PRIMARY KEY(revision_id,object_id), UNIQUE(revision_id,sort_index),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(order_id,object_id) REFERENCES order_monitoring_objects(order_id,object_id),
 FOREIGN KEY(revision_id,parent_id) REFERENCES order_monitoring_object_versions(revision_id,object_id) DEFERRABLE INITIALLY DEFERRED,
 CHECK(parent_id IS DISTINCT FROM object_id)
);
CREATE INDEX IF NOT EXISTS scope_object_history ON order_monitoring_object_versions(object_id,revision_id);
CREATE TABLE IF NOT EXISTS order_monitoring_object_relations (
 revision_id uuid NOT NULL, first_id uuid NOT NULL, second_id uuid NOT NULL,
 decision jsonb NOT NULL, explanation text, confirmed_by text,
 PRIMARY KEY(revision_id,first_id,second_id), CHECK(first_id<second_id),
 FOREIGN KEY(revision_id,first_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(revision_id,second_id) REFERENCES order_monitoring_object_versions(revision_id,object_id)
);
CREATE TABLE IF NOT EXISTS order_scope_submissions (
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, revision_id uuid NOT NULL,
 actor_id text NOT NULL, reason text NOT NULL, submitted_at timestamptz NOT NULL DEFAULT now(),
 draft_id uuid UNIQUE REFERENCES order_drafts(id), request_key uuid, request_hash char(64),
 UNIQUE(actor_id,request_key),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id)
);
CREATE INDEX IF NOT EXISTS scope_submission_history ON order_scope_submissions(order_id,submitted_at);
CREATE TABLE IF NOT EXISTS order_scope_files (
 file_id uuid PRIMARY KEY REFERENCES order_draft_references(file_id), order_id varchar(255) NOT NULL,
 permanent_key text UNIQUE, attempts integer NOT NULL DEFAULT 0, retry_at timestamptz DEFAULT now(),
 UNIQUE(order_id,file_id)
);
CREATE INDEX IF NOT EXISTS scope_copy_pending ON order_scope_files(retry_at) WHERE permanent_key IS NULL;
CREATE TABLE IF NOT EXISTS order_scope_object_photos (
 order_id varchar(255) NOT NULL,revision_id uuid NOT NULL, object_id uuid NOT NULL, file_id uuid NOT NULL,
 PRIMARY KEY(revision_id,file_id),
 FOREIGN KEY(revision_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(order_id,file_id) REFERENCES order_scope_files(order_id,file_id),
 FOREIGN KEY(revision_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id)
);

-- Validate the complete parent graph even when children are inserted before parents.
CREATE OR REPLACE FUNCTION odms_validate_scope_tree() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.parent_id IS NOT NULL AND EXISTS (
  WITH RECURSIVE parents(id) AS (
   SELECT NEW.parent_id
   UNION
   SELECT v.parent_id FROM order_monitoring_object_versions v JOIN parents p ON p.id=v.object_id
   WHERE v.revision_id=NEW.revision_id AND v.parent_id IS NOT NULL
  ) SELECT FROM parents WHERE id=NEW.object_id
 ) THEN RAISE EXCEPTION 'Cycle in scope revision' USING ERRCODE='23514'; END IF;
 RETURN NULL;
END $$;
DO $$
BEGIN
 IF NOT EXISTS (SELECT FROM pg_trigger WHERE tgrelid='order_monitoring_object_versions'::regclass AND tgname='scope_tree_check') THEN
  CREATE CONSTRAINT TRIGGER scope_tree_check AFTER INSERT OR UPDATE ON order_monitoring_object_versions
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_validate_scope_tree();
 END IF;
END $$;
