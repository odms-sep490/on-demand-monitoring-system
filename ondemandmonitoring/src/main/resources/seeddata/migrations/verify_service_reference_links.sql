-- Compare live V2 JSON and normalized file links. Expired drafts can be under cleanup.
BEGIN READ ONLY;
DO $$
BEGIN
 IF EXISTS (
   WITH live AS (
     SELECT id,body FROM order_drafts
     WHERE schema_version=2 AND status='ACTIVE' AND expires_at>now()
   ), apps AS (
     SELECT d.id,d.body,a,(a->>'objectId')::uuid obj
     FROM live d, jsonb_array_elements(d.body->'serviceApplications') a
   ), expected AS (
     SELECT id,obj,'APPLICATION' AS kind,(a->>'applicationId')::uuid AS scope,file::uuid
     FROM apps,jsonb_array_elements_text(a->'referenceIds') file
     UNION ALL
     SELECT id,obj,'REQUEST',(r->>'requestId')::uuid,file::uuid
     FROM apps,jsonb_array_elements(body->'customServiceRequests') r,
          jsonb_array_elements_text(r->'referenceIds') file
     WHERE r->>'requestId'=a->>'customRequestId'
   ), actual AS (
     SELECT d.id,l.object_id,l.scope_type,l.scope_id,l.file_id
     FROM live d JOIN order_draft_service_files l ON d.id=l.draft_id
   )
   (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual)
   UNION ALL
   (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected)
   UNION ALL
   SELECT a.* FROM actual a JOIN order_draft_references r ON r.file_id=a.file_id
   WHERE r.status<>'LINKED'
 ) THEN RAISE EXCEPTION 'Inconsistent V2 service photo links'; END IF;
END $$;
COMMIT;
