-- P4-00/P4-01, after verify_phase3.sql. Read only, run with psql -X.
-- These checks describe the pre-V3 schema, not a migration or an application startup hook.
\set ON_ERROR_STOP on
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = public, pg_catalog;

DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_extension WHERE extname='postgis') THEN
    RAISE EXCEPTION 'PostGIS required';
  END IF;
  IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_drafts'::regclass
        AND conname='order_drafts_versioned_body' AND contype='c' AND convalidated)
     OR EXISTS (SELECT FROM order_drafts WHERE schema_version NOT IN (1,2)
        OR (body->>'schemaVersion')::integer IS DISTINCT FROM schema_version
          AND NOT (schema_version=1 AND NOT body ? 'schemaVersion')) THEN
    RAISE EXCEPTION 'Unexpected draft schema or unvalidated V1/V2 check';
  END IF;
  IF EXISTS (SELECT FROM order_draft_recovery_points
             WHERE schema_version<>2 OR body->>'schemaVersion' IS DISTINCT FROM '2') THEN
    RAISE EXCEPTION 'Unexpected recovery format before P4-06';
  END IF;
  IF NOT EXISTS (
      SELECT FROM pg_index i
      WHERE i.indrelid='order_checklist_items'::regclass AND i.indisvalid AND i.indisunique
        AND i.indpred IS NULL AND i.indnkeyatts=3
        AND pg_get_indexdef(i.indexrelid,1,true)='order_id'
        AND pg_get_indexdef(i.indexrelid,2,true)='checklist_revision'
        AND pg_get_indexdef(i.indexrelid,3,true)='source_checklist_id') THEN
    RAISE EXCEPTION 'Legacy uniqueness missing or already migrated';
  END IF;
  IF EXISTS (SELECT FROM order_checklist_items c LEFT JOIN orders o ON o.id=c.order_id
             WHERE o.id IS NULL) THEN
    RAISE EXCEPTION 'Checklist without order';
  END IF;
  IF EXISTS (SELECT FROM pg_constraint WHERE confrelid='order_checklist_items'::regclass
             AND contype='f' AND NOT convalidated) THEN
    RAISE EXCEPTION 'Unvalidated downstream checklist reference';
  END IF;
END $$;

SELECT count(*) AS items, count(DISTINCT order_id) AS orders_with_items,
       count(*) FILTER (WHERE source_checklist_id IS NULL) AS without_template
FROM order_checklist_items;
SELECT conrelid::regclass AS consumer, conname AS reference
FROM pg_constraint WHERE confrelid='order_checklist_items'::regclass AND contype='f'
ORDER BY 1,2;
SELECT schema_version, count(*) AS drafts FROM order_drafts GROUP BY 1 ORDER BY 1;
COMMIT;
