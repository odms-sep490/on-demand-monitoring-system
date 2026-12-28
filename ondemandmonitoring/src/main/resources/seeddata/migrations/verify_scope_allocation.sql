-- P3-08. Check active V2 scopes and their retained pre-change snapshots.
BEGIN READ ONLY;
DO $$
BEGIN
  IF EXISTS (
    WITH versions AS (
      SELECT id,body FROM order_drafts WHERE schema_version=2 AND status='ACTIVE'
      UNION ALL
      SELECT draft_id,body FROM order_draft_recovery_points
    )
    SELECT FROM versions v
    WHERE EXISTS (
      SELECT FROM jsonb_array_elements(v.body->'objects') o
      LEFT JOIN order_draft_object_origins g ON g.draft_id=v.id AND g.object_id=(o->>'id')::uuid
      WHERE CASE WHEN o->>'typeCode'='WHOLE_AREA' THEN
        jsonb_array_length(v.body->'objects')<>1 OR o->>'geometry' IS NOT NULL OR o->>'splitFrom' IS NOT NULL
      ELSE g.object_id IS NULL OR g.split_from IS DISTINCT FROM (o->>'splitFrom')::uuid END
    ) OR EXISTS (
      SELECT FROM jsonb_array_elements(v.body->'serviceApplications') a
      GROUP BY a->>'applicationId' HAVING count(*)>1
    ) OR EXISTS (
      SELECT FROM jsonb_array_elements(v.body->'serviceApplications') a,
                  jsonb_array_elements(a->'focusPoints') p
      GROUP BY p->>'id' HAVING count(*)>1
    ) OR (jsonb_array_length(v.body->'objects')=0 AND
        (v.body->>'step'<>'OBJECTS' OR jsonb_array_length(v.body->'serviceApplications')<>0))
  ) THEN RAISE EXCEPTION 'Invalid V2 scope, split ancestry or duplicated allocation'; END IF;
END $$;
COMMIT;
