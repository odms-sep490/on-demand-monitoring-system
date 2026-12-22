-- Optional post-migration check for Phase 2. Run with psql -v ON_ERROR_STOP=1.
-- Legacy orders have no scope and intentionally do not participate.
DO $$
BEGIN
  IF (SELECT count(*) FROM monitoring_object_settings) <> 1 THEN
    RAISE EXCEPTION 'Expected one object configuration';
  END IF;
  IF to_regclass(format('%I.orders', current_schema())) IS NOT NULL AND NOT EXISTS (
    SELECT FROM pg_constraint WHERE conrelid = 'order_scope_revisions'::regclass
      AND conname = 'scope_order_fk' AND convalidated
  ) THEN
    RAISE EXCEPTION 'Missing validated order foreign key';
  END IF;
  IF EXISTS (
    SELECT FROM order_scope_revisions r
    LEFT JOIN order_scope_heads h USING (order_id)
    GROUP BY r.order_id, h.current_id
    HAVING max(r.revision) <> count(*)
      OR max(r.revision) IS DISTINCT FROM max(r.revision) FILTER (WHERE r.id = h.current_id)
  ) THEN
    RAISE EXCEPTION 'Missing revision or stale scope head';
  END IF;
  IF EXISTS (
    SELECT FROM order_scope_revisions r
    WHERE jsonb_array_length(r.body->'objects') IS DISTINCT FROM
      (SELECT count(*) FROM order_monitoring_object_versions v WHERE v.revision_id = r.id)
  ) OR EXISTS (
    SELECT FROM order_monitoring_object_versions v
    JOIN order_scope_revisions r ON r.id = v.revision_id
    WHERE r.body->'objects'->v.sort_index->>'id' IS DISTINCT FROM v.object_id::text
  ) THEN
    RAISE EXCEPTION 'Object versions differ from snapshot';
  END IF;
  IF EXISTS (
    SELECT FROM order_scope_files f WHERE NOT EXISTS (
      SELECT FROM order_reference_revision_links p JOIN order_scope_revisions r ON r.id=p.revision_id
      WHERE p.file_id = f.file_id AND r.order_id = f.order_id
    )
  ) THEN
    RAISE EXCEPTION 'Reference without a revision';
  END IF;
END $$;
