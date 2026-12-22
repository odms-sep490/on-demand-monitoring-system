-- Run after Phase3AcceptanceHarness and again after Phase3RollbackHarness.
-- This fixture-specific check must never be part of normal migrations.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
DO $$
DECLARE
  fixture order_scope_revisions%ROWTYPE;
  customer_id users.id%TYPE;
BEGIN
  IF current_database() <> 'odms_p312_copy' THEN
    RAISE EXCEPTION 'Requires the disposable Phase 3 acceptance copy';
  END IF;
  SELECT id INTO STRICT customer_id FROM users WHERE email='seed.customer@odms.local';
  IF (SELECT count(*) FROM object_service_profiles WHERE pilot AND active AND catalog_service_id IS NOT NULL) <> 6
    THEN RAISE EXCEPTION 'Expected six activated pilot profiles'; END IF;
  IF NOT EXISTS (
    SELECT FROM order_drafts WHERE user_id=customer_id AND status='ACTIVE'
      AND body->>'step'='SERVICES_READY' AND body->'area'->>'address' LIKE 'FPT HCM %'
      AND jsonb_array_length(body->'objects')=1 AND body->'objects'->0->>'typeCode'='BUILDING'
      AND jsonb_array_length(body->'serviceApplications')=1
      AND body->'serviceApplications'->0->>'objectId'=body->'objects'->0->>'id'
  ) THEN RAISE EXCEPTION 'F01 single building draft missing'; END IF;

  SELECT r.* INTO STRICT fixture FROM order_scope_revisions r
    JOIN orders o ON o.id=r.order_id
    JOIN order_scope_heads h ON h.order_id=o.id AND h.current_id=r.id
    WHERE o.order_code LIKE 'P312-%' AND o.user_id=customer_id AND r.reason='P312 fixture'
      AND o.service_model='OBJECT_SERVICES' AND o.service_id IS NULL AND r.fingerprint_version=2;
  IF NOT EXISTS (SELECT FROM order_drafts WHERE user_id=customer_id AND body=fixture.body AND status='ACTIVE')
    THEN RAISE EXCEPTION 'F04 saved draft no longer matches the fixture revision'; END IF;
  IF (SELECT count(DISTINCT object_id) FROM order_object_services WHERE revision_id=fixture.id)<>3
      OR (SELECT count(DISTINCT service_id) FROM order_object_services WHERE revision_id=fixture.id)<>1
      OR (SELECT count(*) FROM order_object_service_focus_points WHERE revision_id=fixture.id)<>3
      OR (SELECT count(*) FROM order_review_issues WHERE revision_id=fixture.id
          AND issue_type='CHECKLIST_ADVICE' AND status='OPEN')<>1
    THEN RAISE EXCEPTION 'F04 service, focus point or review issue mismatch'; END IF;
END $$;
ROLLBACK;
