-- M03b: compare the distinct file set in every retained body with durable pins.
BEGIN READ ONLY;
DO $$
BEGIN
 IF EXISTS (
   SELECT FROM order_draft_recovery_points p JOIN order_drafts d ON d.id=p.draft_id
   WHERE p.base_version+1<>p.result_version OR p.result_version>d.version
     OR p.schema_version<>2 OR p.expires_at>p.created_at+interval '24 hours'
     OR jsonb_typeof(p.conversions)<>'object'
 ) THEN RAISE EXCEPTION 'Invalid recovery point'; END IF;
 IF EXISTS (
   WITH expected AS (
     SELECT DISTINCT p.draft_id,file_id::uuid
     FROM order_draft_recovery_points p,
       jsonb_array_elements((p.body->'objects') || (p.body->'serviceApplications')
                              || (p.body->'customServiceRequests')) item,
       jsonb_array_elements_text(item->'referenceIds') file_id
   ), actual AS (
     SELECT draft_id,file_id FROM order_draft_recovery_files
   )
   (SELECT * FROM expected EXCEPT SELECT * FROM actual)
   UNION ALL
   (SELECT * FROM actual EXCEPT SELECT * FROM expected)
 ) THEN RAISE EXCEPTION 'Invalid draft recovery file pins'; END IF;
END $$;
COMMIT;
