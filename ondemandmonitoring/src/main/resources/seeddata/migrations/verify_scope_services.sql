-- M04. Each set comparison is scoped to a single revision, including historical versions.
DO $$
BEGIN
 IF EXISTS (
   SELECT FROM order_scope_revisions r
   WHERE (r.fingerprint_version=2) IS DISTINCT FROM coalesce(r.body->>'schemaVersion'='2',false)
      OR (r.fingerprint_version=2 AND (r.service_snapshot IS NULL OR
         r.service_snapshot->>'configVersion' IS DISTINCT FROM r.body->>'serviceConfigVersion'))
 ) THEN RAISE EXCEPTION 'Missing service manifest'; END IF;
 IF EXISTS (
   WITH expected AS (
     SELECT id revision_id,a AS data FROM order_scope_revisions,
       jsonb_array_elements(body->'serviceApplications') a WHERE fingerprint_version=2
     UNION ALL
     SELECT id,q FROM order_scope_revisions,jsonb_array_elements(body->'customServiceRequests') q WHERE fingerprint_version=2
   ), actual AS (
     SELECT revision_id,application FROM order_object_services
     UNION ALL SELECT revision_id,request FROM order_custom_service_requests
   )
   (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual)
   UNION ALL
   (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected)
 ) THEN RAISE EXCEPTION 'Service or request differs from submitted scope'; END IF;
 IF EXISTS (
   SELECT FROM order_object_services a JOIN order_scope_revisions r ON r.id=a.revision_id
   LEFT JOIN LATERAL (SELECT r.service_snapshot->'applications'->a.application_id::text meta) x ON true
   WHERE meta IS NULL OR (meta->'service'->>'id')::uuid IS DISTINCT FROM a.service_id
      OR jsonb_array_length(a.application->'outputIds')<>(SELECT count(*) FROM order_object_service_deliverables d
        WHERE d.revision_id=a.revision_id AND d.application_id=a.application_id AND d.source_type=a.source_type
          AND (a.application->'outputIds') ? d.output_id::text AND (meta->'outputs') @> jsonb_build_array(d.snapshot))
      OR jsonb_array_length(a.application->'focusPoints')<>(SELECT count(*) FROM order_object_service_focus_points p
        JOIN LATERAL jsonb_array_elements(a.application->'focusPoints') pt ON pt->>'id'=p.point_id::text
        WHERE p.revision_id=a.revision_id AND p.application_id=a.application_id AND p.sort_index=(pt->>'position')::int
          AND p.description IS NOT DISTINCT FROM pt->>'description'
          AND ST_X(p.location)=(pt->>'longitude')::float8 AND ST_Y(p.location)=(pt->>'latitude')::float8)
 ) THEN RAISE EXCEPTION 'Invalid service metadata, output or point'; END IF;
 IF EXISTS (
   WITH expected AS (
     SELECT revision_id,application_id AS target,f::uuid file_id,'app' kind FROM order_object_services,
       jsonb_array_elements_text(application->'referenceIds') f
     UNION ALL SELECT revision_id,request_id,f::uuid,'request' FROM order_custom_service_requests,
       jsonb_array_elements_text(request->'referenceIds') f
     UNION ALL SELECT revision_id,object_id,f::uuid,'object' FROM order_monitoring_object_versions,
       jsonb_array_elements_text(item->'referenceIds') f
   ), actual AS (
     SELECT revision_id,application_id,file_id,'app' FROM order_object_service_photos
     UNION ALL SELECT revision_id,request_id,file_id,'request' FROM order_custom_service_request_photos
     UNION ALL SELECT revision_id,object_id,file_id,'object' FROM order_scope_object_photos
   )
   (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual)
   UNION ALL (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected)
 ) THEN RAISE EXCEPTION 'Photo target mismatch'; END IF;
END $$;
