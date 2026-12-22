-- M2. Keep the exact V1/V2 predicate and replace the recovery key atomically.
DO $$
DECLARE old_check text;
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_drafts'::regclass AND conname='odms_v3_size') THEN
   SELECT pg_get_expr(conbin,conrelid) INTO STRICT old_check FROM pg_constraint
    WHERE conrelid='order_drafts'::regclass AND conname='order_drafts_versioned_body';
   ALTER TABLE order_drafts DROP CONSTRAINT order_drafts_versioned_body;
   EXECUTE format($ddl$ALTER TABLE order_drafts ADD CONSTRAINT order_drafts_versioned_body CHECK ((
     ((%s) AND NOT body ?| ARRAY['checklists','checklistConfigVersion','choices','baseline','preview'])
     OR (schema_version=3 AND body->'schemaVersion'='3'::jsonb AND body->>'step' IN ('CHECKLISTS','CHECKLISTS_READY')
       AND jsonb_typeof(body->'objects')='array' AND jsonb_typeof(body->'area')='object'
       AND jsonb_typeof(body->'serviceApplications')='array' AND jsonb_typeof(body->'pairReasons')='array'
       AND jsonb_typeof(body->'customServiceRequests')='array' AND jsonb_typeof(body->'choices')='array'
       AND jsonb_typeof(body->'checklists')='array' AND jsonb_typeof(body->'baseline')='object'
       AND jsonb_typeof(body->'preview')='object'
       AND jsonb_typeof(body->'catalogVersion')='number' AND body->>'catalogVersion' ~ '^[1-9][0-9]*$'
       AND jsonb_typeof(body->'serviceConfigVersion')='number' AND body->>'serviceConfigVersion' ~ '^[1-9][0-9]*$'
       AND jsonb_typeof(body->'checklistConfigVersion')='number' AND body->>'checklistConfigVersion' ~ '^[1-9][0-9]*$')
   ) IS TRUE)$ddl$,old_check);
   ALTER TABLE order_drafts ADD CONSTRAINT odms_v3_size CHECK(schema_version<>3 OR octet_length(body::text)<=2097152);
 END IF;
 IF NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid='order_draft_recovery_points'::regclass AND attname='point_id' AND NOT attisdropped) THEN
   ALTER TABLE order_draft_recovery_points ADD COLUMN point_id uuid NOT NULL DEFAULT gen_random_uuid();
   ALTER TABLE order_draft_recovery_files ADD COLUMN point_id uuid;
   UPDATE order_draft_recovery_files f SET point_id=p.point_id FROM order_draft_recovery_points p WHERE p.draft_id=f.draft_id;
   IF EXISTS (SELECT FROM order_draft_recovery_files WHERE point_id IS NULL) THEN RAISE EXCEPTION 'Orphan recovery file'; END IF;
   ALTER TABLE order_draft_recovery_files ALTER COLUMN point_id SET NOT NULL,
     DROP CONSTRAINT order_draft_recovery_files_draft_id_fkey, DROP CONSTRAINT order_draft_recovery_files_pkey;
   ALTER TABLE order_draft_recovery_points DROP CONSTRAINT order_draft_recovery_points_pkey,
     DROP CONSTRAINT order_draft_recovery_points_schema_version_check,
     DROP CONSTRAINT order_draft_recovery_points_body_check,
     ADD PRIMARY KEY(point_id), ADD UNIQUE(draft_id,point_id), ADD UNIQUE(draft_id,result_version),
     ADD CHECK ((schema_version IN (2,3) AND body->'schemaVersion'=to_jsonb(schema_version)) IS TRUE);
   ALTER TABLE order_draft_recovery_files ADD PRIMARY KEY(point_id,file_id),
     ADD FOREIGN KEY(draft_id,point_id) REFERENCES order_draft_recovery_points(draft_id,point_id) ON DELETE CASCADE;
 END IF;
END $$;
-- Old V2 code inserts only draft_id and file_id after clearing its previous recovery point.
CREATE OR REPLACE FUNCTION odms_pin_recovery_file() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.point_id IS NULL THEN
   SELECT point_id INTO STRICT NEW.point_id FROM order_draft_recovery_points
   WHERE draft_id=NEW.draft_id AND schema_version=2;
 END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER odms_pin_recovery_file BEFORE INSERT ON order_draft_recovery_files
FOR EACH ROW EXECUTE FUNCTION odms_pin_recovery_file();
