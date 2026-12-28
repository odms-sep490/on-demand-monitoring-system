-- Read only. Check that every submitted photo is pinned to the same revision.
DO $$
BEGIN
 IF EXISTS (
   SELECT FROM (
     SELECT revision_id,file_id FROM order_poi_reference_links
     UNION SELECT revision_id,file_id FROM order_reference_annotations
   ) photo LEFT JOIN order_reference_revision_links pin USING(revision_id,file_id)
   WHERE pin.file_id IS NULL
 ) THEN RAISE EXCEPTION 'Missing reference pin'; END IF;
 IF EXISTS (
   SELECT FROM order_poi_reference_links GROUP BY revision_id,poi_id HAVING count(*)>3
 ) THEN RAISE EXCEPTION 'Excess POI photos'; END IF;
 IF EXISTS (
   SELECT FROM order_reference_annotations GROUP BY revision_id,file_id HAVING count(*)>10
 ) THEN RAISE EXCEPTION 'Excess annotations'; END IF;
 IF EXISTS (
   SELECT FROM order_drafts d, jsonb_array_elements(d.body->'checklistPhotos') photo
   WHERE d.schema_version=3 AND d.status='ACTIVE' AND d.expires_at>now()
     AND NOT EXISTS (SELECT FROM order_draft_references f WHERE f.draft_id=d.id
       AND f.file_id=(photo->>'fileId')::uuid AND f.status='LINKED')
 ) THEN RAISE EXCEPTION 'Missing active checklist photo'; END IF;
END $$;
