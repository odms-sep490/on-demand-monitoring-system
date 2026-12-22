-- After the two-building browser scenario, including when probing the fallback build.
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
DO $$
BEGIN
  IF current_database() NOT IN ('odms_p312_copy','odms_p418_after_copy')
     OR current_setting('odms.isolated_test', true) IS DISTINCT FROM 'on' THEN
    RAISE EXCEPTION 'A disposable acceptance copy is required';
  END IF;
  IF EXISTS (SELECT FROM pg_constraint WHERE contype='f' AND NOT convalidated)
     OR EXISTS (SELECT FROM orders o JOIN order_checklist_items i ON i.order_id=o.id
                WHERE o.checklist_model='LEGACY' AND (i.item_key IS NOT NULL OR i.scope_revision_id IS NOT NULL))
     OR NOT EXISTS (SELECT FROM orders WHERE checklist_model='LEGACY') THEN
    RAISE EXCEPTION 'Legacy separation or FK validation failed';
  END IF;
  IF NOT EXISTS (
    SELECT 1 FROM orders o
    JOIN order_execution_plans p ON p.order_id=o.id AND p.status='DRAFT' AND p.revision=0
    JOIN order_scope_heads h ON h.order_id=o.id
    JOIN order_checklist_revisions r ON r.order_id=o.id AND r.scope_revision_id=h.current_id
      AND r.revision=o.checklist_revision
    JOIN order_drafts d ON d.id=r.draft_id AND d.schema_version=3 AND d.version=r.draft_version
    JOIN order_checklist_items i ON i.order_id=o.id AND i.scope_revision_id=h.current_id
      AND i.checklist_revision=r.revision
    JOIN order_checklist_item_sources s ON s.scope_id=h.current_id AND s.object_id=i.object_id
      AND s.item_key=i.item_key AND s.code='GEN01'
    WHERE o.service_model='OBJECT_SERVICES' AND o.checklist_model='OBJECT_BASED'
      AND o.order_status='PENDING' AND jsonb_array_length(r.snapshot->'preview'->'tasks')=2
    GROUP BY o.id
    HAVING count(*)=2 AND count(DISTINCT i.item_key)=2 AND count(DISTINCT i.object_id)=2
      AND count(DISTINCT s.application_id)=2
  ) THEN RAISE EXCEPTION 'GEN01 must stay separate across the two objects'; END IF;
END $$;
COMMIT;
