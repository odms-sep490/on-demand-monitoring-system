-- M02 verification, no updates or sample data.
BEGIN READ ONLY;
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_drafts'::regclass
      AND conname='order_drafts_versioned_body' AND convalidated)
    OR EXISTS (SELECT FROM order_drafts WHERE schema_version NOT IN (1,2))
    OR EXISTS (
      SELECT FROM order_drafts d
      CROSS JOIN LATERAL jsonb_array_elements(d.body->'serviceApplications') a
      WHERE d.schema_version=2 AND NOT EXISTS (
        SELECT FROM jsonb_array_elements(d.body->'objects') o
        WHERE o->>'id'=a->>'objectId'))
    OR EXISTS (
      SELECT FROM order_drafts d
      CROSS JOIN LATERAL jsonb_array_elements(d.body->'serviceApplications') a
      WHERE d.schema_version=2 GROUP BY d.id,a->>'applicationId'
      HAVING count(*)>1 OR a->>'applicationId' IS NULL)
  THEN RAISE EXCEPTION 'Invalid V2 draft scope or schema'; END IF;
END $$;
COMMIT;
