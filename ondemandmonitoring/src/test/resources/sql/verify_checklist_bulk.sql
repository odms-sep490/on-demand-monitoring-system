-- P4-12 uses the V3 recovery and receipt keys. Read-only verification on a migrated database.
BEGIN READ ONLY;
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT FROM pg_constraint
    WHERE conrelid='checklist_change_receipts'::regclass AND contype='p'
      AND pg_get_constraintdef(oid)='PRIMARY KEY (draft_id, operation_id)'
  ) OR NOT EXISTS (
    SELECT FROM pg_constraint
    WHERE conrelid='order_draft_recovery_points'::regclass AND contype='u'
      AND pg_get_constraintdef(oid)='UNIQUE (draft_id, result_version)'
  ) THEN RAISE EXCEPTION 'Missing checklist replay or recovery key'; END IF;
  IF EXISTS (
    SELECT FROM order_draft_recovery_points
    WHERE schema_version=3 AND operation_type='BULK' AND (
      (jsonb_typeof(conversions->'targets')='array'
        AND jsonb_array_length(conversions->'targets') BETWEEN 1 AND 100
        AND jsonb_typeof(conversions->'fields')='array' AND conversions ? 'code'
        AND jsonb_typeof(conversions->'overwrite')='boolean') IS NOT TRUE
    )
  ) THEN RAISE EXCEPTION 'Invalid bulk recovery metadata'; END IF;
END $$;
ROLLBACK;
