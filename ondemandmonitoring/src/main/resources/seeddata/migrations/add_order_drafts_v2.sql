-- M02. Installed in the catalog transaction. Validate in place without rewriting V1.
DO $$
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_drafts'::regclass
                AND conname='order_drafts_versioned_body') THEN
   ALTER TABLE order_drafts DROP CONSTRAINT IF EXISTS order_drafts_body_check,
     ADD CONSTRAINT order_drafts_versioned_body CHECK ((
       jsonb_typeof(body)='object' AND jsonb_typeof(body->'objects')='array' AND (
        (schema_version=1 AND body->>'step' IN ('OBJECTS','READY')
          AND NOT (body ?| ARRAY['serviceApplications','customServiceRequests','pairReasons','serviceConfigVersion'])
          AND (NOT body ? 'schemaVersion' OR body->'schemaVersion'='1'::jsonb))
        OR
        (schema_version=2 AND body->'schemaVersion'='2'::jsonb
          AND body->>'step' IN ('OBJECTS','READY','SERVICES','SERVICES_READY')
          AND jsonb_typeof(body->'serviceConfigVersion')='number'
          AND body->>'serviceConfigVersion' ~ '^[1-9][0-9]*$'
          AND jsonb_typeof(body->'serviceApplications')='array'
          AND jsonb_typeof(body->'customServiceRequests')='array'
          AND jsonb_typeof(body->'pairReasons')='array')
       )
     ) IS TRUE);
 END IF;
END $$;
