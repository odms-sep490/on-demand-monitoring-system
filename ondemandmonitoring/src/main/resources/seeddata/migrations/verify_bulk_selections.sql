-- P3-07. Run alongside verify_service_selections.sql and verify_draft_recovery.sql.
BEGIN READ ONLY;
DO $$
BEGIN
  IF EXISTS (
    SELECT FROM order_draft_recovery_points p
    LEFT JOIN order_draft_change_receipts r USING(draft_id)
    WHERE p.operation_type IN ('BULK_ADD','BULK_REMOVE','BULK_REPLACE','BULK_COPY')
      AND r.result_version IS DISTINCT FROM p.result_version
  ) THEN RAISE EXCEPTION 'Bulk recovery point without matching receipt'; END IF;
  IF EXISTS (
    WITH drafts AS (
      SELECT id,body FROM order_drafts WHERE schema_version=2
      UNION ALL
      SELECT draft_id,body FROM order_draft_recovery_points
    ), apps AS (
      SELECT d.id, a->>'objectId' obj, a->>'sourceType' src,
             coalesce(a->>'serviceId',a->>'customRequestId') selection,
             EXISTS (SELECT FROM jsonb_array_elements(d.body->'objects') o
                     WHERE o->>'id'=a->>'objectId') AS owned,
             EXISTS (SELECT FROM jsonb_array_elements(d.body->'customServiceRequests') r
                     WHERE r->>'requestId'=a->>'customRequestId') AS linked,
             d.snapshot
      FROM (SELECT row_number() OVER () AS snapshot, * FROM drafts) d
      CROSS JOIN LATERAL jsonb_array_elements(d.body->'serviceApplications') a
    )
    SELECT FROM apps WHERE NOT owned OR selection IS NULL OR (src='CUSTOM' AND NOT linked)
    UNION ALL
    SELECT FROM apps GROUP BY snapshot,obj,src,selection HAVING count(*)>1
  ) THEN RAISE EXCEPTION 'Duplicate or unlinked service in draft or recovery point'; END IF;
END $$;
COMMIT;
